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
`bench/model.glb` directly. Source:
`android/app/src/debug/java/dev/sceneview/samples/meshy/ArBenchActivity.kt`.
The interactive scene, tap hit test and overlay are separate functions in
`android/app/src/main/java/dev/sceneview/samples/meshy/ui/ArPlacementScreen.kt`.
Neither screen scales the mesh to a unit cube; only the 3D preview fits its camera.
