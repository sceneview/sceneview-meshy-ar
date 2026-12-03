package dev.sceneview.samples.meshy.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.google.ar.core.Anchor
import com.google.ar.core.Config
import com.google.ar.core.Frame
import com.google.ar.core.Plane
import com.google.ar.core.TrackingState
import io.github.sceneview.ModelLoadState
import io.github.sceneview.ar.ARSceneView
import io.github.sceneview.ar.node.AnchorNode
import io.github.sceneview.math.Scale
import io.github.sceneview.model.model
import io.github.sceneview.model.restPoseBoundingBox
import io.github.sceneview.node.ModelNode
import io.github.sceneview.rememberEngine
import io.github.sceneview.rememberModelLoader
import io.github.sceneview.rememberModelLoadState
import io.github.sceneview.rememberOnGestureListener
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun ArPlacementScreen(file: File, onBack: () -> Unit) {
    val engine = rememberEngine()
    val loader = rememberModelLoader(engine)
    val loaded = rememberModelLoadState(loader, file.toURI().toString())
    val instance = (loaded as? ModelLoadState.Ready)?.instance
    val height = instance?.model?.restPoseBoundingBox?.halfExtent?.get(1)?.times(2)
    var frame by remember { mutableStateOf<Frame?>(null) }
    var anchor by remember { mutableStateOf<Anchor?>(null) }
    var anchorNode by remember { mutableStateOf<AnchorNode?>(null) }
    var modelNode by remember { mutableStateOf<ModelNode?>(null) }
    var scale by remember { mutableFloatStateOf(1f) }
    var tracking by remember { mutableStateOf(false) }
    var blocked by remember { mutableStateOf(false) }
    var cameraDenied by remember { mutableStateOf(false) }
    var placementError by remember { mutableStateOf<String?>(null) }
    Box(Modifier.fillMaxSize()) {
        ARSceneView(
            modifier = Modifier.fillMaxSize(), engine = engine, modelLoader = loader,
            planeFindingMode = Config.PlaneFindingMode.HORIZONTAL,
            planeRenderer = true,
            // Defaults request camera permission/install ARCore and show actionable recovery cards.
            onARCoreAvailability = { blocked = it != null },
            onCameraPermissionStateChanged = { cameraDenied = it != null },
            onSessionCreated = { anchor = null; anchorNode = null; modelNode = null; frame = null },
            onSessionPaused = { frame = null; tracking = false },
            onSessionUpdated = { _, updated ->
                frame = updated
                tracking = updated.camera.trackingState == TrackingState.TRACKING
                modelNode?.let { scale = it.scale.x }
            },
            onGestureListener = rememberOnGestureListener(onSingleTapConfirmed = { event, _ ->
                if (instance != null && tracking) {
                    val hit = frame?.hitTest(event)?.firstOrNull { result ->
                        val plane = result.trackable as? Plane
                        plane?.type == Plane.Type.HORIZONTAL_UPWARD_FACING &&
                            plane.trackingState == TrackingState.TRACKING && plane.isPoseInPolygon(result.hitPose)
                    }
                    if (hit != null) {
                        runCatching { hit.createAnchor() }.onSuccess { next ->
                            val placed = anchorNode
                            if (placed == null) anchor = next else placed.anchor = next
                            placementError = null
                        }.onFailure { placementError = "Could not anchor here. Scan the surface and try again." }
                    }
                }
            }),
        ) {
            anchor?.let { placed ->
                AnchorNode(anchor = placed, apply = {
                    anchorNode = this
                    isEditable = true
                    isPositionEditable = true
                    isRotationEditable = false
                    isScaleEditable = false
                }) {
                    instance?.let {
                        ModelNode(modelInstance = it, isEditable = true, apply = {
                            modelNode = this
                            // Drag bubbles to AnchorNode so it hit-tests surfaces and re-anchors.
                            isPositionEditable = false
                            isRotationEditable = true
                            isScaleEditable = true
                        })
                    }
                }
            }
        }
        TextButton(onClick = onBack, modifier = Modifier.align(Alignment.TopStart).padding(12.dp)) { Text("Back") }
        // Keep host chrome clear of SceneView's permission/availability recovery cards.
        if (!blocked && !cameraDenied) {
            Surface(Modifier.align(Alignment.BottomCenter).padding(16.dp), shape = MaterialTheme.shapes.medium) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when (loaded) {
                        is ModelLoadState.Failed -> Text("Could not display this GLB: ${loaded.error.message}")
                        is ModelLoadState.Loading -> Text("Loading model…")
                        is ModelLoadState.Ready -> {
                            Text(when {
                                !tracking -> "Move slowly to find a surface and restore tracking."
                                anchor == null -> "Scan a horizontal surface, then tap to place."
                                else -> "Drag to move · twist to rotate · pinch to scale. Tap a surface to move again."
                            })
                            height?.let { Text(String.format(Locale.US, "Estimated height: %.2f m · Scale: %d%%", it * scale, (scale * 100).roundToInt())) }
                            if (anchor != null) TextButton(onClick = { modelNode?.scale = Scale(1f); scale = 1f }) { Text("Reset scale") }
                        }
                    }
                    placementError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
}
