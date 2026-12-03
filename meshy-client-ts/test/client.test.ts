import { afterEach, describe, expect, it, vi } from "vitest";
import { MeshyClient, MeshyException, type MeshyTask } from "../src/index";

function task(status = "PENDING", id = "task-123"): MeshyTask {
  return {
    id,
    status,
    progress: status === "SUCCEEDED" ? 100 : 0,
    output:
      status === "SUCCEEDED"
        ? { model_urls: { glb: "https://storage.example/model.glb?signed=yes" } }
        : null,
  };
}
function response(body: unknown, status = 200, retry?: string): Response {
  return Response.json(body, {
    status,
    headers: retry === undefined ? {} : { "Retry-After": retry },
  });
}
function harness(timeoutMillis?: number) {
  let now = 0;
  const delays: number[] = [];
  const fetch = vi.fn<typeof globalThis.fetch>();
  const client = new MeshyClient({
    baseUrl: "https://proxy.example/",
    headers: { "X-App-Token": "app-token", Authorization: "Bearer server-only-key" },
    fetch,
    delay: async (milliseconds) => {
      delays.push(milliseconds);
      now += milliseconds;
    },
    clockMillis: () => now,
    timeoutMillis,
  });
  return { client, fetch, delays, now: () => now };
}
async function collect(client: MeshyClient, signal?: AbortSignal): Promise<MeshyTask[]> {
  const tasks: MeshyTask[] = [];
  for await (const update of client.awaitTask("task-123", signal)) tasks.push(update);
  return tasks;
}
afterEach(() => vi.useRealTimers());

describe("requests", () => {
  it("sends exactly the documented text preview JSON and API headers", async () => {
    const h = harness();
    h.fetch.mockResolvedValue(response(task(), 202, "2"));
    await h.client.createTextPreview("a wooden chair");
    const [url, init] = h.fetch.mock.calls[0];
    expect(url).toBe("https://proxy.example/openapi/v2/text-to-3d");
    expect(init?.method).toBe("POST");
    expect(init?.headers).toEqual({
      "X-App-Token": "app-token",
      Authorization: "Bearer server-only-key",
      "Content-Type": "application/json",
    });
    expect(JSON.parse(init?.body as string)).toEqual({
      prompt: "a wooden chair",
      should_texture: false,
      ai_model: "latest",
      auto_size: true,
      origin_at: "bottom",
      target_formats: ["glb"],
      should_remesh: true,
      target_polycount: 30000,
    });
  });
  it("uses retexture with automatic UVs", async () => {
    const h = harness();
    h.fetch.mockResolvedValue(response(task(), 202));
    await h.client.createRefine({ input_task_id: "preview-123", texture_prompt: "oiled walnut" });
    expect(h.fetch.mock.calls[0][0]).toBe("https://proxy.example/openapi/v2/retexture");
    expect(JSON.parse(h.fetch.mock.calls[0][1]?.body as string)).toEqual({
      input_task_id: "preview-123",
      texture_prompt: "oiled walnut",
      texture_model: "meshy-7",
      uv_mode: "auto",
      enable_pbr: true,
      texture_resolution: "2k",
      target_formats: ["glb"],
    });
  });
  it("lets callers override defaults", async () => {
    const h = harness();
    h.fetch.mockResolvedValue(response(task(), 202));
    await h.client.createTextPreview({
      prompt: "a chair",
      target_polycount: 10000,
      auto_size: false,
    });
    expect(JSON.parse(h.fetch.mock.calls[0][1]?.body as string)).toMatchObject({
      target_polycount: 10000,
      auto_size: false,
    });
  });
  it("validates prompts and IDs before sending requests", async () => {
    const h = harness();
    await expect(h.client.createTextPreview(" ")).rejects.toThrow(TypeError);
    await expect(h.client.createTextPreview("a".repeat(801))).rejects.toThrow(TypeError);
    await expect(h.client.getTask("../escape")).rejects.toThrow(TypeError);
    await expect(
      h.client.createRefine({ input_task_id: "../x", texture_prompt: "wood" }),
    ).rejects.toThrow(TypeError);
    await expect(h.client.downloadGlb(task("SUCCEEDED", "../x"))).rejects.toThrow(TypeError);
    expect(h.fetch).not.toHaveBeenCalled();
  });
});

