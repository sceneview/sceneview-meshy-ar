# SceneView × Meshy

Generate a preview mesh from a prompt, review it in 3D, choose whether to add PBR
textures, then place the textured model on a horizontal AR surface. Kotlin, Compose, Material 3,
SceneView **4.79.0**, Meshy API v2. Apache 2.0.

```text
android/          Gradle app and reusable Kotlin/JVM meshy-client
meshy-client-ts/  Dependency-free fetch client for servers
proxy/            Cloudflare Worker with an allow-list and offline mock
tools/ci/        AR placement verdict script
```

This layout leaves room for a later iOS sample using the same proxy and API shape.

```text
Android app ── task JSON + optional X-App-Token ──▶ Worker proxy ── Bearer secret ──▶ Meshy
Android app ◀──────────────── task status + signed asset URLs ────────────────────────┘
Android app ── no API credentials ──▶ signed GLB / thumbnail URL
```

An app must never embed a Meshy API key. The proxy injects its server secret and
allows only `POST /openapi/v2/text-to-3d`, `POST /openapi/v2/retexture`,
`GET /openapi/v2/tasks/:id` and `DELETE /openapi/v2/tasks/:id`.
It rebuilds paid request bodies from shared TypeScript defaults: only `prompt` is
accepted for preview creation, and only `input_task_id` and `texture_prompt` for
retexturing. Extra fields, including texture resolution and output formats, are
dropped. Prompts must contain 1–800 characters and task IDs must match
`[A-Za-z0-9][A-Za-z0-9_-]{0,199}`; invalid inputs return 400.
CI never calls Meshy or spends credits.

## Run locally

Use JDK **21** (the Kotlin toolchain and CI version), Android SDK **37**, and
**Android Studio Rabbit 2 (2026.2.2)** or newer with AGP 9.5 support. The project
pins AGP **9.5.2** and Gradle in `android/gradle/libs.versions.toml` and the wrapper.
See Google's [Studio/AGP compatibility table](https://developer.android.com/build/releases/about-agp).

| Folder | Node requirement |
| --- | --- |
| `proxy/` | Node 22.12+ on the 22 line, 24.x or 26+ for Wrangler and Vitest |
| `meshy-client-ts/` | Same Node versions for development/tests (Vitest); Node 20+ for the built client |

CI uses JDK 21 and Node 22 for both folders. The TypeScript client has no runtime
dependencies. AR requires an ARCore-compatible device; the 3D viewer works without ARCore.

1. Start the mock proxy, without an account or credits:

   ```sh
   cd proxy
   npm ci
   npm run dev -- --var MOCK:1
   ```

   Mock mode is enabled only by `MOCK=1` (`--var MOCK:1`). Without that setting
   or a `MESHY_API_KEY`, every API route returns HTTP 500:

   ```json
   {
     "type": "server_error",
     "code": "proxy_not_configured",
     "message": "Set the MESHY_API_KEY secret, or run with --var MOCK:1."
   }
   ```

   Mock tasks progress for eight seconds and return a bundled CC0 Sheen Chair.
   A prompt containing the word `fail` produces a task error. The mock returns
   the same textured chair for previews and refinements; it tests task handling,
   not generation, and omits thumbnails.

2. Choose your USB device explicitly and forward localhost:

   ```sh
   adb -s YOUR_DEVICE_SERIAL reverse tcp:8787 tcp:8787
   ```

3. Open `android/` in Android Studio. Set `sdk.dir` in the gitignored
   `android/local.properties` if needed, or build from `android/`:

   ```sh
   cd android
   df -h /  # Stop if less than 9 GiB is available.
   ./gradlew --no-daemon :app:assembleDebug
   adb -s YOUR_DEVICE_SERIAL install -r app/build/outputs/apk/debug/app-debug.apk
   ```

   The APK path from the repository root is
   `android/app/build/outputs/apk/debug/app-debug.apk`.
   The default proxy URL is `http://localhost:8787`. Set `meshyProxyUrl` in
   `android/local.properties` or pass `-PmeshyProxyUrl=https://your-proxy.example`.
   Optional `meshyAppToken` in the same places becomes `X-App-Token`. That token is
   visible in the APK. Cleartext is allowed only for `localhost` and `127.0.0.1`.

