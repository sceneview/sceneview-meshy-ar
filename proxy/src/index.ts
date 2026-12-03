export interface Env {
  MESHY_API_KEY?: string;
  APP_TOKEN?: string;
  MOCK?: string;
  ASSETS: { fetch(request: Request): Promise<Response> };
}

const MAX_BODY_BYTES = 15 * 1024 * 1024;
const creates = new Set(["text-to-3d", "image-to-3d", "retexture"]);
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
      if (length > MAX_BODY_BYTES) { await reader.cancel(); return null; }
      chunks.push(value);
    }
  }
  const body = new Uint8Array(length);
  let offset = 0;
  for (const chunk of chunks) { body.set(chunk, offset); offset += chunk.length; }
  return body;
}

function mockTask(id: string, origin: string, input: unknown = {}) {
  const match = /^mock-(text-to-3d|image-to-3d|retexture)-(\d+)-(ok|fail)-[a-f0-9-]+$/.exec(id);
  if (!match) return null;
  const [, type, timestamp, outcome] = match;
  const elapsed = Math.max(0, Date.now() - Number(timestamp));
  const final = elapsed >= 8000;
  const failed = final && outcome === "fail";
  return {
    id, type, status: final ? (failed ? "FAILED" : "SUCCEEDED") : elapsed < 1000 ? "PENDING" : "IN_PROGRESS",
    progress: final ? (failed ? 90 : 100) : Math.floor(elapsed / 80),
    created_at: Number(timestamp), started_at: elapsed >= 1000 ? Number(timestamp) + 1000 : null,
    finished_at: final ? Number(timestamp) + 8000 : null,
    input, output: final && !failed ? { model_urls: { glb: `${origin}/mock/model.glb` } } : null,
    task_error: failed ? {
      type: "invalid_input", code: "invalid_input",
      message: "No clear object found. Try a prompt describing a single object.",
      doc_url: "https://docs.meshy.ai/api/v2/errors#invalid-input",
    } : null,
  };
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const url = new URL(request.url);
    const mock = env.MOCK === "1" || !env.MESHY_API_KEY;
    // Assets use signed-output semantics: no app token is needed to download them.
    if (mock && request.method === "GET" && url.pathname === "/mock/model.glb") {
      return env.ASSETS.fetch(request);
    }
    const create = /^\/openapi\/v2\/([^/]+)$/.exec(url.pathname)?.[1];
    const id = /^\/openapi\/v2\/tasks\/([^/]+)$/.exec(url.pathname)?.[1];
    const isCreate = request.method === "POST" && create !== undefined && creates.has(create);
    const isRead = request.method === "GET" && id !== undefined && taskId.test(id);
    if (!isCreate && !isRead) return error(404, "route_not_found", "Route not found.");
    if (env.APP_TOKEN && request.headers.get("X-App-Token") !== env.APP_TOKEN) {
      return error(401, "app_token_invalid", "Invalid app token.");
    }
    const body = isCreate ? await readBody(request) : undefined;
    if (body === null) return error(413, "request_too_large", "Request exceeds 15 MB.");
    if (mock) {
      if (isCreate) {
        let input: Record<string, unknown>;
        try {
          input = JSON.parse(new TextDecoder().decode(body));
          if (!input || typeof input !== "object" || Array.isArray(input)) throw new Error();
        } catch { return error(400, "request_body_invalid", "Send a JSON object."); }
        const fail = [input.prompt, input.texture_prompt].some(value => typeof value === "string" && /\bfail\b/i.test(value));
        const mockId = `mock-${create}-${Date.now()}-${fail ? "fail" : "ok"}-${crypto.randomUUID()}`;
        return json({ ...mockTask(mockId, url.origin, input), ...(create === "text-to-3d" ? { result: mockId } : {}) }, 202, {
          "Retry-After": "1", "Location": `/openapi/v2/tasks/${mockId}`,
        });
      }
      const task = mockTask(id!, url.origin);
      if (!task) return error(404, "task_not_found", "Mock task not found.");
      return json(task, 200, task.status === "PENDING" || task.status === "IN_PROGRESS" ? { "Retry-After": "1" } : {});
    }
    const upstream = await fetch(`https://api.meshy.ai${url.pathname}${url.search}`, {
      method: request.method,
      headers: { "Authorization": `Bearer ${env.MESHY_API_KEY}`, "Content-Type": "application/json" },
      body,
      redirect: "manual",
    });
    const headers = new Headers();
    for (const name of ["Content-Type", "Retry-After", "Location"]) {
      const value = upstream.headers.get(name);
      if (value !== null) headers.set(name, value);
    }
    return new Response(upstream.body, { status: upstream.status, headers });
  },
};