describe("polling", () => {
  it("honors creation and read Retry-After on virtual time", async () => {
    const h = harness();
    h.fetch
      .mockResolvedValueOnce(response(task(), 202, "2"))
      .mockResolvedValueOnce(response(task(), 200, "3"))
      .mockResolvedValueOnce(response(task("IN_PROGRESS"), 200, "7"))
      .mockResolvedValueOnce(response(task("SUCCEEDED")));
    await h.client.createTextPreview("a chair");
    expect((await collect(h.client)).map((update) => update.status)).toEqual([
      "PENDING",
      "IN_PROGRESS",
      "SUCCEEDED",
    ]);
    expect(h.delays).toEqual([2000, 3000, 7000]);
    expect(h.now()).toBe(12000);
    expect(
      h.fetch.mock.calls
        .slice(1)
        .every(([url]) => url === "https://proxy.example/openapi/v2/tasks/task-123"),
    ).toBe(true);
  });
  it("defaults missing Retry-After to five seconds", async () => {
    const h = harness();
    h.fetch
      .mockResolvedValueOnce(response(task()))
      .mockResolvedValueOnce(response(task("SUCCEEDED")));
    await collect(h.client);
    expect(h.delays).toEqual([5000]);
  });
  it("emits the failed final state before surfacing task_error", async () => {
    const h = harness();
    const taskError = { type: "invalid_input", message: "No clear object found." };
    h.fetch.mockResolvedValue(response({ ...task("FAILED"), task_error: taskError }));
    const states: string[] = [];
    const run = async () => {
      for await (const update of h.client.awaitTask("task-123")) states.push(update.status);
    };
    await expect(run()).rejects.toMatchObject({ kind: "TaskFailed", details: { taskError } });
    expect(states).toEqual(["FAILED"]);
  });
  it("stops on canceled tasks", async () => {
    const h = harness();
    h.fetch.mockResolvedValue(response(task("CANCELED")));
    await expect(collect(h.client)).rejects.toMatchObject({ kind: "TaskFailed" });
    expect(h.fetch).toHaveBeenCalledTimes(1);
  });
  it("continues through unknown statuses and fields", async () => {
    const h = harness();
    h.fetch
      .mockResolvedValueOnce(response({ ...task("NEW_STATE"), future: true }, 200, "1"))
      .mockResolvedValueOnce(response(task("SUCCEEDED")));
    expect((await collect(h.client)).map((update) => update.status)).toEqual([
      "NEW_STATE",
      "SUCCEEDED",
    ]);
  });
  it("includes waits in the overall timeout", async () => {
    const h = harness(3000);
    h.fetch.mockResolvedValue(response(task(), 200, "5"));
    await expect(collect(h.client)).rejects.toMatchObject({ kind: "Timeout" });
    expect(h.now()).toBe(3000);
    expect(h.fetch).toHaveBeenCalledTimes(1);
  });
  it("bounds a hanging fetch by the overall timeout", async () => {
    vi.useFakeTimers();
    const h = harness(3000);
    h.fetch.mockImplementation(
      (_url, init) =>
        new Promise((_resolve, reject) => {
          init?.signal?.addEventListener("abort", () => reject(init.signal?.reason));
        }),
    );
    const assertion = expect(collect(h.client)).rejects.toMatchObject({ kind: "Timeout" });
    await vi.advanceTimersByTimeAsync(3000);
    await assertion;
  });
  it("forwards cancellation to an in-flight fetch without retrying", async () => {
    const h = harness();
    const controller = new AbortController();
    h.fetch.mockImplementation(
      (_url, init) =>
        new Promise((_resolve, reject) => {
          init?.signal?.addEventListener("abort", () => reject(init.signal?.reason));
        }),
    );
    const result = collect(h.client, controller.signal);
    const assertion = expect(result).rejects.toMatchObject({ name: "AbortError" });
    controller.abort();
    await assertion;
    expect(h.fetch).toHaveBeenCalledTimes(1);
    expect(h.delays).toEqual([]);
  });
  it("rejects already-aborted signals without calling fetch", async () => {
    const h = harness();
    const controller = new AbortController();
    controller.abort();
    await expect(collect(h.client, controller.signal)).rejects.toMatchObject({
      name: "AbortError",
    });
    expect(h.fetch).not.toHaveBeenCalled();
  });
});

describe("errors and retries", () => {
  it.each([
    [400, "BadRequest"],
    [401, "Unauthorized"],
    [402, "InsufficientCredits"],
    [403, "BadRequest"],
    [404, "BadRequest"],
  ])("maps HTTP %s, including message-only bodies", async (status, kind) => {
    const h = harness();
    h.fetch.mockResolvedValue(response({ message: "Actionable message" }, status as number));
    await expect(h.client.getTask("task-123")).rejects.toMatchObject({ kind });
    expect(h.fetch).toHaveBeenCalledTimes(1);
  });
  it.each([
    ["rate_limit_exceeded", "9", 9, "Too many requests. Wait 9 seconds."],
    ["rate_limit_exceeded", undefined, undefined, "Too many requests."],
    ["pending_task_limit_reached", undefined, undefined,
      "Too many tasks are queued. Wait for one to finish."],
    ["pending_task_limit_reached", "8", 8,
      "Too many tasks are queued. Wait for one to finish."],
    ["future_code", "4", 4, "Meshy guidance"],
    [undefined, undefined, undefined, "Meshy guidance"],
  ])("selects rate-limit guidance by code %s with header %s", async (code, header, retryAfter, message) => {
    const h = harness();
    h.fetch.mockResolvedValue(
      response({ code, message: "Meshy guidance" }, 429, header as string | undefined),
    );
    await expect(h.client.getTask("task-123")).rejects.toMatchObject({
      kind: "RateLimited", message, details: { code, retryAfter },
    });
    expect(h.fetch).toHaveBeenCalledTimes(1);
  });
  it("retries a transient read with backoff then succeeds", async () => {
    const h = harness();
    h.fetch
      .mockResolvedValueOnce(response({}, 503))
      .mockResolvedValueOnce(response(task("SUCCEEDED")));
    expect((await h.client.getTask("task-123")).status).toBe("SUCCEEDED");
    expect(h.delays).toEqual([1000]);
  });
  it("bounds retries and never retries a billable create", async () => {
    const h = harness();
    h.fetch.mockResolvedValue(response({}, 503));
    await expect(h.client.getTask("task-123")).rejects.toMatchObject({ kind: "Network" });
    expect(h.delays).toEqual([1000, 2000, 4000]);
    await expect(h.client.createTextPreview("a chair")).rejects.toMatchObject({ kind: "Network" });
    expect(h.fetch).toHaveBeenCalledTimes(5);
  });
  it("wraps network errors with bounded backoff", async () => {
    const h = harness();
    h.fetch.mockRejectedValue(new TypeError("Offline"));
    await expect(h.client.getTask("task-123")).rejects.toBeInstanceOf(MeshyException);
    expect(h.delays).toEqual([1000, 2000, 4000]);
  });
  it("rejects malformed task responses", async () => {
    const h = harness();
    h.fetch.mockImplementation(async () => new Response("not json"));
    await expect(h.client.getTask("task-123")).rejects.toMatchObject({ kind: "Network" });
  });
});

