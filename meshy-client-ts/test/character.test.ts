import { describe, expect, it, vi } from "vitest";
import { MeshyClient, type AnimationRequest } from "../src/index";

function harness() {
  const fetch = vi.fn<typeof globalThis.fetch>().mockImplementation(async () => Response.json({
    id: "0199a8f6-3d27-7c2e-9b41-6e0c5d2f8a13", type: "rig", status: "PENDING", output: null,
  }, { status: 202 }));
  return { fetch, client: new MeshyClient({ baseUrl: "https://proxy.example", fetch }) };
}

describe("character requests", () => {
  it("sends documented rig, check, merged actions and swift motion bodies", async () => {
    const { client, fetch } = harness();
    const cases: [string, () => Promise<unknown>, unknown][] = [
      ["rigging", () => client.createRigging({ input_task_id: "textured-123" }),
        { input_task_id: "textured-123", animation_type: "biped", height_meters: 1.7 }],
      ["rigging/check", () => client.createRiggingCheck({ input_task_id: "textured-123" }), { input_task_id: "textured-123" }],
      ["animations", () => client.createAnimation({ rig_task_id: "rig-123", action_ids: [0, 28, 591, 326] }),
        { rig_task_id: "rig-123", action_ids: [0, 28, 591, 326] }],
      ["animations", () => client.createAnimation({ rig_task_id: "rig-123", motion_task_id: "motion-123" }),
        { rig_task_id: "rig-123", motion_task_id: "motion-123" }],
      ["text-to-motion", () => client.createTextToMotion({ prompt: "Wave and bow", duration: 4.5 }),
        { prompt: "Wave and bow", duration: 4.5, mode: "swift" }],
    ];
    for (const [route, call, body] of cases) {
      await call();
      const [url, init] = fetch.mock.calls.at(-1)!;
      expect(url).toBe(`https://proxy.example/openapi/v2/${route}`);
      expect(init?.method).toBe("POST");
      expect(JSON.parse(String(init?.body))).toEqual(body);
    }
  });
  it("rejects ambiguous/duplicate/oversized actions before transport", () => {
    const { client, fetch } = harness();
    for (const request of [{}, { action_id: 28, action_ids: [28] }, { action_ids: [] },
      { action_ids: [28, 28] }, { action_ids: Array.from({ length: 11 }, (_, i) => i) }, { action_id: 1.5 }]) {
      expect(() => client.createAnimation({ rig_task_id: "rig-123", ...request } as AnimationRequest)).toThrow();
    }
    for (const duration of [1.5, 10.5, 2.25, NaN])
      expect(() => client.createTextToMotion({ prompt: "jump", duration })).toThrow();
    expect(() => client.createTextToMotion({ prompt: "x".repeat(401), duration: 4 })).toThrow();
    expect(fetch).not.toHaveBeenCalled();
  });
  it("decodes the documented free array response", async () => {
    const { client, fetch } = harness();
    const library = [{ action_id: 28, name: "Big Wave Hello", key: "Big_Wave_Hello",
      category: "DailyActions", sub_category: "Interacting", rig_type: "biped", preview_url: "https://cdn.meshy.ai/wave.gif" }];
    fetch.mockResolvedValue(Response.json(library));
    expect(await client.listAnimations()).toEqual(library);
    expect(fetch.mock.calls[0][0]).toBe("https://proxy.example/openapi/v2/animations/library");
  });
  it.each(["animation_glb_url", "rigged_character_glb_url"])("downloads %s without API headers", async key => {
    const { client, fetch } = harness();
    fetch.mockResolvedValue(new Response("glTFmock"));
    await client.downloadGlb({ id: "rig-123", status: "SUCCEEDED", output: { [key]: "https://assets.meshy.ai/rig.glb" } });
    expect(fetch.mock.calls[0][0]).toBe("https://assets.meshy.ai/rig.glb");
    expect(fetch.mock.calls[0][1]?.headers).toBeUndefined();
  });
  it("never retries billable character creates", async () => {
    const { client, fetch } = harness(); fetch.mockRejectedValue(new Error("lost response"));
    await expect(client.createRigging({ input_task_id: "task-123" })).rejects.toMatchObject({ kind: "Network" });
    expect(fetch).toHaveBeenCalledTimes(1);
  });
});
