# SceneView × Meshy

Generate a preview mesh from a prompt, refine it with PBR textures, then view it in
3D and place it on a horizontal AR surface. Kotlin, Compose, Material 3,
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
allows only `POST /openapi/v2/text-to-3d`, `POST /openapi/v2/retexture` and
`GET /openapi/v2/tasks/:id`. CI never calls Meshy or spends credits.

## Run locally

Requires JDK 21, Android SDK 37 and Node 22.14 or newer. The client also works on
Node 20+. AR requires an ARCore-compatible device; the 3D viewer works without ARCore.
The pinned toolchain is in `android/gradle/libs.versions.toml` and the Gradle wrapper.

1. Start the mock proxy, without an account or credits:

   ```sh
   cd proxy
   npm ci
   npm run dev -- --var MOCK:1
   ```

   Missing `MESHY_API_KEY` also enables mock mode. Tasks progress for eight seconds
   and return a bundled CC0 Sheen Chair. A prompt containing the word `fail` produces
   a task error. The mock returns the same textured chair for previews and refinements;
   it tests task handling, not generation, and omits thumbnails.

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

The single path is prompt → preview mesh → PBR refine → AR. The preview sends
`should_texture: false` to `text-to-3d`; refinement sends the successful
`input_task_id` to `retexture`. There is no deprecated `mode: preview/refine`.
The preview becomes viewable while refinement runs and is replaced by the textured
GLB on completion. The UI shows progress, an available thumbnail and actionable errors.

Mobile defaults are documented once per language in
[`MeshyModels.kt`](android/meshy-client/src/main/kotlin/dev/sceneview/meshy/MeshyModels.kt)
and [`models.ts`](meshy-client-ts/src/models.ts): 30,000 target remeshed faces,
2K textures, `auto_size: true`, `origin_at: bottom`, `texture_model: meshy-7`, PBR
on for refinement, automatic UVs and GLB output only. Plain request data classes
and TypeScript interfaces let callers override every option.

Both clients honor `Retry-After`, including before the first poll, default to five
seconds and stop after ten minutes per task. Reads and downloads retry transient
network/5xx errors three times with 1/2/4-second backoff. Creates are never retried:
a lost create response may still mean a billed task. Check the Meshy dashboard
before generating again. Resume task retries known task reads and downloads.
Stopping the wait does not cancel the remote task or refund credits.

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
df -h /  # Stop under 9 GiB free before every Gradle build.
./gradlew --no-daemon :meshy-client:test :app:assembleDebug :app:testDebugUnitTest :app:lintDebug

cd ../proxy
npm ci && npm test && npx tsc --noEmit
cd ../meshy-client-ts
npm ci && npm test && npx tsc --noEmit
```

Client tests cover exact requests, overridable defaults, task states, error types,
Retry-After, virtual time, deadlines, retries, cancellation and credential-free
signed downloads. Kotlin additionally verifies atomic disk caching; TypeScript
returns bytes for caller-managed storage. App tests cover ViewModel transitions,
preview/refine replacement, recovery and cancellation. Proxy tests cover routing,
limits, tokens, key injection, passthrough and mock success/failure.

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
`android/app/src/debug/assets/bench/model.glb` and automatically hit-tests the
screen center until it can anchor on the first eligible horizontal plane. The CC0
Sheen Chair is a temporary stand-in for a future Meshy-generated GLB; replacement
requires changing only that file and its credit. The activity and asset are absent
from release source sets. It never constructs a Meshy client.

`MeshyArBench` logs once per second: session state, tracked horizontal plane count,
placed yes/no and model height in meters. The
[`ar-bench.sh`](tools/ci/ar-bench.sh) custom command replaces the default launch
check so `pass` requires a live process and a final tracking/placed heartbeat.
It holds 45 seconds for rendering at roughly one frame per second, then captures
`last-frame.png` and `logcat.txt`. Inspect the `meshy-ar-bench` artifact: a green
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

| Operation with standard `latest` geometry | API credits |
| --- | ---: |
| Text mesh preview | 20 |
| Retexture at 2K with PBR | 10 |
| Preview + refine | 30 |
| Mock mode / CI | 0 |

Source: [Meshy API pricing](https://docs.meshy.ai/api/pricing), checked December 3,
2026. Prices can change, and `latest` can resolve to a newer geometry model.

Use real user authentication or Play Integrity and enforce per-user quotas.
`APP_TOKEN` only limits casual abuse because an APK can be inspected. Configure
Meshy's per-key monthly credit limit and IP allowlist; a Worker needs controlled
egress for a fixed IP allowlist. The allow-list and 15 MiB body limit do not prevent
expensive valid requests from an authorized client.

Meshy keeps generated files for **at most three days** on standard accounts, and
signed URLs expire. Download successful results immediately and **keep your own
copy**; reading the task again does not renew the signed URL. Enterprise retention
is an exception. See [asset retention](https://docs.meshy.ai/api/v2/asset-retention.md).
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
