import {
  REFINE_DEFAULTS,
  TEXT_PREVIEW_DEFAULTS,
  type MeshyTask,
  type TaskStatus,
} from "../../meshy-client-ts/src/models";

export interface Env {
  MESHY_API_KEY?: string;
  APP_TOKEN?: string;
  MOCK?: string;
  /** Durable provenance for tasks created by this Worker, with a three-day TTL. */
  TASKS?: { get(key: string): Promise<string | null>; put(key: string, value: string,
    options: { expirationTtl: number }): Promise<void> };
  ASSETS: { fetch(request: Request): Promise<Response> };
}

const MAX_BODY_BYTES = 15 * 1024 * 1024;
// Local mock deletions last for this worker instance only; production deletion is upstream.
const deletedMockTasks = new Set<string>();
const creates = new Set(["text-to-3d", "retexture", "rigging", "rigging/check", "animations", "text-to-motion"]);
// Server policy, not client input. IDs verified against Meshy's published Animation Library.
export const ACTION_IDS = [0, 28, 591, 326] as const;
const mockRecords = new Map<string, { route: string; input: Record<string, unknown> }>();
const library = [
  { action_id: 0, name: "Idle", key: "Idle" },
  { action_id: 28, name: "Big Wave Hello", key: "Big_Wave_Hello" },
  { action_id: 591, name: "Hip Hop Dance", key: "Hip_Hop_Dance" },
  { action_id: 326, name: "Jumping Jacks", key: "jumping_jacks" },
].map(item => ({ ...item, category: "DailyActions", sub_category: "Interacting",
  preview_url: "", rig_type: "biped" }));
const taskId = /^[a-zA-Z0-9][a-zA-Z0-9_-]{0,199}$/;
const json = (body: unknown, status = 200, headers: HeadersInit = {}) =>
  Response.json(body, { status, headers });
const error = (status: number, code: string, message: string) =>
  json({ type: "invalid_input", code, message, doc_url: null }, status);

async function readBody(request: Request): Promise<Uint8Array | null> {
  if (Number(request.headers.get("Content-Length")) > MAX_BODY_BYTES) return null;
  const reader = request.body?.getReader();
  const chunks: Uint8Array[] = [];
  let length = 0;
  if (reader) {
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      length += value.byteLength;
      if (length > MAX_BODY_BYTES) {
        await reader.cancel();
        return null;
      }
      chunks.push(value);
    }
  }
  const body = new Uint8Array(length);
  let offset = 0;
  for (const chunk of chunks) {
    body.set(chunk, offset);
    offset += chunk.length;
  }
  return body;
}

