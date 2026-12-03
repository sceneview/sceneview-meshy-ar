import { afterEach, describe, expect, it, vi } from "vitest";
import { REFINE_DEFAULTS, TEXT_PREVIEW_DEFAULTS } from "../../meshy-client-ts/src/models";
import worker, { type Env } from "../src/index";

const env: Env = { MOCK: "1", ASSETS: { fetch: async () => new Response("glTF") } };
const request = (path: string, method = "GET", body?: string, headers = {}) =>
  new Request(`http://localhost:8787${path}`, { method, body, headers });
afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe("routes and authentication", () => {
  it.each(["/", "/openapi/v2/tasks", "/openapi/v2/tasks/a/stream"])(
    "rejects %s",
    async (path) => {
      expect((await worker.fetch(request(path), env)).status).toBe(404);
    },
  );
  it("rejects methods outside the allow-list", async () => {
    expect((await worker.fetch(request("/openapi/v2/tasks/id", "PATCH"), env)).status).toBe(404);
    expect((await worker.fetch(request("/openapi/v2/retexture"), env)).status).toBe(404);
  });
  it("requires the configured app token", async () => {
    expect(
      (await worker.fetch(request("/openapi/v2/tasks/id"), { ...env, APP_TOKEN: "app" })).status,
    ).toBe(401);
  });
  it("limits both declared and actual body size", async () => {
    expect(
      (
        await worker.fetch(
          request("/openapi/v2/text-to-3d", "POST", "{}", { "Content-Length": "16000000" }),
          env,
        )
      ).status,
    ).toBe(413);
    expect(
      (
        await worker.fetch(
          request("/openapi/v2/text-to-3d", "POST", "x".repeat(15 * 1024 * 1024 + 1)),
          env,
        )
      ).status,
    ).toBe(413);
  });
  it("rejects invalid mock JSON", async () => {
    expect((await worker.fetch(request("/openapi/v2/text-to-3d", "POST", "[]"), env)).status).toBe(
      400,
    );
  });
});

describe("upstream", () => {
  it.each([202, 400, 401, 402, 403, 404, 429, 503])(
    "passes status %s, body and timing headers, injecting only the worker key",
    async (status) => {
      const payload = JSON.stringify({ message: "upstream" });
      const fetchMock = vi.fn().mockResolvedValue(
        new Response(payload, {
          status,
          headers: {
            "Retry-After": "7",
            Location: "/openapi/v2/tasks/abc",
            "Content-Type": "application/json",
          },
        }),
      );
      vi.stubGlobal("fetch", fetchMock);
      const response = await worker.fetch(
        request("/openapi/v2/retexture", "POST", JSON.stringify({
          input_task_id: "preview-123", texture_prompt: "a chair",
        }), {
          "X-App-Token": "app",
          Authorization: "client-value",
        }),
        { ...env, MOCK: undefined, MESHY_API_KEY: "secret-test-key", APP_TOKEN: "app" },
      );
      expect(fetchMock).toHaveBeenCalledWith(
        "https://api.meshy.ai/openapi/v2/retexture",
        expect.objectContaining({
          method: "POST",
          headers: { Authorization: "Bearer secret-test-key", "Content-Type": "application/json" },
        }),
      );
      expect(response.status).toBe(status);
      expect(response.headers.get("Retry-After")).toBe("7");
      expect(response.headers.get("Location")).toBe("/openapi/v2/tasks/abc");
      expect(await response.text()).toBe(payload);
      expect(JSON.stringify([...response.headers])).not.toContain("secret-test-key");
    },
  );
});

