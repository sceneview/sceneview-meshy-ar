# SceneView × Meshy

An Android sample for generating a textured GLB from a prompt or photo, viewing it
in 3D, and placing one editable model on a horizontal AR surface. Kotlin, Jetpack
Compose, Material 3, SceneView **4.79.0**, Meshy API v2. Apache 2.0.

```text
Android app ── task JSON + optional X-App-Token ──▶ Worker proxy ── Bearer secret ──▶ Meshy API
Android app ◀────────────────────────── task status + signed asset URLs ────────────────┘
Android app ── no credentials ──▶ signed GLB / thumbnail URL
```

The API key is a Worker secret. It never enters the Android project or APK.

## Run locally

Requires JDK 21, Android SDK 37, Node.js 22.14 or newer, and an ARCore-compatible
Android phone for AR (Android 7.0 / API 24 minimum). The 3D viewer also works without
ARCore. The wrapper pins Gradle 9.9.2; the catalog pins AGP 9.5.2, Kotlin 2.4.21,
Compose BOM 2026.09.00, coroutines 1.11.0, OkHttp 5.5.0 and serialization 1.13.0.

1. Start the proxy in **mock mode** (no account or credits required):

   ```sh
   cd proxy
   npm ci
   npm run dev -- --var MOCK:1
   ```

   Missing `MESHY_API_KEY` also enables mock mode. Each task progresses for about
   eight seconds and returns the bundled CC0 chair. A prompt containing the word
   `fail` produces a task error. The mock returns the same textured chair even for
   preview requests; it tests task handling, not generation. It omits thumbnails.

2. Connect your own USB device and forward localhost (choose its serial):

   ```sh
   adb -s YOUR_DEVICE_SERIAL reverse tcp:8787 tcp:8787
   ```

3. Set `sdk.dir` in the gitignored `local.properties`, open in Android Studio and
   run `app`, or build and install on your chosen device:

   ```sh
   df -h /  # Keep at least 9 GiB free before a Gradle build.
   ./gradlew --no-daemon :app:assembleDebug
   adb -s YOUR_DEVICE_SERIAL install -r app/build/outputs/apk/debug/app-debug.apk
   ```

   The default proxy URL is `http://localhost:8787`. Set `meshyProxyUrl=https://your-proxy.example`
   in `local.properties`, or pass `-PmeshyProxyUrl=https://your-proxy.example` at build
   time. Optional `meshyAppToken` in the same places becomes the `X-App-Token` header.
   That token is present in the APK. Cleartext is allowed only for `localhost` and
   `127.0.0.1`; other hosts must use HTTPS. No storage permission is requested: photos
   come from Android Photo Picker and are resized to at most 1024 px, then encoded as
   JPEG at quality 85. EXIF orientation is applied.

