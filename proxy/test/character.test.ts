import { afterEach, describe, expect, it, vi } from "vitest";
import worker, { type Env } from "../src/index";
const env: Env = { MOCK: "1", ASSETS: { fetch: async () => new Response("glTFanimated") } };
function req(path: string, body?: unknown, method = body === undefined ? "GET" : "POST") {
  return new Request(`https://proxy.example/openapi/v2/${path}`, { method,
    ...(body === undefined ? {} : { body: JSON.stringify(body) }) });
}
async function create(route: string, input: unknown, config = env) {
  const response = await worker.fetch(req(route, input), config);
  expect(response.status).toBe(202);
  return await response.json() as { id: string; input: unknown };
}
afterEach(() => { vi.useRealTimers(); vi.unstubAllGlobals(); });

describe("character mock flow", () => {
  it("rigs this flow, returns separate basic URLs, applies actions and text motion", async () => {
    vi.useFakeTimers();
    const model = await create("text-to-3d", { prompt: "a character in a T pose" });
    const rig = await create("rigging", { input_task_id: model.id, height_meters: 1.7,
      model_url: "https://evil.example/rig.glb", include_fingers: true, extra: "drop" });
    expect(rig.input).toEqual({ input_task_id: model.id, height_meters: 1.7, animation_type: "biped" });
    vi.advanceTimersByTime(8000);
    const result = await (await worker.fetch(req(`tasks/${rig.id}`), env)).json();
    expect(result).toMatchObject({ type: "rig", status: "SUCCEEDED", output: {
      rigged_character_glb_url: "https://proxy.example/mock/character.glb",
      basic_animations: { walking_glb_url: "https://proxy.example/mock/character.glb", running_glb_url: "https://proxy.example/mock/character.glb" },
    } });
    const check = await create("rigging/check", { input_task_id: model.id });
    const action = await create("animations", { rig_task_id: rig.id, action_ids: [0, 28, 591, 326] });
    const motion = await create("text-to-motion", { prompt: "wave and bow", duration: 4.5, mode: "prime", post_process: "expensive" });
    expect(motion.input).toEqual({ prompt: "wave and bow", duration: 4.5, mode: "swift" });
    await create("animations", { rig_task_id: rig.id, motion_task_id: motion.id });
    vi.advanceTimersByTime(8000);
    expect(await (await worker.fetch(req(`tasks/${check.id}`), env)).json()).toMatchObject({
      type: "rig-check", output: { riggable: true, reasons: [] },
    });
    expect(await (await worker.fetch(req(`tasks/${action.id}`), env)).json()).toMatchObject({
      type: "animate", output: { animation_glb_url: "https://proxy.example/mock/character.glb" },
    });
    const asset = await worker.fetch(new Request("https://proxy.example/mock/character.glb"), { ...env, APP_TOKEN: "private" });
    expect(await asset.text()).toBe("glTFanimated");
  });
  it("rejects arbitrary task IDs and tasks of the wrong kind", async () => {
    expect((await worker.fetch(req("rigging", { input_task_id: "other-task" }), env)).status).toBe(400);
    const model = await create("text-to-3d", { prompt: "character" });
    expect((await worker.fetch(req("animations", { rig_task_id: model.id, action_id: 28 }), env)).status).toBe(400);
    const rig = await create("rigging", { input_task_id: model.id });
    expect((await worker.fetch(req("animations", { rig_task_id: rig.id, motion_task_id: model.id }), env)).status).toBe(400);
  });
  it("enforces bounds, selectors and the server action allowlist", async () => {
    const model = await create("text-to-3d", { prompt: "character" });
    const rig = await create("rigging", { input_task_id: model.id });
    for (const input of [{ action_id: 9999 }, { action_ids: [28, 28] }, { action_ids: [] },
      { action_ids: Array(11).fill(28) }, { action_id: 28, motion_task_id: "motion" }, {}]) {
      expect((await worker.fetch(req("animations", { rig_task_id: rig.id, ...input }), env)).status).toBe(400);
    }
    for (const height_meters of [-1, 0, .19, 2.51, "1.7"])
      expect((await worker.fetch(req("rigging", { input_task_id: model.id, height_meters }), env)).status).toBe(400);
    for (const duration of [1.5, 10.5, 2.25, "4"])
      expect((await worker.fetch(req("text-to-motion", { prompt: "jump", duration }), env)).status).toBe(400);
    for (const prompt of ["", " ", "x".repeat(401)])
      expect((await worker.fetch(req("text-to-motion", { prompt }), env)).status).toBe(400);
    for (const duration of [2, 4.5, 10]) await create("text-to-motion", { prompt: "jump", duration });
  });
});

describe("production character policy", () => {
  it("persists provenance and rebuilds bodies before paid forwarding", async () => {
    const records = new Map<string, string>();
    const upstream = vi.fn().mockImplementation(async (_url, init) =>
      Response.json({ id: init.method === "POST" ? `task-${records.size}` : "read", status: "PENDING" }, { status: 202 }));
    vi.stubGlobal("fetch", upstream);
    const production: Env = { ...env, MOCK: undefined, MESHY_API_KEY: "secret", TASKS: {
      get: async key => records.get(key) ?? null,
      put: async (key, value) => { records.set(key, value); },
    } };
    const model = await create("text-to-3d", { prompt: "character" }, production);
    await create("rigging", { input_task_id: model.id, model_url: "https://untrusted.example/a.glb", target_formats: ["fbx"], height_meters: 1.8 }, production);
    expect(JSON.parse(upstream.mock.calls[1][1].body)).toEqual({ input_task_id: model.id, height_meters: 1.8, animation_type: "biped" });
    expect(upstream.mock.calls[1][1].headers.Authorization).toBe("Bearer secret");
    const count = upstream.mock.calls.length;
    expect((await worker.fetch(req("rigging", { input_task_id: "outside-flow" }), production)).status).toBe(400);
    expect(upstream).toHaveBeenCalledTimes(count);
  });
  it("fails closed if the durable task store is missing", async () => {
    const upstream = vi.fn(); vi.stubGlobal("fetch", upstream);
    expect((await worker.fetch(req("rigging", { input_task_id: "task-123" }), {
      ...env, MOCK: undefined, MESHY_API_KEY: "secret",
    })).status).toBe(503);
    expect(upstream).not.toHaveBeenCalled();
  });
  it("serves a free mock library, and pins production queries to allowed IDs", async () => {
    expect(await (await worker.fetch(req("animations/library"), env)).json()).toEqual(expect.arrayContaining([
      expect.objectContaining({ action_id: 28, key: "Big_Wave_Hello", rig_type: "biped" }),
    ]));
    const upstream = vi.fn().mockResolvedValue(Response.json([])); vi.stubGlobal("fetch", upstream);
    await worker.fetch(req("animations/library?search=anything"), { ...env, MOCK: undefined, MESHY_API_KEY: "secret" });
    expect(upstream.mock.calls[0][0]).toBe("https://api.meshy.ai/openapi/v2/animations/library?action_ids=0,28,591,326");
  });
});
