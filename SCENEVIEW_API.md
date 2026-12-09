# SceneView API references — v4.79.0

Every source path below is relative to the SceneView repository, read at tag
`v4.79.0`. No source checkout changes are required.

| APIs used | Source path |
| --- | --- |
| `SceneView(autoFitContent = true)`; default environment lighting and camera manipulator; `rememberEngine`, `rememberModelLoader`, `rememberOnGestureListener(onSingleTapConfirmed)` | `sceneview/src/main/java/io/github/sceneview/SceneView.kt` |
| `rememberModelLoadState(loader, fileLocation)`; `ModelLoadState.Loading`, `.Ready.instance`, `.Failed.error` | `sceneview/src/main/java/io/github/sceneview/ModelLoadState.kt` |
| `ModelNode(modelInstance, isEditable, apply)` with default scale 1 (no `scaleToUnits`) and `centerOrigin = Position(0, -1, 0)` (bottom-center origin) | `sceneview/src/main/java/io/github/sceneview/SceneScope.kt` |
| `ModelInstance.model` | `sceneview/src/main/java/io/github/sceneview/model/ModelInstance.kt` |
| `Model.restPoseBoundingBox` (Filament box `halfExtent[1] * 2` gives height) | `sceneview/src/main/java/io/github/sceneview/model/Model.kt` |
| Runtime `ModelNode` | `sceneview/src/main/java/io/github/sceneview/node/ModelNode.kt` |
| `isEditable`, `isPositionEditable`, `isRotationEditable`, `isScaleEditable`, `scale` | `sceneview/src/main/java/io/github/sceneview/node/Node.kt` |
| `Scale(1f)` | `sceneview/src/main/java/io/github/sceneview/math/Math.kt` |
| `ARSceneView(planeFindingMode, planeRenderer, onSessionCreated, onSessionPaused, onSessionFailed, onSessionUpdated, onGestureListener, onARCoreAvailability, onCameraPermissionStateChanged)`; default camera/ARCore handlers and recovery overlays | `arsceneview/src/main/java/io/github/sceneview/ar/ARSceneView.kt` |
| `AnchorNode(anchor, apply) { ModelNode(...) }` | `arsceneview/src/main/java/io/github/sceneview/ar/ARSceneScope.kt` |
| Runtime `AnchorNode.anchor` (replacement detaches the old anchor); editable surface drag/re-anchor | `arsceneview/src/main/java/io/github/sceneview/ar/node/AnchorNode.kt` |

ARCore APIs from the transitive dependency: `Frame.hitTest(MotionEvent)`,
`Plane.type`, `Plane.trackingState`, `Plane.isPoseInPolygon`,
`HitResult.createAnchor`, `Config.PlaneFindingMode.HORIZONTAL` and
`TrackingState.TRACKING`. SceneView's DSL owns and destroys the node/anchor;
`rememberModelLoadState` owns and destroys the model when its file changes or the
screen leaves composition. Model drag delegates to the editable anchor, while
rotation and scale are applied to the model child.

The debug-only bench uses the same `ARSceneView`, model loading and anchor DSL,
plus `Frame.hitTest(x, y)` at the measured view center and
`Session.getAllTrackables(Plane::class.java)`. `Anchor.trackingState` confirms the
placed anchor is tracking. `rememberModelLoadState` accepts the debug asset path
`bench/model.glb` or `bench/model-centered.glb` directly. The optional `model`
intent extra accepts only GLB filenames directly under `bench/` (default:
`bench/model.glb`); invalid paths are rejected, and every heartbeat logs `model=<path>`.
The recentered CC0 chair has its pivot at the bounding-box center, so its base is
below zero and `centerOrigin` must lift it onto the anchor. Geometry dimensions
are unchanged; selecting this asset by hand requires no CI workflow change. Source:
`android/app/src/debug/java/dev/sceneview/samples/meshy/ArBenchActivity.kt`.
The interactive scene, tap hit test and overlay are separate functions in
`android/app/src/main/java/dev/sceneview/samples/meshy/ui/ArPlacementScreen.kt`.
Neither screen scales the mesh to a unit cube; only the 3D preview fits its camera.

The same 3D viewer displays the downloaded untextured `PreviewReady` mesh during
review and while retexturing runs. **Add textures** explicitly starts the paid
texture pass; **Discard** returns to Idle. Rejected texture POSTs (except ambiguous
network failures) and FAILED/CANCELED texture tasks return to the same preview,
ID and prompt with an error above **Add textures**. Only another explicit tap
starts a new texture task. **Place in AR** is enabled only for the
textured `Ready` model. This review step requires no additional SceneView APIs.