describe("offline mock", () => {
  it.each(["text-to-3d", "retexture"])("runs %s without contacting Meshy", async (type) => {
    vi.useFakeTimers();
    vi.setSystemTime(1_800_000_000_000);
    const upstream = vi.fn();
    vi.stubGlobal("fetch", upstream);
    const created = await worker.fetch(
      request(`/openapi/v2/${type}`, "POST", JSON.stringify(type === "text-to-3d"
        ? { prompt: "a chair" }
        : { input_task_id: "preview-123", texture_prompt: "a chair" })),
      { ...env, MOCK: "1", MESHY_API_KEY: "unused" },
    );
    const initial = (await created.json()) as {
      id: string;
      input: unknown;
      output: unknown;
      status: string;
      result?: string;
    };
    expect(created.status).toBe(202);
    expect(created.headers.get("Retry-After")).toBe("1");
    expect(initial.status).toBe("PENDING");
    expect(initial.output).toBeNull();
    expect(initial.input).toEqual(type === "text-to-3d"
      ? { ...TEXT_PREVIEW_DEFAULTS, prompt: "a chair" }
      : { ...REFINE_DEFAULTS, input_task_id: "preview-123", texture_prompt: "a chair" });
    if (type === "text-to-3d") {
      expect(initial.result).toBe(initial.id);
      expect(initial.input).toMatchObject({ ai_model: "meshy-t2.5", target_polycount: 30000 });
      expect(initial.input).not.toHaveProperty("should_remesh");
    }
    vi.advanceTimersByTime(4000);
    const midway = (await (
      await worker.fetch(request(`/openapi/v2/tasks/${initial.id}`), env)
    ).json()) as { status: string; progress: number };
    expect(midway).toMatchObject({ status: "IN_PROGRESS", progress: 50 });
    vi.advanceTimersByTime(4000);
    const final = await worker.fetch(request(`/openapi/v2/tasks/${initial.id}`), env);
    expect(await final.json()).toMatchObject({
      status: "SUCCEEDED",
      progress: 100,
      output: { model_urls: { glb: "http://localhost:8787/mock/model.glb" } },
    });
    expect(final.headers.has("Retry-After")).toBe(false);
    expect(upstream).not.toHaveBeenCalled();
  });
  it("ends a fail prompt with task_error", async () => {
    vi.useFakeTimers();
    const initial = (await (
      await worker.fetch(request("/openapi/v2/text-to-3d", "POST", '{"prompt":"please fail"}'), env)
    ).json()) as { id: string };
    vi.advanceTimersByTime(8000);
    expect(
      await (await worker.fetch(request(`/openapi/v2/tasks/${initial.id}`), env)).json(),
    ).toMatchObject({
      status: "FAILED",
      output: null,
      task_error: { type: "invalid_input", code: "invalid_input" },
    });
  });
  it("maps the public mock URL to the single asset directory", async () => {
    const assetFetch = vi.fn(async (_request: Request) => new Response("glTF"));
    await worker.fetch(request("/mock/model.glb"), { MOCK: "1", ASSETS: { fetch: assetFetch } });
    expect(new URL(assetFetch.mock.calls[0][0].url).pathname).toBe("/model.glb");
  });
  it("serves only the known asset in mock mode, without the app token", async () => {
    expect(
      await (await worker.fetch(request("/mock/model.glb"), { ...env, APP_TOKEN: "app" })).text(),
    ).toBe("glTF");
    expect((await worker.fetch(request("/mock/unknown"), env)).status).toBe(404);
    expect(
      (await worker.fetch(request("/mock/model.glb"), {
        ...env, MOCK: undefined, MESHY_API_KEY: "real",
      })).status,
    ).toBe(404);
  });
});

describe("configuration and request rebuilding", () => {
  it.each([
    ["/openapi/v2/text-to-3d", "POST"],
    ["/openapi/v2/retexture", "POST"],
    ["/openapi/v2/tasks/task-123", "GET"],
    ["/openapi/v2/tasks/task-123", "DELETE"],
    ["/openapi/v2/unsupported", "GET"],
  ])("fails closed without configuration for %s %s", async (path, method) => {
    const upstream = vi.fn();
    vi.stubGlobal("fetch", upstream);
    for (const MOCK of [undefined, "0", "true"]) {
      const result = await worker.fetch(request(path, method), { ...env, MOCK, APP_TOKEN: "app" });
      expect(result.status).toBe(500);
      expect(await result.json()).toEqual({
        type: "server_error",
        code: "proxy_not_configured",
        message: "Set the MESHY_API_KEY secret, or run with --var MOCK:1.",
      });
    }
    expect(upstream).not.toHaveBeenCalled();
  });

  it.each(["text-to-3d", "retexture"])("rebuilds %s from shared defaults", async (route) => {
    const upstream = vi.fn().mockResolvedValue(new Response("{}", { status: 202 }));
    vi.stubGlobal("fetch", upstream);
    const input = {
      prompt: "a chair", input_task_id: "preview-123", texture_prompt: "walnut",
      texture_resolution: "8k", target_formats: ["usdz"], should_texture: true,
      ai_model: "meshy-7.1", should_remesh: true,
      target_polycount: 300000, auto_size: false, uv_mode: "preserve",
      model_url: "https://example.com/model.glb", texture_model: "meshy-n1", extra: "ignored",
    };
    const expected = route === "text-to-3d"
      ? { ...TEXT_PREVIEW_DEFAULTS, prompt: "a chair" }
      : { ...REFINE_DEFAULTS, input_task_id: "preview-123", texture_prompt: "walnut" };
    const result = await worker.fetch(
      request(`/openapi/v2/${route}`, "POST", JSON.stringify(input)),
      { ...env, MOCK: undefined, MESHY_API_KEY: "test-key" },
    );
    expect(result.status).toBe(202);
    expect(JSON.parse(upstream.mock.calls[0][1].body)).toEqual(expected);
    const mocked = await worker.fetch(
      request(`/openapi/v2/${route}`, "POST", JSON.stringify(input)), env,
    );
    expect(await mocked.json()).toMatchObject({ input: expected });
  });

  it.each(["text-to-3d", "retexture"])("validates %s prompts before forwarding", async (route) => {
    const upstream = vi.fn();
    vi.stubGlobal("fetch", upstream);
    for (const prompt of [undefined, null, 123, "", "  ", "x".repeat(801)]) {
      const input = route === "text-to-3d" ? { prompt }
        : { input_task_id: "preview-123", texture_prompt: prompt };
      const result = await worker.fetch(
        request(`/openapi/v2/${route}`, "POST", JSON.stringify(input)),
        { ...env, MOCK: undefined, MESHY_API_KEY: "test-key" },
      );
      expect(result.status).toBe(400);
    }
    expect(upstream).not.toHaveBeenCalled();
  });

  it.each(["text-to-3d", "retexture"])("accepts %s prompt length boundaries", async (route) => {
    for (const prompt of ["x", "x".repeat(800)]) {
      const input = route === "text-to-3d" ? { prompt }
        : { input_task_id: "preview-123", texture_prompt: prompt };
      expect((await worker.fetch(
        request(`/openapi/v2/${route}`, "POST", JSON.stringify(input)), env,
      )).status).toBe(202);
    }
  });

  it("rejects malformed JSON and invalid refine task IDs before forwarding", async () => {
    const upstream = vi.fn();
    vi.stubGlobal("fetch", upstream);
    const production = { ...env, MOCK: undefined, MESHY_API_KEY: "test-key" };
    for (const body of ["{", "[]", "null", "123"]) {
      expect((await worker.fetch(
        request("/openapi/v2/retexture", "POST", body), production,
      )).status).toBe(400);
    }
    for (const id of [undefined, null, 123, "", "../id", "a/b", "a%2Fb", "x".repeat(201)]) {
      expect((await worker.fetch(request("/openapi/v2/retexture", "POST", JSON.stringify({
        input_task_id: id, texture_prompt: "walnut",
      })), production)).status).toBe(400);
    }
    for (const method of ["GET", "DELETE"]) {
      expect((await worker.fetch(request("/openapi/v2/tasks/a%2Fb", method), production)).status)
        .toBe(400);
    }
    expect(upstream).not.toHaveBeenCalled();
  });
});