For real generation, configure a paid Meshy API account and a key from the
[API keys page](https://www.meshy.ai/developers/keys). Copy `proxy/.dev.vars.example`
to the gitignored `proxy/.dev.vars`, enter the key locally and run `npm run dev`
without `MOCK:1`. For a Worker you deploy yourself:

```sh
cd proxy
npx wrangler secret put MESHY_API_KEY
npx wrangler secret put APP_TOKEN  # Optional; match meshyAppToken in the app build.
```

These commands configure remote secrets, not `.dev.vars`. Nothing deploys automatically.
Never put the Meshy key in Gradle properties, UI, source, logs, screenshots or an APK.

## Generation, polling and scale

The single path is prompt → preview mesh → review → Add textures → textured model → AR.
The preview sends `should_texture: false` to `text-to-3d`; after downloading it,
the ViewModel enters `PreviewReady` and displays the untextured mesh in the 3D viewer.
**Add textures** calls `addTextures()` to create the paid retexture task using the
successful `input_task_id` and original prompt. **Discard** returns to Idle without
spending anything more. There is no deprecated `mode: preview/refine`.
The preview remains viewable while refinement runs and is replaced by the textured
GLB on completion. A rejected texture POST (including 402 or 429) or a final
FAILED/CANCELED texture task returns to the same `PreviewReady`, with its error
above **Add textures**. Retrying textures requires another explicit tap and reuses
the paid preview; it never creates another geometry task. A network failure during
the create POST remains non-retryable because the texture task may already exist.
**Place in AR** is available only for the textured model.
The UI shows progress, an available thumbnail and actionable errors.

Mobile defaults are documented once per language in
[`MeshyModels.kt`](android/meshy-client/src/main/kotlin/dev/sceneview/meshy/MeshyModels.kt)
and [`models.ts`](meshy-client-ts/src/models.ts): fixed `meshy-t2.5` Smart Topology
geometry and 30,000 target triangles (the T2.5 maximum),
2K textures, `auto_size: true`, `origin_at: bottom`, `texture_model: meshy-7`, PBR
on for refinement, automatic UVs and GLB output only. Plain request data classes
and TypeScript interfaces let direct server callers override every option.
The sample proxy enforces the exported `TEXT_PREVIEW_DEFAULTS` and `REFINE_DEFAULTS`
from TypeScript instead of trusting client-supplied options: for a preview it keeps
only the prompt. Kotlin defaults apply to servers calling Meshy directly with that client.
Meshy model docs say Smart Topology ignores `should_remesh`, so neither client sends it.
The fixed model name keeps results stable when `latest` changes; `meshy-7` remains
the texture model because it supports both text prompts and PBR with every `ai_model`.

Both clients honor `Retry-After`, including before the first poll, default to five
seconds and stop after ten minutes per task. Reads and downloads retry transient
network/5xx errors three times with 1/2/4-second backoff. Creates are never retried:
a lost create response may still mean a billed task. Check the Meshy dashboard
before generating again. Resume task retries known task reads and downloads.
**Stop waiting** is hidden during `Submitting` (both create POSTs), before a task ID
is known. It appears during `Generating` and cancels local polling.
If the last known task status is `PENDING`,
it also attempts `DELETE /openapi/v2/tasks/:id`: Meshy refunds credits when the task
is still pending. If a worker has started it, Meshy returns 409 and no refund is
promised. Deletion errors are logged and ignored; deletion is never retried.
For any other last known status, the app only stops polling. The local mock also
supports deletion, with deletion records held only for that worker instance.

Meshy Retexture docs say that with `input_task_id` and kept UVs, the mesh keeps
its size and position. Otherwise it keeps its size and Meshy centers it.
`uv_mode: auto` keeps usable UVs and generates new ones otherwise. `preserve`
fails with `model_insufficient_uv` when all UVs fit in a box smaller than 5% of
the UV square. A model without UVs gets new ones in every mode.

`auto_size` estimates height in meters. The AR node puts the origin at the model's base
(`centerOrigin`), so it rests on the surface even when retexturing recentered the mesh.
AR keeps scale **1**, without fit-to-unit normalization. The height readout
uses the GLB rest-pose bounding box and current scale. Tap to place or move one
model, drag to re-anchor, twist to rotate and pinch to scale. Reset scale restores
100%. These are estimated dimensions, not measurements. SceneView's built-in
permission, ARCore availability and recovery overlays remain active.

## Reusing the Kotlin client

`android/meshy-client/` is a pure Kotlin/JVM library with no Android, UI or ViewModel
dependency. Copy the module into another Gradle build and depend on
`project(":meshy-client")`. Its public package is `dev.sceneview.meshy`.

```kotlin
val client = MeshyClient(baseUrl = "https://your-proxy.example")
val request = TextPreviewRequest(prompt = "a wooden chair", targetPolycount = 15_000)
val created = client.createTextPreview(request)
val completed = client.awaitTask(created.id).last()
val localFile = client.downloadGlb(task = completed, target = File("models/chair.glb"))
```

Supply `httpClient`, `headers`, `pollDelay`, `clockMillis` and `timeoutMillis` when
needed. Polling is a cancelable Flow. The caller chooses the file and storage
policy; downloads validate `glTF` magic, save atomically and reuse an existing valid
file. Storage requests use a separate credential-free transport. A server may use
`https://api.meshy.ai` with an Authorization header; an app must never embed that key.

## Using the client on a server

`meshy-client-ts/` has no runtime dependencies: ES2022 and `fetch` only, for Workers
and Node 20+. It can execute in browsers, but direct Meshy calls must stay on a
server to protect the key. Copy the module beside your Worker; no publish step is
needed. For Node, run `npm ci && npm run build` in the client folder and import
`meshy-client-ts/dist/index.js`; the output is standard ES2022 ESM with declarations.
`awaitTask` is an async iterator. All operations accept an `AbortSignal`;
polling has an overall timeout, including pending HTTP requests and backoff.
`downloadGlb` returns a validated `ArrayBuffer` without API headers or cookies.
`MeshyException.kind` mirrors Kotlin's typed failures.

This Worker pre-generates one catalog mesh into an R2 `CATALOG` binding. Configure
`MESHY_API_KEY` as a Worker secret and protect the endpoint with your own server
authentication before deploying it. Use a queue for larger catalogs. Refinement
uses `createRefine({ input_task_id, texture_prompt })` followed by the same iterator.

```ts
import { MeshyClient, type MeshyTask } from "./meshy-client-ts/src/index";
interface Env { MESHY_API_KEY: string; CATALOG: R2Bucket }
export default {
  async fetch(_request: Request, env: Env): Promise<Response> {
    const client = new MeshyClient({
      baseUrl: "https://api.meshy.ai",
      headers: { Authorization: `Bearer ${env.MESHY_API_KEY}` },
    });
    const created = await client.createTextPreview("a wooden chair");
    let completed: MeshyTask = created;
    for await (const task of client.awaitTask(created.id)) completed = task;
    await env.CATALOG.put("chair.glb", await client.downloadGlb(completed));
    return new Response("Catalog mesh stored.");
  },
};
```

## Tests

```sh
cd android
df -h /  # Stop under 10 GiB free before every Gradle build.
./gradlew --no-daemon :meshy-client:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug

cd ../proxy
npm ci && npm test && npx tsc --noEmit
cd ../meshy-client-ts
npm ci && npm test && npx tsc --noEmit
```

Client tests cover exact requests, overridable defaults, task states, error types,
Retry-After, virtual time, deadlines, retries, cancellation and credential-free
signed downloads. Kotlin additionally verifies atomic disk caching; TypeScript
returns bytes for caller-managed storage. App tests cover ViewModel transitions,
preview review, 402/429 texture recovery, FAILED/CANCELED recovery, safe bench paths,
explicit texture creation, discard, recovery and best-effort
queued-task deletion. Both clients test empty-body deletion, conflicts and 429
messages selected by code. Proxy tests cover routing, limits, tokens, key injection,
body rebuilding, validation, missing configuration, deletion and mock success/failure.

The Kotlin `MockProxyIntegrationTest` is opt-in. Start the mock proxy separately,
then run from `android/`:

```sh
df -h /
./gradlew --no-daemon :meshy-client:test -PmeshyProxyUrl=http://localhost:8787 \
  --tests '*MockProxyIntegrationTest'
```

The class is skipped unless `-PmeshyProxyUrl`, the `MESHY_PROXY_URL` JVM property or
environment variable is explicitly set. It checks the mock-only GLB endpoint before
any POST so it cannot accidentally spend credits. Set `MESHY_APP_TOKEN` in the test
environment if the mock requires one. Shared test fixtures contain only test helpers.

## AR test on every PR, without a phone

Every PR builds the x86_64-capable debug APK and runs JVM tests, lint and both
TypeScript suites. To limit private-repository Actions minutes, the emulator bench
runs **only on pushes to `main` and `workflow_dispatch`**, after a successful build.
PR commits do not launch the emulator. No workflow secrets or Meshy credits are used.

[`ci.yml`](.github/workflows/ci.yml) pins
[`sceneview/ar-emulator-action@v1.0.0`](https://github.com/sceneview/ar-emulator-action/tree/v1.0.0)
on API 30, x86_64, virtualscene camera and guest GPU. It downloads the debug APK
from the build artifact. There are no ABI filters excluding x86_64. The action
installs the APK and grants camera permission in its own disposable emulator.

The exported debug-only `dev.sceneview.samples.meshy/.ArBenchActivity` loads
`android/app/src/debug/assets/bench/model.glb` and automatically hit-tests a
point just above the screen center (then the center) until it can anchor on the first eligible
horizontal plane. The CC0
Sheen Chair is a temporary stand-in for a future Meshy-generated GLB; replacement
requires changing only that file and its credit. The activity and asset are absent
from release source sets. It never constructs a Meshy client.

`bench/model-centered.glb` is a recentered copy of the same chair, with its pivot at
the bounding-box center. It exercises `centerOrigin` when the source base is below
its pivot, as can happen after Retexture. The optional `model` intent extra accepts
only GLB filenames directly under `bench/`; other paths are rejected. The default stays
`bench/model.glb` and CI is unchanged.
`bench/meshy-astronaut.glb` is a real Meshy model (Meshy 7.5, remeshed to 30,000 triangles, CC BY 4.0). Run it with `--es model bench/meshy-astronaut.glb`, or dispatch the workflow with the `model` input. Run the centered variant by hand: `adb shell am start -n dev.sceneview.samples.meshy/.ArBenchActivity --es model bench/model-centered.glb`.
Add `--ez compare true` to place both chairs side by side on one anchor (they must stand on the same floor), and
`--ef shadow_intensity 0.9` to try another strength for the contact shadow.

`MeshyArBench` logs once per second: session state, tracked horizontal plane count,
placed yes/no, model height in meters and `model=<path>`. The
[`ar-bench.sh`](tools/ci/ar-bench.sh) custom command replaces the default launch
check so `pass` requires a live process and a final tracking/placed heartbeat.
It holds 60 seconds for rendering at roughly one frame per second, captures
`view-1.png` and `view-2.png` along the way, then `last-frame.png` and `logcat.txt`.
The bench draws the model's contact shadow and prints its measured height on screen. Inspect the `meshy-ar-bench` artifact: a green
counter does not prove that the rendered object looks correct. App/placement
failures are `fail`; the action classifies emulator, camera, ARCore and installation
problems as `infra`, retries infrastructure once and reports unmeasured if it persists.

The bench proves that this APK can start an ARCore session, load the bundled GLB
and anchor it on an emulator plane. It does not test Meshy generation, real-world
tracking quality, lighting or phone performance. The action supports x86_64 images
at API 27–33, with API 30 measured most reliable; API 34+ lacks camera 0. There is
no real Depth API sensor or Geospatial/VPS environment. Validate those features
and visual quality on physical hardware before shipping. See the action's
[honest limits](https://github.com/sceneview/ar-emulator-action/tree/v1.0.0#honest-limits).

## Credits and production

| Operation with fixed `meshy-t2.5` Smart Topology geometry | API credits |
| --- | ---: |
| Text mesh preview | 5 |
| Retexture at 2K with PBR | 10 |
| Preview + refine | 15 |
| Mock mode / CI | 0 |

Source: [Meshy API pricing](https://docs.meshy.ai/api/pricing), checked December 3,
2026, and [Meshy model docs](https://docs.meshy.ai/api/v2/models.md).
The default path costs **5 + 10 = 15 credits**. Prices can change; geometry uses a
fixed model name rather than the moving `latest` alias.

Use real user authentication or Play Integrity and enforce per-user quotas.
`APP_TOKEN` only limits casual abuse because an APK can be inspected. Configure
Meshy's per-key monthly credit limit and IP allowlist; a Worker needs controlled
egress for a fixed IP allowlist. Body rebuilding locks each request to the mobile
options, but repeated valid requests can still spend credits; enforce quotas too.

Meshy keeps API outputs for **at most three days** (except Enterprise). Signed URLs
expire at `expires_at`, which is always null on Text to 3D tasks: **keep your own
copy**. Null does not mean indefinite retention. Download successful results
immediately; reading the task again does not renew the signed URL. Retexturing a
preview older than three days fails with `input_task_expired` (except Enterprise).
See [asset retention](https://docs.meshy.ai/api/v2/asset-retention.md).
The sample caches GLBs under `cacheDir/models/<taskId>.glb`; Android can evict them.
Production apps should manage durable storage and retain task IDs across process
death. This sample's ViewModel survives activity recreation, not process death.
Profile mesh complexity and texture memory on target phones; a polycount is only
a target and PBR textures contain multiple maps.

## License and sources

Code: [Apache 2.0](LICENSE). Mock and debug bench chair: CC0, Wayfair / Eric Chadwick
via [Khronos glTF-Sample-Assets](https://github.com/KhronosGroup/glTF-Sample-Assets/tree/main/Models/SheenChair).
See [mock credits](proxy/mock/CREDITS.md) and
[bench credits](android/app/src/debug/assets/bench/CREDITS.md).
SceneView dependencies retain their licenses; Meshy usage follows Meshy's terms.

Exact tagged SceneView APIs are listed in [SCENEVIEW_API.md](SCENEVIEW_API.md).
Meshy shapes follow the [v2 task](https://docs.meshy.ai/api/v2/tasks),
[text](https://docs.meshy.ai/api/v2/text-to-3d) and
[retexture](https://docs.meshy.ai/api/v2/retexture) references.