Meshy Retexture docs: with `input_task_id` and kept UVs, the mesh keeps its size
and position. Otherwise it keeps its size and Meshy centers it. `uv_mode: auto`
keeps usable UVs and generates new ones otherwise; `preserve` fails with
`model_insufficient_uv` when all UVs fit in a box smaller than 5% of the UV square.
A model without UVs gets new ones in every mode. The AR node retains
`centerOrigin = Position(0, -1, 0)` to handle that documented recentering by placing
the model's base on its anchor without resizing it.

Both create POSTs use `Submitting`, which hides **Stop waiting** while the task ID
is unknown. During `Generating`, **Stop waiting** stops polling and attempts
deletion only for a last known
`PENDING` task. Meshy refunds a pending deletion; a task that has started returns
409. Errors are logged and ignored. Neither creates nor deletes are retried;
**Resume task** only reads/downloads a known task.

The proxy allows task GET/DELETE and the two creation routes. It rebuilds preview
and texture POST bodies from the TypeScript client's exported defaults, accepts
only `prompt` or `input_task_id` plus `texture_prompt`, and rejects invalid prompts
or IDs with 400. Mock requires `MOCK=1`; with no key and no explicit mock, every API
route returns 500 `proxy_not_configured`. See [README.md](README.md) for setup.

Meshy model docs prescribe fixed `meshy-t2.5` Smart Topology geometry with
`target_polycount: 30000` for this face-count budget. Smart Topology ignores
`should_remesh`, so it is absent from both clients' requests. Texturing keeps
`texture_model: meshy-7` for a text prompt and PBR. The default preview + 2K
texture path costs 5 + 10 = 15 credits. The proxy uses TypeScript defaults;
Kotlin defaults apply to direct server calls. Meshy retains API outputs for at
most three days (except Enterprise); Text to 3D `expires_at` is always null,
which does not extend retention. Download your own copy immediately. Retexture
on an expired preview fails with `input_task_expired`.


## Live character animation (v4.79.0)

Checked with `git show v4.79.0:sceneview/src/main/java/io/github/sceneview/node/ModelNode.kt`
and `SceneScope.kt` in the local SceneView repository:

- `ModelNode(modelInstance, autoAnimate = false, isVisible, centerOrigin, apply)`
  prevents the default of playing every embedded clip simultaneously.
- Runtime `ModelNode.animationCount` and `node.animator.getAnimationName(index)` /
  `getAnimationDuration(index)` identify clips and their lengths.
- `playAnimation(animationIndex: Int, speed: Float = 1f, loop: Boolean = true)` and
  the overload with `animationName: String` start a clip; `stopAnimation(Int)` and
  `stopAnimation(String)` stop it. `setAnimationSpeed` has the same two overloads.
- `playingAnimations: MutableMap<Int, PlayingAnimation>` is public, main-thread-only.
  `PlayingAnimation(startTime: Long = System.nanoTime(), speed: Float = 1f,
  loop: Boolean = true)` exposes an immutable start time and mutable speed.
  SceneView multiplies elapsed time by speed, so changing speed alone would jump
  the clip time. `ClipPlayer` accumulates time and replaces the map entry with a
  corresponding start time on each AR update. Setting speed to zero freezes
  animation during tracking loss. It uses `playAnimation` / `stopAnimation` at
  clip changes. There is no ModelNode cross-fade API at this tag.
- `SceneScope.Node(apply) { … }` creates the shared moving parent. Its runtime
  `position` and `rotation` setters move both the ModelNodes and the sibling
  `FloorContactShadow`. All GLBs keep scale 1 and bottom alignment.

`LiveCharacterScreen.kt` preloads Idle/actions, Walking and Running as separate
model instances; a generated motion is another instance. Only the selected instance
is visible. The same anchor and parent survive every clip/GLB switch. ARCore
`anchor.pose.inverse().compose(hit.hitPose)` converts floor targets into that
anchor's coordinates, and targets with a height difference above 12 cm are ignored.
`Frame.timestamp` drives the controller only while camera and anchor are tracking;
per-update integration is capped at 250 ms (one second for the slow CI renderer).

The character bench calls `LiveCharacterScene` with the same controller and a
bundled animated Fox. Its events are `placed`, `walk-1`, `walk-2`, `action`,
`complete`; completion requires the action to return to Idle. The CI script checks
all events with replay enabled and saves stage frames. Android compilation,
rendering and clip transitions still require CI/device verification.