For **real mode**, get a paid Meshy API account and a key from the
[API keys page](https://www.meshy.ai/developers/keys). Copy `proxy/.dev.vars.example`
to `proxy/.dev.vars`, enter the key locally, then run `npm run dev` without `MOCK:1`.
The file is gitignored. For a Worker you deploy yourself, configure the secrets:

```sh
cd proxy
npx wrangler secret put MESHY_API_KEY
# Optional; set matching meshyAppToken in the Android build:
npx wrangler secret put APP_TOKEN
```

These secret commands configure a remote Worker, not local `.dev.vars`. This
repository does not deploy automatically. Never put the Meshy key in Gradle
properties, UI input, source files, screenshots, logs or an APK.

## Flow and scale

Text uses `text-to-3d` with `should_texture: false`, then `retexture` with the preview's
`input_task_id`, `uv_mode: preserve`, Meshy 7 PBR textures and 2K resolution. There is
no deprecated `mode: preview/refine`. Photos use textured `image-to-3d` directly.
Generation options aim for 30,000 remeshed faces and GLB output only.

The UI shows the stage, progress and an available thumbnail. As soon as the preview
mesh succeeds it is downloaded and viewable, including in AR, while retexturing
runs. The textured GLB replaces it on completion. The client honors `Retry-After`
(including before the first poll), defaults to five seconds, and stops waiting
after ten minutes per task. It retries reads/downloads after network/5xx failures
up to three times with 1/2/4-second backoff. It never automatically retries a paid
creation. Stopping the wait does not cancel the remote task or refund credits.
A lost create response may still mean a billed task: inspect the Meshy dashboard
before generating again. Resume task retries a known task's reads/downloads.

`auto_size: true` estimates height in meters and `origin_at: bottom` puts the model
on the surface. AR uses scale **1**, with no fit-to-unit normalization. The height
readout comes from the GLB's rest-pose bounding box and follows the current scale.
Tap a horizontal plane to place or move the single model; drag to re-anchor on a
surface, twist to rotate and pinch to scale. Reset scale restores 100%. These are
estimated dimensions, not measurements. Camera permission, ARCore installation,
unsupported devices and recovery are handled by SceneView's built-in overlays.

## Tests

```sh
# Android: check free space before each build. No emulator is needed.
df -h /
./gradlew --no-daemon :app:assembleDebug :app:testDebugUnitTest :app:lintDebug

cd proxy
npm ci
npm test
npx tsc --noEmit
```

JVM tests exercise exact JSON requests, task states, errors, retries, virtual-time
polling, timeouts, signed downloads, GLB validation, caching, photo encoding and
ViewModel transitions. Worker tests cover routing, limits, tokens, key injection,
header/status/body passthrough and mock success/failure.

Lint keeps version-update and target-SDK hints because the tutorial pins its
toolchain. The Android 12 backup-rules hint remains: the sample only persists
downloadable models and thumbnails in cache, with no database or preferences.

One opt-in JVM class drives a **running mock proxy** end to end. In another terminal
start `npm run dev -- --var MOCK:1`, then from the repository root:

```sh
df -h /
./gradlew --no-daemon :app:testDebugUnitTest \
  -PmeshyProxyUrl=http://localhost:8787 \
  --tests '*MockProxyIntegrationTest'
```

The class is skipped unless `-PmeshyProxyUrl`, the `MESHY_PROXY_URL` JVM property, or
the `MESHY_PROXY_URL` environment variable is explicitly set. Only point it at mock
mode. The ordinary app's default URL does not opt tests in. If the mock has an app
token, also set `MESHY_APP_TOKEN` in the test environment.

## Credits and production

| Operation with standard `latest` geometry | API credits |
| --- | ---: |
| Text mesh preview | 20 |
| Retexture at 2K with PBR | 10 |
| Text preview + refine | 30 |
| One-call textured text model at 2K | 30 |
| Textured image-to-3D at 2K | 30 |
| Mock mode | 0 |

Source: [Meshy API pricing](https://docs.meshy.ai/api/pricing), checked December 3,
2026. Prices can change; `latest` can resolve to a newer geometry model. The two
text steps cost the same as a one-call textured task with these settings.

For production, use real user authentication or Play Integrity and enforce
per-user quotas. `APP_TOKEN` only limits casual abuse because an APK can be
inspected. Configure Meshy's per-key monthly credit limit and IP allowlist;
a Cloudflare Worker needs a suitable controlled egress arrangement for a fixed
IP allowlist. The proxy allow-list and 15 MiB body limit do not prevent expensive
valid requests from an authorized client.

Profile model complexity and texture memory on target phones. The face count is a
target, and PBR textures consume multiple maps. Keep 2K textures and a modest mesh
budget, cache completed GLBs, and show useful progress while waiting. Signed links
expire: the sample immediately downloads atomically to
`cacheDir/models/<taskId>.glb`, checks the `glTF` magic bytes and reuses the file.
Android can evict cache files; production apps should manage storage and retain
task IDs across process death. This sample retains generation state across activity
recreation via ViewModel, not across process death.

## License and sources

Code: [Apache 2.0](LICENSE). Mock chair: CC0, Wayfair / Eric Chadwick via
[Khronos glTF-Sample-Assets](https://github.com/KhronosGroup/glTF-Sample-Assets/tree/main/Models/SheenChair);
see [asset credits](proxy/mock/CREDITS.md). SceneView and its transitive dependencies
retain their own licenses. Meshy API usage and generated assets follow Meshy's terms.

The exact SceneView APIs used and their v4.79.0 source paths are listed in
[SCENEVIEW_API.md](SCENEVIEW_API.md). Meshy shapes follow the
[v2 task](https://docs.meshy.ai/api/v2/tasks), [text](https://docs.meshy.ai/api/v2/text-to-3d),
[image](https://docs.meshy.ai/api/v2/image-to-3d) and
[retexture](https://docs.meshy.ai/api/v2/retexture) references.
