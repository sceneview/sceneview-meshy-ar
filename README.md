# SceneView × Meshy: from a text prompt to a model on your floor in AR

An Android sample in Kotlin and Jetpack Compose. It generates a 3D model from a text
prompt with the [Meshy API](https://docs.meshy.ai/), lets the user review the
untextured mesh before paying for textures, and places the textured model on a real
floor in AR at its estimated real-world size, with
[SceneView](https://github.com/sceneview/sceneview) **4.79.0**.

## What it does

1. The user types a prompt, for example "a wooden dining chair".
2. Meshy **Text to 3D** returns an untextured preview mesh, shown in a 3D viewer.
3. **Add textures** starts a Meshy **Retexture** task (PBR, 2K). **Discard** stops
   there and spends nothing more.
4. The textured GLB is downloaded and its estimated height is shown in meters.
5. **Place in AR** opens the camera, detects the floor, and a tap anchors the model
   at scale 1 (one unit is one meter).

The Meshy API key never ships in the app: a small Cloudflare Worker holds it.

## Bring it to life

After a textured **humanoid in a T-pose or A-pose** is ready, tap **Bring it to life**.
The sample rigs it at **1.7 m**, downloads Walking and Running, then requests a
merged GLB with Idle, Big Wave Hello, Hip Hop Dance and Jumping Jacks. Tap the floor to place;
a second floor tap turns the character and walks there. Targets beyond 2.5 m run.
Wave and Dance play once and return to Idle. **Make it…** creates a swift Text to
Motion task, applies it to the same rig and plays the downloaded clip at the
character's current position. It never sends a Meshy key from the app.

The extra cost per character is **17 credits**: rigging 5 + four library clips
(Idle, Big Wave Hello, Hip Hop Dance, Jumping Jacks) 4 × 3. Including the existing
preview and textures, that is **32 credits**.
Each **Make it…** costs **6** (swift motion 3 + animation 3). The clients also expose
the optional **1-credit rigging check**; the UI goes straight to rigging.
A `model_not_riggable` failure refunds rigging. Props, pedestals, touching limbs and
models above 380,000 triangles are unsuitable. The existing 30,000-triangle target
is below that limit. Sources: [Rigging](https://docs.meshy.ai/api/v2/rigging.md),
[Animation](https://docs.meshy.ai/api/v2/animation.md),
[Text to Motion](https://docs.meshy.ai/api/v2/text-to-motion.md).

`character/CharacterMotion.kt` owns turning, stride speed, arrival and one-shot
state transitions, with JVM tests. `GlbGaits.kt` removes net horizontal root travel
and samples named foot/toe joints near their ground contact to estimate stride
from the GLB in meters. Movement and playback slow together on arrival; tracking
loss pauses both. No fit-to-unit scaling is applied. The model and contact shadow
are siblings under one moving parent. SceneView 4.79.0 has no ModelNode cross-fade;
transitions switch clips, and GLBs are loaded before movement begins.

Gait estimation needs named foot/toe joints and embedded float animation tracks.
Unsupported rigs fail explicitly. Grounded-foot velocity is an estimate: visually
check real Meshy exports for foot sliding, root rotation and pose discontinuities
on a phone before claiming production-quality locomotion. The CI Fox demonstrates
the mechanics; its Wave/Dance aliases replay Survey, not actual Meshy actions.

For **real** character tasks, bind a Worker KV namespace named `TASKS` before
starting generation. The Worker records every accepted task with a three-day TTL;
new paid routes reject IDs absent from that flow. Create the namespace with
`npx wrangler kv namespace create TASKS`, then add the returned ID to
`proxy/wrangler.toml`:

```toml
[[kv_namespaces]]
binding = "TASKS"
id = "YOUR_NAMESPACE_ID"
```

Without this binding the existing generation routes still work; character POSTs
fail closed with `task_store_missing`. Mock mode needs neither KV nor a key.
The server allows only action IDs **0, 28, 591, 326**, heights **0.2–2.5 m**, at most ten
distinct actions, and motion prompts of 1–400 characters with 2–10 seconds in
half-second steps. It forces swift mode and drops extra paid options. This is a
sample-wide provenance boundary; add authenticated user ownership and quotas for
a public service. KV propagation can briefly delay dependent requests across regions;
retry a rejected request only after an explicit error, never after a lost POST response.

## Repository layout

```text
android/          Android app, plus meshy-client, a plain Kotlin/JVM Meshy client
meshy-client-ts/  The same client in TypeScript for servers (fetch only, no dependencies)
proxy/            Cloudflare Worker: holds the API key, allow-list, offline mock mode
tools/ci/         AR bench script used by CI
```

```text
Android app ── task JSON + optional X-App-Token ──▶ Worker proxy ── Bearer secret ──▶ Meshy API
Android app ◀──────────────── task status + signed asset URLs ────────────────────────┘
Android app ── no API credentials ──▶ signed GLB / thumbnail URL
```

The proxy injects its server secret and allows only `POST /openapi/v2/text-to-3d`,
`POST /openapi/v2/retexture`, the character routes described above,
`GET /openapi/v2/animations/library`, `GET /openapi/v2/tasks/:id` and
`DELETE /openapi/v2/tasks/:id`. It rebuilds paid request bodies from shared
TypeScript defaults: only `prompt` is accepted for a preview, and only
`input_task_id` and `texture_prompt` for retexturing. Extra fields, including texture
resolution and output formats, are dropped. Prompts must contain 1–800 characters and
task IDs must match `[A-Za-z0-9][A-Za-z0-9_-]{0,199}`; invalid inputs return 400.

## Requirements

- JDK **21**, Android SDK **37**, and an Android Studio version that supports
  AGP **9.5** (the project pins AGP 9.5.2 in `android/gradle/libs.versions.toml`;
  see Google's [Studio/AGP compatibility table](https://developer.android.com/build/releases/about-agp)).
- Node **22.12+** (or 24.x, 26+) for the proxy and the tests of the TypeScript client.
  The built TypeScript client runs on Node 20+.
- An ARCore-compatible phone for AR. The 3D viewer works without ARCore.

## Run it without a Meshy account (mock mode)

1. Start the proxy in mock mode. It costs nothing and needs no key:

   ```sh
   cd proxy
   npm ci
   npm run dev -- --var MOCK:1
   ```

   Mock tasks progress for eight seconds and return a bundled CC0 Sheen Chair, for
   previews and textured models alike: mock mode tests task handling, not generation.
   A prompt containing the word `fail` produces a task error. Mock mode is enabled
   only by `MOCK=1`. Without it and without a `MESHY_API_KEY`, every API route
   returns HTTP 500 with the code `proxy_not_configured`.

2. Forward the proxy port to your USB device:

   ```sh
   adb -s YOUR_DEVICE_SERIAL reverse tcp:8787 tcp:8787
   ```

3. Open `android/` in Android Studio and run the `app` configuration, or build from
   the command line:

   ```sh
   cd android
   ./gradlew :app:assembleDebug
   adb -s YOUR_DEVICE_SERIAL install -r app/build/outputs/apk/debug/app-debug.apk
   ```

The default proxy URL is `http://localhost:8787`. To use another one, set
`meshyProxyUrl` in the gitignored `android/local.properties`, or pass
`-PmeshyProxyUrl=https://your-proxy.example`. An optional `meshyAppToken`, set the
same way, is sent as `X-App-Token`; it is visible in the APK. Cleartext traffic is
allowed only for `localhost` and `127.0.0.1`.

## Run it with real Meshy generation

You need a Meshy account with API access and a key from the
[API keys page](https://www.meshy.ai/developers/keys).

- **Locally**: copy `proxy/.dev.vars.example` to the gitignored `proxy/.dev.vars`,
  put your key in it, and run `npm run dev` without `MOCK:1`.
- **On your own Worker**:

  ```sh
  cd proxy
  npx wrangler secret put MESHY_API_KEY
  npx wrangler secret put APP_TOKEN  # Optional; match meshyAppToken in the app build.
  npx wrangler deploy
  ```

  Then build the app with `-PmeshyProxyUrl=` set to the URL that `deploy` prints.

Never put the Meshy key in Gradle properties, source code, logs, screenshots or an
APK. Nothing in this repository deploys automatically, and CI never calls Meshy.

## How it works

### Generation and review

The preview sends `should_texture: false` to `text-to-3d`. Once it is downloaded, the
ViewModel enters `PreviewReady` and shows the untextured mesh. **Add textures** calls
`addTextures()`, which creates the Retexture task from the preview's `input_task_id`
and the original prompt. **Discard** returns to the prompt without spending anything
more. The sample does not use the deprecated `mode: preview/refine`.

The preview stays visible while textures are generated. A rejected texture request
(including 402 and 429) or a `FAILED`/`CANCELED` texture task returns to the same
preview, with the error above **Add textures**: a retry reuses the paid preview and
never creates another geometry task. **Place in AR** is available only for the
textured model.

Mobile defaults are documented once per language, in
[`MeshyModels.kt`](android/meshy-client/src/main/kotlin/dev/sceneview/meshy/MeshyModels.kt)
and [`models.ts`](meshy-client-ts/src/models.ts): `meshy-t2.5` Smart Topology
geometry with a 30,000-triangle target, 2K textures, `auto_size: true`,
`origin_at: bottom`, `texture_model: meshy-7`, PBR for the texture pass, automatic UVs
and GLB output only. The proxy enforces the TypeScript `TEXT_PREVIEW_DEFAULTS` and
`REFINE_DEFAULTS` instead of trusting client options. A fixed model name keeps
results stable when Meshy's `latest` alias changes.

### Polling, cancellation and retries

Both clients honor `Retry-After`, poll every five seconds by default and stop after
ten minutes per task. Reads and downloads retry transient network and 5xx errors
three times (1, 2 and 4 seconds). Creates are never retried: a lost response may
still mean a billed task.

**Stop waiting** appears once a task ID is known. If the last known status is
`PENDING`, it also calls `DELETE /openapi/v2/tasks/:id`, and Meshy refunds a task
that has not started. Once a worker has started it, Meshy returns 409 and nothing is
refunded; the app only stops polling.

### Size and placement in AR

`auto_size` estimates the model's height in meters from the prompt. The AR screen
keeps scale **1**, with no fit-to-unit normalization, and moves the model's origin
to the bottom of its bounding box (`centerOrigin`), so it stands on the floor even
when a Retexture task has recentered the mesh. Tap to place or move the model, drag
to re-anchor, twist to rotate and pinch to scale; **Reset scale** restores 100 %.
The height readout uses the GLB's rest-pose bounding box: it is an estimate, not a
measurement. A contact shadow under the model grounds it on the camera feed.

The exact SceneView APIs used are listed in [SCENEVIEW_API.md](SCENEVIEW_API.md).

## Reusing the clients

`android/meshy-client/` is a pure Kotlin/JVM library with no Android dependency.
Copy the module into another Gradle build and depend on `project(":meshy-client")`.

```kotlin
val client = MeshyClient(baseUrl = "https://your-proxy.example")
val request = TextPreviewRequest(prompt = "a wooden chair", targetPolycount = 15_000)
val created = client.createTextPreview(request)
val completed = client.awaitTask(created.id).last()
val localFile = client.downloadGlb(task = completed, target = File("models/chair.glb"))
```

Polling is a cancelable Flow. Downloads check the `glTF` magic bytes, save
atomically, reuse an existing valid file and never send API credentials to the
storage host.

`meshy-client-ts/` targets Workers and Node 20+ (ES2022 and `fetch` only). Calls to
`https://api.meshy.ai` with your key must stay on a server. This Worker pre-generates
one catalog mesh into an R2 bucket:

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

Protect such an endpoint with your own authentication before deploying it.

## Tests

```sh
cd android
./gradlew :meshy-client:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug

cd ../proxy
npm ci && npm test && npx tsc --noEmit
cd ../meshy-client-ts
npm ci && npm test && npx tsc --noEmit
```

The client tests cover exact requests, defaults, task states, typed errors,
`Retry-After`, deadlines, retries, cancellation and credential-free downloads. The
app tests cover the ViewModel: preview review, texture failures and recovery,
discard and best-effort deletion of queued tasks. The proxy tests cover routing,
limits, tokens, key injection, body rebuilding, validation and mock mode.

`MockProxyIntegrationTest` runs the Kotlin client against a running mock proxy. It
is skipped unless you pass `-PmeshyProxyUrl` (or set `MESHY_PROXY_URL`), and it
checks the mock-only endpoint first so that it can never spend credits:

```sh
./gradlew :meshy-client:test -PmeshyProxyUrl=http://localhost:8787 --tests '*MockProxyIntegrationTest'
```

## AR test in CI, without a phone

Every pull request builds the debug APK and runs the JVM tests, lint and both
TypeScript suites. On pull requests, pushes to `main` and manual runs, a second job starts a real
ARCore session on an Android emulator with
[`sceneview/ar-emulator-action@v1.0.0`](https://github.com/sceneview/ar-emulator-action/tree/v1.0.0)
(API 30, x86_64). It uses no secrets and no Meshy credits.

CI also runs a second AR matrix entry with `--ez live_character true`: the licensed
Fox is placed in the replayed room, walks to two targets, plays one action and
returns to Idle using the production controller and renderer. The script requires
all five milestone logs and captures a frame at each stage. The
`meshy-ar-bench-1` artifact contains those frames; `meshy-ar-bench-0` retains the
original static placement bench. No Meshy account or credits are involved.

The debug-only `ArBenchActivity` replays an ARCore recording of a real room (from the
SceneView repository), loads a bundled GLB, hit-tests the floor and anchors the model.
[`ar-bench.sh`](tools/ci/ar-bench.sh) passes only if the app is alive and the model
is placed, and it keeps three frames and the logcat in the `meshy-ar-bench` artifact.

- The default model is the CC0 Sheen Chair (`bench/model.glb`).
- `bench/meshy-astronaut.glb` is a real Meshy model (Meshy 7.5, remeshed to 30,000
  triangles, resized to 25 cm). Pick it with the workflow's `model` input, or
  `--es model bench/meshy-astronaut.glb` on a phone.
- `bench/model-centered.glb` is the chair with its pivot at the center, to test
  bottom alignment. `--ez compare true` places both chairs side by side.

The bench proves that the APK starts an ARCore session, loads the GLB and anchors it
on a plane. It does not test Meshy generation, real-world tracking, lighting or phone
performance: check those on a real device. See the action's
[honest limits](https://github.com/sceneview/ar-emulator-action/tree/v1.0.0#honest-limits).

## Credits, costs and production

| Operation (`meshy-t2.5` Smart Topology geometry) | API credits |
| --- | ---: |
| Text to 3D preview mesh | 5 |
| Retexture at 2K with PBR | 10 |
| Kept model (preview + textures) | 15 |
| Mock mode and CI | 0 |

Source: [Meshy API pricing](https://docs.meshy.ai/api/pricing), checked December 3,
2026. Prices can change.

Before you ship:

- Authenticate real users (or use Play Integrity) and enforce per-user quotas on the
  server. `APP_TOKEN` only stops casual abuse, since an APK can be inspected.
- Set a monthly credit limit on the Meshy key. One key serves every user, and
  Meshy limits the number of tasks in progress per account.
- Keep your own copy of every result. Meshy keeps API outputs for at most three days
  (except Enterprise), signed URLs expire, and a preview older than three days can no
  longer be retextured (`input_task_expired`). See
  [asset retention](https://docs.meshy.ai/api/v2/asset-retention.md). The sample
  caches GLBs under `cacheDir/models/<taskId>.glb`, which Android can evict.
- Profile mesh complexity and texture memory on your target phones.

## License

The code is licensed under the [Apache License 2.0](LICENSE), like SceneView.

Bundled assets keep their own licenses:

- Animated Fox (mock and bench): CC BY 4.0, PixelMannen, Tom Kranis,
  Asobo Studio and scurest; converted to meters and given fixture clip aliases.
  See [mock credits](proxy/mock/CREDITS.md).
- Sheen Chair (mock and bench): CC0, Wayfair / Eric Chadwick, via
  [Khronos glTF-Sample-Assets](https://github.com/KhronosGroup/glTF-Sample-Assets/tree/main/Models/SheenChair).
  See [mock credits](proxy/mock/CREDITS.md).
- Meshy astronaut (bench): CC BY 4.0, "Thomas Gorisse, made with Meshy". See
  [bench credits](android/app/src/debug/assets/bench/CREDITS.md).
- The AR room recording is downloaded at build time from SceneView (Apache 2.0).

SceneView and its dependencies keep their licenses. Using the Meshy API is subject to
Meshy's terms of service.
