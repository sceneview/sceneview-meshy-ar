export * from "./models.js";
import {
  REFINE_DEFAULTS,
  TASK_TIMEOUT_MILLIS,
  TEXT_PREVIEW_DEFAULTS,
  type ApiError, type RiggingRequest, type RiggingCheckRequest, type AnimationRequest,
  type TextToMotionRequest, type LibraryAnimation,
  type MeshyTask,
  type RefineRequest,
  type TaskError,
  type TextPreviewRequest,
} from "./models.js";

export type MeshyErrorKind =
  | "Unauthorized"
  | "InsufficientCredits"
  | "RateLimited"
  | "BadRequest"
  | "TaskFailed"
  | "Timeout"
  | "Network";

/** Typed equivalent of the Kotlin sealed exception hierarchy. */
export class MeshyException extends Error {
  readonly name = "MeshyException";
  constructor(
    readonly kind: MeshyErrorKind,
    message: string,
    readonly details: {
      retryAfter?: number;
      code?: string | null;
      taskError?: TaskError;
      cause?: unknown;
    } = {},
  ) {
    super(message, { cause: details.cause });
  }
}

export interface MeshyClientOptions {
  /** Proxy origin or https://api.meshy.ai, without /openapi/v2. */
  baseUrl: string;
  headers?: Record<string, string>;
  fetch?: typeof globalThis.fetch;
  delay?: (milliseconds: number, signal?: AbortSignal) => Promise<void>;
  clockMillis?: () => number;
  timeoutMillis?: number;
}

/** Server-side client. Never embed a Meshy key in browser code or a mobile app. */
export class MeshyClient {
  private readonly base: string;
  private readonly transport: typeof globalThis.fetch;
  private readonly headers: Record<string, string>;
  private readonly delay: NonNullable<MeshyClientOptions["delay"]>;
  private readonly clock: () => number;
  private readonly timeout: number;
  private readonly nextPollAt = new Map<string, number>();

