import { afterEach, describe, expect, it, vi } from "vitest";
import worker, { type Env } from "../src/index";

const env: Env = { ASSETS: { fetch: async () => new Response("glTF") } };
const request = (path: string, method = "GET", body?: string, headers = {}) =>
  new Request(`http://localhost:8787${path}`, { method, body, headers });
afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe("routes and authentication", () => {
  it.each(["/", "/openapi/v2/tasks", "/openapi/v2/tasks/a/stream", "/openapi/v2/tasks/a%2Fb"])(
    "rejects %s",
    async (path) => {
      expect((await worker.fetch(request(path), env)).status).toBe(404);
    },
  );
  it("rejects methods outside the allow-list", async () => {
    expect((await worker.fetch(request("/openapi/v2/tasks/id", "DELETE"), env)).status).toBe(404);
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
        request("/openapi/v2/retexture", "POST", "{}", {
          "X-App-Token": "app",
          Authorization: "client-value",
        }),
        { ...env, MESHY_API_KEY: "secret-test-key", APP_TOKEN: "app" },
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

describe("stateless mock", () => {
  it.each(["text-to-3d", "retexture"])("runs %s without contacting Meshy", async (type) => {
    vi.useFakeTimers();
    vi.setSystemTime(1_800_000_000_000);
    const upstream = vi.fn();
    vi.stubGlobal("fetch", upstream);
    const created = await worker.fetch(
      request(`/openapi/v2/${type}`, "POST", '{"prompt":"a chair"}'),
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
    expect(initial.input).toEqual({ prompt: "a chair" });
    if (type === "text-to-3d") expect(initial.result).toBe(initial.id);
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
    await worker.fetch(request("/mock/model.glb"), { ASSETS: { fetch: assetFetch } });
    expect(new URL(assetFetch.mock.calls[0][0].url).pathname).toBe("/model.glb");
  });
  it("serves only the known asset in mock mode, without the app token", async () => {
    expect(
      await (await worker.fetch(request("/mock/model.glb"), { ...env, APP_TOKEN: "app" })).text(),
    ).toBe("glTF");
    expect((await worker.fetch(request("/mock/unknown"), env)).status).toBe(404);
    expect(
      (await worker.fetch(request("/mock/model.glb"), { ...env, MESHY_API_KEY: "real" })).status,
    ).toBe(404);
  });
});