describe("signed downloads", () => {
  it("returns bytes without API headers or cookies", async () => {
    const h = harness();
    h.fetch.mockResolvedValue(new Response("glTFmodel-bytes"));
    const bytes = await h.client.downloadGlb(task("SUCCEEDED"));
    expect(new TextDecoder().decode(bytes)).toBe("glTFmodel-bytes");
    expect(h.fetch.mock.calls[0]).toEqual([
      "https://storage.example/model.glb?signed=yes",
      { signal: undefined, credentials: "omit" },
    ]);
  });
  it.each(["<html>not GLB</html>", "glT", ""])("rejects invalid GLB magic: %s", async (body) => {
    const h = harness();
    h.fetch.mockResolvedValue(new Response(body));
    await expect(h.client.downloadGlb(task("SUCCEEDED"))).rejects.toMatchObject({
      kind: "BadRequest",
    });
  });
  it("cancels a slow download body without retrying", async () => {
    const h = harness();
    const controller = new AbortController();
    h.fetch.mockImplementation(
      async (_url, init) =>
        new Response(
          new ReadableStream({
            start(stream) {
              init?.signal?.addEventListener("abort", () => stream.error(init.signal?.reason));
            },
          }),
        ),
    );
    const download = h.client.downloadGlb(task("SUCCEEDED"), controller.signal);
    const assertion = expect(download).rejects.toMatchObject({ name: "AbortError" });
    controller.abort();
    await assertion;
    expect(h.fetch).toHaveBeenCalledTimes(1);
    expect(h.delays).toEqual([]);
  });
  it("rejects missing output before a download", async () => {
    const h = harness();
    await expect(h.client.downloadGlb(task())).rejects.toMatchObject({ kind: "BadRequest" });
    expect(h.fetch).not.toHaveBeenCalled();
  });
});

describe("deletion", () => {
  it("accepts an empty success body and sends API credentials only to the API", async () => {
    const h = harness();
    h.fetch.mockResolvedValue(new Response(null, { status: 200 }));
    const controller = new AbortController();
    await h.client.deleteTask("task-123", controller.signal);
    expect(h.fetch).toHaveBeenCalledExactlyOnceWith(
      "https://proxy.example/openapi/v2/tasks/task-123",
      expect.objectContaining({
        method: "DELETE", signal: controller.signal, redirect: "error", credentials: "omit",
        headers: { "X-App-Token": "app-token", Authorization: "Bearer server-only-key" },
      }),
    );
    expect(h.fetch.mock.calls[0][1]?.body).toBeUndefined();
  });
  it.each([409, 503])("surfaces HTTP %s without retrying deletion", async (status) => {
    const h = harness();
    h.fetch.mockResolvedValue(response({ message: "Task is running" }, status));
    await expect(h.client.deleteTask("task-123")).rejects.toMatchObject({
      kind: status === 409 ? "BadRequest" : "Network",
    });
    expect(h.fetch).toHaveBeenCalledTimes(1);
    expect(h.delays).toEqual([]);
  });
  it("rejects invalid IDs before sending and never retries a transport failure", async () => {
    const h = harness();
    await expect(h.client.deleteTask("../escape")).rejects.toThrow("Invalid task ID");
    expect(h.fetch).not.toHaveBeenCalled();
    h.fetch.mockRejectedValue(new TypeError("Offline"));
    await expect(h.client.deleteTask("task-123")).rejects.toMatchObject({ kind: "Network" });
    expect(h.fetch).toHaveBeenCalledTimes(1);
  });
  it("honors an already aborted signal without sending", async () => {
    const h = harness();
    const controller = new AbortController();
    controller.abort();
    await expect(h.client.deleteTask("task-123", controller.signal)).rejects.toMatchObject({
      name: "AbortError",
    });
    expect(h.fetch).not.toHaveBeenCalled();
  });
});