function mockTask(
  id: string,
  origin: string,
  input: Record<string, unknown> = {},
): MeshyTask | null {
  const match = /^mock-(text-to-3d|retexture|rigging|rig-check|animations|text-to-motion)-(\d+)-(ok|fail)-[a-f0-9-]+$/.exec(id);
  if (!match) return null;
  const [, type, timestamp, outcome] = match;
  const elapsed = Math.max(0, Date.now() - Number(timestamp));
  const final = elapsed >= 8000;
  const failed = final && outcome === "fail";
  let status: TaskStatus = "PENDING";
  if (elapsed >= 1000) status = "IN_PROGRESS";
  if (final) status = failed ? "FAILED" : "SUCCEEDED";
  return {
    id,
    type: ({ rigging: "rig", "rig-check": "rig-check", animations: "animate" } as Record<string, string>)[type] ?? type,
    status,
    progress: final ? (failed ? 90 : 100) : Math.floor(elapsed / 80),
    created_at: Number(timestamp),
    started_at: elapsed >= 1000 ? Number(timestamp) + 1000 : null,
    finished_at: final ? Number(timestamp) + 8000 : null,
    input,
    output: final && !failed ? mockOutput(type, origin) : null,
    task_error: failed
      ? {
          type: "invalid_input",
          code: "invalid_input",
          message: "No clear object found. Try a prompt describing a single object.",
          doc_url: "https://docs.meshy.ai/api/v2/errors#invalid-input",
        }
      : null,
  };
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const url = new URL(request.url);
    const mock = env.MOCK === "1";
    // Assets use signed-output semantics: no app token is needed to download them.
    if (mock && request.method === "GET" && ["/mock/model.glb", "/mock/character.glb"].includes(url.pathname)) {
      const assetUrl = new URL(url.pathname.replace("/mock/", "/"), url);
      return env.ASSETS.fetch(new Request(assetUrl, request));
    }
    if (url.pathname.startsWith("/openapi/") && !mock && !env.MESHY_API_KEY) {
      return json({
        type: "server_error",
        code: "proxy_not_configured",
        message: "Set the MESHY_API_KEY secret, or run with --var MOCK:1.",
      }, 500);
    }
    const create = /^\/openapi\/v2\/(.+)$/.exec(url.pathname)?.[1];
    const isLibrary = request.method === "GET" && create === "animations/library";
    const id = /^\/openapi\/v2\/tasks\/([^/]+)$/.exec(url.pathname)?.[1];
    const isCreate = request.method === "POST" && create !== undefined && creates.has(create);
    const isTask = (request.method === "GET" || request.method === "DELETE") && id !== undefined;
    if (!isCreate && !isTask && !isLibrary) return error(404, "route_not_found", "Route not found.");
    if (env.APP_TOKEN && request.headers.get("X-App-Token") !== env.APP_TOKEN) {
      return error(401, "app_token_invalid", "Invalid app token.");
    }
    if (isTask && !taskId.test(id!)) return error(400, "request_invalid", "Invalid task ID.");
    if (isLibrary) {
      if (mock) return json(library);
      // Do not let caller query parameters bypass the server's paid-action policy.
      const libraryUrl = new URL(url);
      libraryUrl.search = `action_ids=${ACTION_IDS.join(",")}`;
      return forwardToMeshy({ request, url: libraryUrl, body: undefined, env });
    }
    let body: Record<string, unknown> | undefined;
    if (isCreate) {
      const bytes = await readBody(request);
      if (bytes === null) return error(413, "request_too_large", "Request exceeds 15 MB.");
      const rebuilt = rebuildBody(create!, bytes);
      if (rebuilt instanceof Response) return rebuilt;
      body = rebuilt;
      if (!["text-to-3d", "retexture"].includes(create!)) {
        if (!mock && !env.TASKS) return error(503, "task_store_missing", "Bind TASKS KV before using character routes.");
        const source = body.input_task_id ?? body.rig_task_id;
        if (source !== undefined) {
          const record = mock ? mockRecords.get(String(source)) :
            JSON.parse(await env.TASKS!.get(String(source)) ?? "null");
          const allowed = create === "animations" ? ["rigging"] : ["text-to-3d", "retexture"];
          if (!record || !allowed.includes(record.route))
            return error(400, "task_not_in_flow", "Use a task created by this proxy in this flow.");
          if (body.motion_task_id && record.input.animation_type !== "biped")
            return error(400, "request_invalid", "Text to Motion requires a biped rig.");
        }
        if (body.motion_task_id) {
          const motion = mock ? mockRecords.get(String(body.motion_task_id)) :
            JSON.parse(await env.TASKS!.get(String(body.motion_task_id)) ?? "null");
          if (motion?.route !== "text-to-motion")
            return error(400, "task_not_in_flow", "Use a recent motion created by this proxy.");
        }
      }
    }
    if (mock) {
      if (isCreate) {
        return mockCreate({ route: create!, input: body!, url });
      }
      const task = mockTask(id!, url.origin, mockRecords.get(id!)?.input);
      if (!task || deletedMockTasks.has(id!)) {
        return error(404, "task_not_found", "Mock task not found.");
      }
      if (request.method === "DELETE") {
        if (task.status === "IN_PROGRESS") {
          return error(409, "task_in_progress", "Task is in progress.");
        }
        deletedMockTasks.add(id!);
        return new Response(null, { status: 200 });
      }
      return json(
        task,
        200,
        task.status === "PENDING" || task.status === "IN_PROGRESS" ? { "Retry-After": "1" } : {},
      );
    }
    // Never retry creates. Record provenance before returning the accepted task to the caller.
    const result = await forwardToMeshy({ request, url,
      body: body === undefined ? undefined : JSON.stringify(body), env });
    if (isCreate && result.ok && env.TASKS) {
      const task = await result.clone().json() as MeshyTask;
      if (taskId.test(task.id)) await env.TASKS.put(task.id,
        JSON.stringify({ route: create, input: body }), { expirationTtl: 3 * 24 * 60 * 60 });
    }
    return result;
  },
};

/**
 * Rebuild paid requests (including mock requests) from the shared TypeScript defaults.
 * Meshy model docs: use fixed Smart Topology geometry for the mobile face-count budget.
 */