  constructor(options: MeshyClientOptions) {
    this.base = options.baseUrl.replace(/\/+$/, "");
    if (!/^https?:\/\//.test(this.base)) throw new TypeError("Use an HTTP base URL.");
    this.transport = options.fetch ?? globalThis.fetch.bind(globalThis);
    this.headers = { ...options.headers };
    this.delay = options.delay ?? abortableDelay;
    this.clock = options.clockMillis ?? (() => performance.now());
    this.timeout = options.timeoutMillis ?? TASK_TIMEOUT_MILLIS;
    if (!(this.timeout > 0)) throw new TypeError("Use a positive timeout.");
  }

  /** A lost create response may still mean a billed task. Creates are never retried. */
  async createTextPreview(
    request: TextPreviewRequest | string,
    signal?: AbortSignal,
  ): Promise<MeshyTask> {
    const input = typeof request === "string" ? { prompt: request } : request;
    validPrompt(input.prompt);
    return this.create("text-to-3d", { ...TEXT_PREVIEW_DEFAULTS, ...input }, signal);
  }

  /**
   * Meshy Retexture docs: with input_task_id and kept UVs, the mesh keeps its size and position.
   * Otherwise it keeps its size and Meshy centers it.
   */
  async createRefine(request: RefineRequest, signal?: AbortSignal): Promise<MeshyTask> {
    validId(request.input_task_id);
    validPrompt(request.texture_prompt);
    return this.create("retexture", { ...REFINE_DEFAULTS, ...request }, signal);
  }

  /** Reads retry transport and 5xx failures with 1/2/4-second backoff. */
  async getTask(id: string, signal?: AbortSignal): Promise<MeshyTask> {
    validId(id);
    return this.retry(() => this.readTask(`/openapi/v2/tasks/${id}`, { signal }), signal);
  }

  /** Delete a task. PENDING credits are refunded; IN_PROGRESS returns HTTP 409. No retries. */
  async deleteTask(id: string, signal?: AbortSignal): Promise<void> {
    validId(id);
    const response = await this.fetchResponse(`${this.base}/openapi/v2/tasks/${id}`, {
      method: "DELETE",
      headers: { ...this.headers },
      signal,
      redirect: "error",
      credentials: "omit",
    });
    await checkStatus(response);
    this.nextPollAt.delete(id);
  }

  /**
   * Emit through the final state, then throw for failed/canceled tasks.
   * Honor Retry-After before the first read; cancellation stops I/O, not the remote task.
   */
  async *awaitTask(id: string, signal?: AbortSignal): AsyncGenerator<MeshyTask> {
    validId(id);
    const deadline = this.clock() + this.timeout;
    const controller = new AbortController();
    const abort = () => controller.abort(signal?.reason);
    signal?.addEventListener("abort", abort, { once: true });
    if (signal?.aborted) abort();
    // Also bounds a hung fetch; the injected clock bounds virtual-time polling tests.
    const timer = setTimeout(() => controller.abort(timeoutError()), this.timeout);
    try {
      for (;;) {
        controller.signal.throwIfAborted();
        const remaining = deadline - this.clock();
        if (remaining <= 0) throw timeoutError();
        const wait = Math.max(0, (this.nextPollAt.get(id) ?? 0) - this.clock());
        if (wait >= remaining) {
          await this.delay(remaining, controller.signal);
          throw timeoutError();
        }
        if (wait > 0) await this.delay(wait, controller.signal);
        const task = await this.getTask(id, controller.signal);
        if (this.clock() >= deadline) throw timeoutError();
        yield task;
        if (task.status === "SUCCEEDED") return;
        if (task.status === "FAILED" || task.status === "CANCELED") {
          const taskError = task.task_error ?? {
            type: task.status === "CANCELED" ? "invalid_input" : "server_error",
            message: task.status === "CANCELED" ? "Task was canceled." : "Generation failed.",
          };
          throw new MeshyException("TaskFailed", taskError.message, { taskError });
        }
      }
    } finally {
      clearTimeout(timer);
      signal?.removeEventListener("abort", abort);
      controller.abort();
    }
  }

  /**
   * Meshy keeps API outputs for at most three days (except Enterprise). Signed URLs expire at
   * `expires_at`, which is always null on Text to 3D tasks: keep your own copy.
   * Uses no API headers, Authorization or cookies. The caller owns persistence/caching.
   */
  async downloadGlb(task: MeshyTask, signal?: AbortSignal): Promise<ArrayBuffer> {
    validId(task.id);
    const url = task.output?.model_urls?.glb ?? task.output?.animation_glb_url ?? task.output?.rigged_character_glb_url;
    if (!url) throw new MeshyException("BadRequest", "Task has no GLB output.");
    return this.retry(async () => {
      // Signed URLs go directly to storage.
      // Neither app token nor Authorization is sent.
      const response = await this.fetchResponse(url, { signal, credentials: "omit" });
      await checkStatus(response);
      let bytes: ArrayBuffer;
      try {
        bytes = await response.arrayBuffer();
      } catch (cause) {
        signal?.throwIfAborted();
        throw new MeshyException("Network", "Could not download the model.", { cause });
      }
      const magic = new Uint8Array(bytes, 0, Math.min(4, bytes.byteLength));
      if (String.fromCharCode(...magic) !== "glTF") {
        throw new MeshyException(
          "BadRequest",
          "Downloaded file is not a GLB (missing glTF header).",
        );
      }
      return bytes;
    }, signal);
  }

  /** Creates are billable and never retried. The proxy accepts only its own task IDs. */
  createRigging(request: RiggingRequest, signal?: AbortSignal): Promise<MeshyTask> {
    if ((request.input_task_id !== undefined) === (request.model_url !== undefined))
      throw new TypeError("Send exactly one model source.");
    if (request.input_task_id !== undefined) validId(request.input_task_id);
    const body = { animation_type: "biped", height_meters: 1.7, ...request };
    if (!["biped", "quadruped"].includes(body.animation_type) ||
      !Number.isFinite(body.height_meters) || body.height_meters <= 0)
      throw new TypeError("Invalid rig settings.");
    return this.create("rigging", body, signal);
  }
  createRiggingCheck(request: RiggingCheckRequest, signal?: AbortSignal): Promise<MeshyTask> {
    validId(request.input_task_id);
    return this.create("rigging/check", request, signal);
  }
  createAnimation(request: AnimationRequest, signal?: AbortSignal): Promise<MeshyTask> {
    validId(request.rig_task_id);
    if ([request.action_id, request.action_ids, request.motion_task_id].filter(v => v !== undefined).length !== 1)
      throw new TypeError("Send exactly one animation source.");
    const ids = request.action_ids ?? (request.action_id === undefined ? [] : [request.action_id]);
    if ((request.action_ids !== undefined && ids.length === 0) || ids.length > 10 ||
      new Set(ids).size !== ids.length || ids.some(id => !Number.isInteger(id) || id < 0))
      throw new TypeError("Use up to ten distinct action IDs.");
    if (request.motion_task_id !== undefined) validId(request.motion_task_id);
    return this.create("animations", request, signal);
  }
  createTextToMotion(request: TextToMotionRequest, signal?: AbortSignal): Promise<MeshyTask> {
    if (!request.prompt.trim() || request.prompt.length > 400 ||
      !Number.isFinite(request.duration) || request.duration < 2 || request.duration > 10 ||
      request.duration * 2 % 1 !== 0 || !["swift", "prime"].includes(request.mode ?? "swift"))
      throw new TypeError("Use 1–400 characters and 2–10 seconds in half-second steps.");
    return this.create("text-to-motion", { ...request, mode: request.mode ?? "swift" }, signal);
  }
  /** Free authenticated read; the response is an array, not a task. */
  listAnimations(signal?: AbortSignal): Promise<LibraryAnimation[]> {
    return this.retry(async () => {
      const response = await this.fetchResponse(this.base + "/openapi/v2/animations/library", {
        headers: this.headers, signal, redirect: "error", credentials: "omit",
      });
      await checkStatus(response);
      try {
        const library = await response.json();
        if (!Array.isArray(library)) throw new TypeError("Expected an animation array.");
        return library as LibraryAnimation[];
      } catch (cause) {
        throw new MeshyException("Network", "Invalid library response.", { cause });
      }
    }, signal);
  }

  private create(route: string, body: unknown, signal?: AbortSignal): Promise<MeshyTask> {
    return this.readTask(`/openapi/v2/${route}`, {
      method: "POST",
      body: JSON.stringify(body),
      signal,
    });
  }

  private async readTask(path: string, init: RequestInit): Promise<MeshyTask> {
    const response = await this.fetchResponse(this.base + path, {
      ...init,
      headers: { ...this.headers, "Content-Type": "application/json" },
      redirect: "error",
      credentials: "omit",
    });
    await checkStatus(response);
    let task: MeshyTask;
    try {
      task = (await response.json()) as MeshyTask;
      if (!task || typeof task.id !== "string" || typeof task.status !== "string") {
        throw new TypeError("Missing task fields.");
      }
    } catch (cause) {
      init.signal?.throwIfAborted();
      throw new MeshyException("Network", "Invalid task response.", { cause });
    }
    if (["SUCCEEDED", "FAILED", "CANCELED"].includes(task.status)) {
      this.nextPollAt.delete(task.id);
    } else {
      this.nextPollAt.set(task.id, this.clock() + (retryAfter(response) ?? 5) * 1000);
    }
    return task;
  }

  private async fetchResponse(url: string, init: RequestInit): Promise<Response> {
    init.signal?.throwIfAborted();
    try {
      return await this.transport(url, init);
    } catch (cause) {
      init.signal?.throwIfAborted();
      throw new MeshyException("Network", "Connection failed. Check your network and proxy.", {
        cause,
      });
    }
  }

  private async retry<T>(operation: () => Promise<T>, signal?: AbortSignal): Promise<T> {
    for (let attempt = 0; ; attempt++) {
      try {
        return await operation();
      } catch (error) {
        signal?.throwIfAborted();
        if (!(error instanceof MeshyException) || error.kind !== "Network" || attempt === 3)
          throw error;
        await this.delay(1000 * 2 ** attempt, signal);
      }
    }
  }
}

function validId(id: string): void {
  if (!/^[A-Za-z0-9][A-Za-z0-9_-]{0,199}$/.test(id)) throw new TypeError("Invalid task ID.");
}
function validPrompt(prompt: string): void {
  if (!prompt.trim() || prompt.length > 800)
    throw new TypeError("Use a prompt of 1–800 characters.");
}
function retryAfter(response: Response): number | undefined {
  const value = response.headers.get("Retry-After");
  return value !== null && /^\d+$/.test(value) ? Number(value) : undefined;
}
function timeoutError(): MeshyException {
  return new MeshyException("Timeout", "Stopped waiting. The task may still finish on Meshy.");
}
async function checkStatus(response: Response): Promise<void> {
  if (response.ok) return;
  if (response.status >= 500)
    throw new MeshyException("Network", `Service unavailable (HTTP ${response.status}).`);
  const parsed = await response.json().catch(() => null);
  const error: ApiError = parsed && typeof parsed === "object" ? (parsed as ApiError) : {};
  if (response.status === 401) throw new MeshyException("Unauthorized", "Authentication failed.");
  if (response.status === 402)
    throw new MeshyException("InsufficientCredits", "Check your Meshy credits and plan.");
  if (response.status === 429) {
    const wait = retryAfter(response);
    let message = error.message ?? "Request failed.";
    switch (error.code) {
      case "rate_limit_exceeded":
        message = wait === undefined ? "Too many requests." : `Too many requests. Wait ${wait} seconds.`;
        break;
      case "pending_task_limit_reached":
        message = "Too many tasks are queued. Wait for one to finish.";
        break;
    }
    throw new MeshyException("RateLimited", message, {
      retryAfter: wait,
      code: error.code,
    });
  }
  throw new MeshyException("BadRequest", error.message ?? "Request failed.");
}
function abortableDelay(milliseconds: number, signal?: AbortSignal): Promise<void> {
  signal?.throwIfAborted();
  return new Promise((resolve, reject) => {
    const abort = () => {
      clearTimeout(timer);
      reject(signal?.reason);
    };
    const timer = setTimeout(() => {
      signal?.removeEventListener("abort", abort);
      resolve();
    }, milliseconds);
    signal?.addEventListener("abort", abort, { once: true });
  });
}
