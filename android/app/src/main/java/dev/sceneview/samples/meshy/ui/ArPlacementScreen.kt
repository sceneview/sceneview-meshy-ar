package dev.sceneview.samples.meshy.ui

import android.view.MotionEvent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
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
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt

private class PlacementState {
    var frame: Frame? = null
    var anchor by mutableStateOf<Anchor?>(null)
    var anchorNode: AnchorNode? = null
    var modelNode: ModelNode? = null
    /** Carries the user's scale, so the model's feet stay on the anchor at any size. */
    var scaleNode: io.github.sceneview.node.Node? = null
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
        scaleNode = null
        frame = null
        tracking = false
        scale = 1f
        yaw = 0f
    }

    fun applyScale(value: Float) {
        scaleNode?.scale = Scale(value)
        scale = value
    }
}

/**
 * Full-screen camera with a smoked-glass HUD: Back and the current hint on top, the size and two
 * size shortcuts in a one-line dock at the bottom. Only the HUD keeps clear of the system bars.
 *
 * @param playback an ARCore recording to replay instead of the live camera (debug captures only).
 * @param fillLightLux the soft key light added to ARCore's estimate (see [ArFillLight]).
 */
@Composable
fun ArPlacementScreen(
    file: File,
    onBack: () -> Unit,
    playback: File? = null,
    fillLightLux: Float = 30_000f,
) {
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
                fillLightLux = fillLightLux,
            )
        }
        val hud = Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
        Row(
            hud.align(Alignment.TopCenter).fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CharacterRoundButton("Back", onBack) { HudIcon(HudSymbol.Back) }
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                StudioPill(hint(loaded = loaded, state = state))
            }
        }
        // Leave SceneView's permission and availability recovery cards unobstructed.
        if (!state.blocked && !state.cameraDenied && height != null) {
            SizeDock(height = height, state = state, modifier = hud.align(Alignment.BottomCenter).padding(16.dp))
        }
    }
}

private fun hint(loaded: ModelLoadState, state: PlacementState): String =
    state.error
        ?: when (loaded) {
            is ModelLoadState.Failed -> "Could not display this GLB: ${loaded.error.message}"
            is ModelLoadState.Loading -> "Loading model…"
            is ModelLoadState.Ready ->
                when {
                    !state.tracking -> "Move slowly to find the floor"
                    state.anchor == null -> "Scan the floor · tap to place"
                    else -> "Drag to move · pinch to scale"
                }
        }

/**
 * One line: the size on screen, then two shortcuts. "25 cm" shows the fix for Meshy's size
 * estimate in one tap (the model shrinks in 260 ms); "100%" puts back the file's size.
 */
@Composable
private fun SizeDock(height: Float, state: PlacementState, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    val animation = remember { Animatable(1f) }
    fun scaleTo(target: Float) {
        scope.launch {
            animation.snapTo(state.scale)
            animation.animateTo(target, tween(260)) { state.applyScale(value) }
        }
    }
    val placed = state.anchor != null
    val size =
        if (abs(state.scale - 1f) < .005f) String.format(Locale.US, "Est. %.2f m · 100%%", height)
        else String.format(Locale.US, "%.2f m · %d%%", height * state.scale, (state.scale * 100).roundToInt())
    Row(
        modifier.fillMaxWidth().glass(.78f, RoundedCornerShape(24.dp)).heightIn(min = 56.dp)
            .padding(start = 18.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            size,
            color = StudioText,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        val small = TARGET_HEIGHT_METERS / height
        DockChip("25 cm", selected = abs(state.scale - small) < .005f, enabled = placed) { scaleTo(small) }
        DockChip("100%", selected = false, enabled = placed && abs(state.scale - 1f) >= .005f) { scaleTo(1f) }
    }
}

@Composable
private fun DockChip(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.clip(CircleShape)
            .background(if (selected) StudioAccent else StudioSurface)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 40.dp)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = StudioText.copy(alpha = if (enabled || selected) 1f else .45f),
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            style = TextStyle(fontFeatureSettings = "tnum"),
        )
    }
}

/** The size the guide's astronaut is meant to have: a 25 cm desk figure. */
private const val TARGET_HEIGHT_METERS = .25f

@Composable
private fun PlacementScene(
    engine: Engine,
    loader: ModelLoader,
    instance: ModelInstance?,
    state: PlacementState,
    playback: File?,
    fillLightLux: Float,
) {
    ARSceneView(
        modifier = Modifier.fillMaxSize(),
        engine = engine,
        modelLoader = loader,
        playbackDataset = playback,
        planeFindingMode = Config.PlaneFindingMode.HORIZONTAL,
        // The plane dots guide the first tap, then leave: the floor and the contact shadow are
        // enough, and a dotted carpet under the boots reads as a debug view.
        planeRenderer = state.anchor == null,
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
            state.scaleNode?.let { node -> state.scale = node.scale.x }
            state.modelNode?.let { node -> state.yaw = yawDegrees(node.quaternion) }
        },
        onGestureListener =
            rememberOnGestureListener(
                onSingleTapConfirmed = { event, _ ->
                    if (instance != null && state.tracking) placeAtTap(event = event, state = state)
                }
            ),
    ) {
        ArFillLight(fillLightLux)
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
                    // centerOrigin is a translation worked out once, for the scale at that time:
                    // scaling the model itself would lift its feet off the anchor. The pinch
                    // (and the 25 cm shortcut) scale this parent instead, around the anchor.
                    Node(
                        isEditable = true,
                        apply = {
                            state.scaleNode = this
                            isPositionEditable = false
                            isRotationEditable = false
                            isScaleEditable = true
                        },
                    ) {
                        ModelNode(
                            modelInstance = model,
                            // Handle the documented recentering (Meshy Retexture docs) by
                            // moving the bottom-center origin to the anchor without resizing.
                            centerOrigin = Position(x = 0f, y = -1f, z = 0f),
                            isEditable = true,
                            apply = {
                                state.modelNode = this
                                // Drag reaches the anchor, which re-anchors on a detected
                                // surface; a pinch bubbles up to the scale node.
                                isPositionEditable = false
                                isRotationEditable = true
                                isScaleEditable = false
                            },
                        )
                    }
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