function rebuildBody(route: string, bytes: Uint8Array): Record<string, unknown> | Response {
  let input: Record<string, unknown>;
  try {
    input = JSON.parse(new TextDecoder().decode(bytes));
    if (!input || typeof input !== "object" || Array.isArray(input)) throw new Error();
  } catch {
    return error(400, "request_body_invalid", "Send a JSON object.");
  }
  const invalid = () => error(400, "request_invalid", "Invalid character request.");
  const validId = (id: unknown): id is string => typeof id === "string" && taskId.test(id);
  if (route === "rigging" || route === "rigging/check") {
    if (!validId(input.input_task_id)) return invalid();
    if (route === "rigging/check") return { input_task_id: input.input_task_id };
    const height = input.height_meters ?? 1.7;
    const kind = input.animation_type ?? "biped";
    if (typeof height !== "number" || !Number.isFinite(height) || height < 0.2 || height > 2.5 ||
      !["biped", "quadruped"].includes(String(kind))) return invalid();
    return { input_task_id: input.input_task_id, height_meters: height, animation_type: kind };
  }
  if (route === "animations") {
    if (!validId(input.rig_task_id) ||
      [input.action_id, input.action_ids, input.motion_task_id].filter(v => v !== undefined).length !== 1)
      return invalid();
    if (input.motion_task_id !== undefined) {
      if (!validId(input.motion_task_id)) return invalid();
      return { rig_task_id: input.rig_task_id, motion_task_id: input.motion_task_id };
    }
    const ids = input.action_ids ?? [input.action_id];
    if (!Array.isArray(ids) || ids.length < 1 || ids.length > 10 || new Set(ids).size !== ids.length ||
      ids.some(id => !Number.isInteger(id) || !(ACTION_IDS as readonly number[]).includes(id))) return invalid();
    return { rig_task_id: input.rig_task_id,
      ...(input.action_id !== undefined ? { action_id: ids[0] } : { action_ids: ids }) };
  }
  if (route === "text-to-motion") {
    const duration = input.duration ?? 4;
    if (typeof input.prompt !== "string" || !input.prompt.trim() || input.prompt.length > 400 ||
      typeof duration !== "number" || !Number.isFinite(duration) || duration < 2 || duration > 10 || duration * 2 % 1)
      return invalid();
    // This public sample only spends the swift budget; prime/extra paid options are dropped.
    return { prompt: input.prompt, duration, mode: "swift" };
  }
  const prompt = route === "text-to-3d" ? input.prompt : input.texture_prompt;
  if (typeof prompt !== "string" || !prompt.trim() || prompt.length > 800) {
    return error(400, "request_invalid", "Use a prompt of 1–800 characters.");
  }
  if (route === "text-to-3d") return { ...TEXT_PREVIEW_DEFAULTS, prompt };
  if (typeof input.input_task_id !== "string" || !taskId.test(input.input_task_id)) {
    return error(400, "request_invalid", "Invalid task ID.");
  }
  return { ...REFINE_DEFAULTS, input_task_id: input.input_task_id, texture_prompt: prompt };
}

function mockCreate({
  route,
  input,
  url,
}: {
  route: string;
  input: Record<string, unknown>;
  url: URL;
}): Response {
  const fail = [input.prompt, input.texture_prompt].some(
    (value) => typeof value === "string" && /\bfail\b/i.test(value),
  );
  const mockId = `mock-${(route === "rigging/check" ? "rig-check" : route)}-${Date.now()}-${fail ? "fail" : "ok"}-${crypto.randomUUID()}`;
  mockRecords.set(mockId, { route, input });
  return json(
    {
      ...mockTask(mockId, url.origin, input),
      ...(route === "text-to-3d" ? { result: mockId } : {}),
    },
    202,
    {
      "Retry-After": "1",
      Location: `/openapi/v2/tasks/${mockId}`,
    },
  );
}

async function forwardToMeshy({
  request,
  url,
  body,
  env,
}: {
  request: Request;
  url: URL;
  body: string | undefined;
  env: Env;
}): Promise<Response> {
  const upstream = await fetch(`https://api.meshy.ai${url.pathname}${url.search}`, {
    method: request.method,
    headers: { Authorization: `Bearer ${env.MESHY_API_KEY}`, "Content-Type": "application/json" },
    body,
    redirect: "manual",
  });
  const headers = new Headers();
  for (const name of ["Content-Type", "Retry-After", "Location"]) {
    const value = upstream.headers.get(name);
    if (value !== null) headers.set(name, value);
  }
  return new Response(upstream.body, { status: upstream.status, headers });
}

function mockOutput(type: string, origin: string): NonNullable<MeshyTask["output"]> {
  const glb = `${origin}/mock/character.glb`;
  if (type === "rig-check") return { riggable: true, animatable: true, animation_type: "biped", reasons: [] };
  if (type === "rigging") return { rigged_character_glb_url: glb,
    basic_animations: { walking_glb_url: glb, running_glb_url: glb } };
  if (type === "animations") return { animation_glb_url: glb };
  if (type === "text-to-motion") return { motion_url: `${origin}/mock/motion.bvh` };
  return { model_urls: { glb: `${origin}/mock/model.glb` } };
}
