package dev.sceneview.samples.meshy.ui

import android.view.MotionEvent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.google.android.filament.Engine
import com.google.ar.core.Anchor
import com.google.ar.core.Config
import com.google.ar.core.Frame
import com.google.ar.core.Plane
import com.google.ar.core.TrackingState
import dev.romainguy.kotlin.math.Quaternion
import io.github.sceneview.ModelLoadState
import io.github.sceneview.ar.ARSceneView
import io.github.sceneview.ar.node.AnchorNode
import io.github.sceneview.loaders.ModelLoader
import io.github.sceneview.math.Position
import io.github.sceneview.math.Scale
import io.github.sceneview.model.ModelInstance
import io.github.sceneview.model.model
import io.github.sceneview.model.restPoseBoundingBox
import io.github.sceneview.node.ModelNode
import io.github.sceneview.rememberEngine
import io.github.sceneview.rememberModelLoadState
import io.github.sceneview.rememberModelLoader
import io.github.sceneview.rememberOnGestureListener
import java.io.File
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.roundToInt

private class PlacementState {
    var frame: Frame? = null
    var anchor by mutableStateOf<Anchor?>(null)
    var anchorNode: AnchorNode? = null
    var modelNode: ModelNode? = null
    var scale by mutableFloatStateOf(1f)
    var yaw by mutableFloatStateOf(0f)
    var tracking by mutableStateOf(false)
    var blocked by mutableStateOf(false)
    var cameraDenied by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)

    fun resetSession() {
        anchor = null
        anchorNode = null
        modelNode = null
        frame = null
        tracking = false
        scale = 1f
        yaw = 0f
    }

    fun resetScale() {
        modelNode?.scale = Scale(1f)
        scale = 1f
    }
}

@Composable
/**
 * @param playback an ARCore recording to replay instead of the live camera (debug captures only).
 */
fun ArPlacementScreen(file: File, onBack: () -> Unit, playback: File? = null) {
    val engine = rememberEngine()
    val loader = rememberModelLoader(engine)
    val loaded =
        rememberModelLoadState(modelLoader = loader, fileLocation = file.toURI().toString())
    val instance = (loaded as? ModelLoadState.Ready)?.instance
    val height = instance?.model?.restPoseBoundingBox?.halfExtent?.get(1)?.times(2)
    val state = remember(file) { PlacementState() }
    Box(Modifier.fillMaxSize()) {
        // ARCore reads the dataset once, before the session starts: key the view on it.
        key(playback) {
            PlacementScene(
                engine = engine,
                loader = loader,
                instance = instance,
                state = state,
                playback = playback,
            )
        }
        // A tonal pill keeps Back readable over any camera frame, light or dark.
        FilledTonalButton(onClick = onBack, modifier = Modifier.align(Alignment.TopStart).padding(12.dp)) {
            Text("Back")
        }
        // Leave SceneView's permission and availability recovery cards unobstructed.
        if (!state.blocked && !state.cameraDenied) {
            Surface(
                modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp),
                shape = MaterialTheme.shapes.medium,
            ) {
                PlacementOverlay(loaded = loaded, height = height, state = state)
            }
        }
    }
}

@Composable
private fun PlacementScene(
    engine: Engine,
    loader: ModelLoader,
    instance: ModelInstance?,
    state: PlacementState,
    playback: File?,
) {
    ARSceneView(
        modifier = Modifier.fillMaxSize(),
        engine = engine,
        modelLoader = loader,
        playbackDataset = playback,
        planeFindingMode = Config.PlaneFindingMode.HORIZONTAL,
        planeRenderer = true,
        onARCoreAvailability = { state.blocked = it != null },
        onCameraPermissionStateChanged = { state.cameraDenied = it != null },
        onSessionCreated = { state.resetSession() },
        onSessionPaused = {
            state.frame = null
            state.tracking = false
        },
        onSessionUpdated = { _, frame ->
            state.frame = frame
            state.tracking = frame.camera.trackingState == TrackingState.TRACKING
            state.modelNode?.let { node ->
                state.scale = node.scale.x
                state.yaw = yawDegrees(node.quaternion)
            }
        },
        onGestureListener =
            rememberOnGestureListener(
                onSingleTapConfirmed = { event, _ ->
                    if (instance != null && state.tracking) placeAtTap(event = event, state = state)
                }
            ),
    ) {
        state.anchor?.let { anchor ->
            AnchorNode(
                anchor = anchor,
                apply = {
                    state.anchorNode = this
                    isEditable = true
                    isPositionEditable = true
                    isRotationEditable = false
                    isScaleEditable = false
                },
            ) {
                instance?.let { model ->
                    FloorContactShadow(
                        model = model,
                        scale = state.scale,
                        yawDegrees = state.yaw,
                        intensity = AR_SHADOW_INTENSITY,
                    )
                    ModelNode(
                        modelInstance = model,
                        // Handle the documented recentering (Meshy Retexture docs) by
                        // moving the bottom-center origin to the anchor without resizing.
                        centerOrigin = Position(x = 0f, y = -1f, z = 0f),
                        isEditable = true,
                        apply = {
                            state.modelNode = this
                            // Drag reaches the anchor, which re-anchors on a detected surface.
                            isPositionEditable = false
                            isRotationEditable = true
                            isScaleEditable = true
                        },
                    )
                }
            }
        }
    }
}

/**
 * The model's turn around the vertical axis, in degrees. Read from the quaternion: Euler angles
 * flip their X and Z to 180 past a quarter turn, which would mirror the shadow.
 */
private fun yawDegrees(q: Quaternion): Float =
    Math.toDegrees(
        atan2(2.0 * (q.w * q.y + q.x * q.z), 1.0 - 2.0 * (q.x * q.x + q.y * q.y))
    ).toFloat()

private fun placeAtTap(event: MotionEvent, state: PlacementState) {
    val hit =
        state.frame?.hitTest(event)?.firstOrNull { result ->
            val plane = result.trackable as? Plane
            plane?.type == Plane.Type.HORIZONTAL_UPWARD_FACING &&
                plane.trackingState == TrackingState.TRACKING &&
                plane.isPoseInPolygon(result.hitPose)
        } ?: return
    runCatching { hit.createAnchor() }
        .onSuccess { next ->
            val placed = state.anchorNode
            if (placed == null) state.anchor = next else placed.anchor = next
            state.error = null
        }
        .onFailure { state.error = "Could not anchor here. Scan the surface and try again." }
}

@Composable
private fun PlacementOverlay(loaded: ModelLoadState, height: Float?, state: PlacementState) {
    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (loaded) {
            is ModelLoadState.Failed -> Text("Could not display this GLB: ${loaded.error.message}")
            is ModelLoadState.Loading -> Text("Loading model…")
            is ModelLoadState.Ready -> {
                Text(
                    when {
                        !state.tracking -> "Move slowly to find a surface and restore tracking."
                        state.anchor == null -> "Scan a horizontal surface, then tap to place."
                        else ->
                            "Drag to move · twist to rotate · pinch to scale. Tap to move again."
                    }
                )
                height?.let {
                    Text(
                        String.format(
                            Locale.US,
                            "Estimated height: %.2f m · Scale: %d%%",
                            it * state.scale,
                            (state.scale * 100).roundToInt(),
                        )
                    )
                }
                if (state.anchor != null) {
                    TextButton(onClick = state::resetScale) { Text("Reset scale") }
                }
            }
        }
        state.error?.let { Text(text = it, color = MaterialTheme.colorScheme.error) }
    }
}