describe("task deletion", () => {
  it.each([200, 409, 404, 503])("forwards DELETE and its %s response", async (status) => {
    const payload = status === 200 ? "" : '{"message":"Delete failed"}';
    const upstream = vi.fn().mockResolvedValue(new Response(payload, { status }));
    vi.stubGlobal("fetch", upstream);
    const result = await worker.fetch(
      request("/openapi/v2/tasks/task-123", "DELETE", undefined, {
        "X-App-Token": "app", Authorization: "client-value",
      }),
      { ...env, MOCK: undefined, MESHY_API_KEY: "test-key", APP_TOKEN: "app" },
    );
    expect(upstream).toHaveBeenCalledExactlyOnceWith(
      "https://api.meshy.ai/openapi/v2/tasks/task-123",
      expect.objectContaining({ method: "DELETE", body: undefined, headers: {
        Authorization: "Bearer test-key", "Content-Type": "application/json",
      } }),
    );
    expect(result.status).toBe(status);
    expect(await result.text()).toBe(payload);
  });

  it("requires authentication for DELETE", async () => {
    expect((await worker.fetch(request("/openapi/v2/tasks/task-123", "DELETE"), {
      ...env, APP_TOKEN: "app",
    })).status).toBe(401);
  });

  it.each(["text-to-3d", "retexture"])("deletes a pending mock %s but rejects in-progress", async (route) => {
    vi.useFakeTimers();
    const create = async () => {
      const input = route === "text-to-3d" ? { prompt: "a chair" }
        : { input_task_id: "preview-123", texture_prompt: "walnut" };
      return (await (await worker.fetch(
        request(`/openapi/v2/${route}`, "POST", JSON.stringify(input)), env,
      )).json()) as { id: string };
    };
    const pending = await create();
    const deleted = await worker.fetch(request(`/openapi/v2/tasks/${pending.id}`, "DELETE"), env);
    expect(deleted.status).toBe(200);
    expect(await deleted.text()).toBe("");
    expect((await worker.fetch(request(`/openapi/v2/tasks/${pending.id}`), env)).status).toBe(404);
    const running = await create();
    vi.advanceTimersByTime(2000);
    expect((await worker.fetch(request(`/openapi/v2/tasks/${running.id}`, "DELETE"), env)).status)
      .toBe(409);
    expect(await (await worker.fetch(request(`/openapi/v2/tasks/${running.id}`), env)).json())
      .toMatchObject({ status: "IN_PROGRESS" });
  });
});
