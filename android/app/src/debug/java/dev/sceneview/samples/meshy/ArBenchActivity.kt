package dev.sceneview.samples.meshy

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import com.google.ar.core.Anchor
import com.google.ar.core.Config
import com.google.ar.core.Frame
import com.google.ar.core.Plane
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import io.github.sceneview.ModelLoadState
import io.github.sceneview.ar.ARSceneView
import io.github.sceneview.model.model
import io.github.sceneview.model.restPoseBoundingBox
import io.github.sceneview.rememberEngine
import io.github.sceneview.rememberModelLoadState
import io.github.sceneview.rememberModelLoader
import kotlinx.coroutines.delay

/** Debug-only, offline entry point. Never creates a Meshy client or spends credits. */
class ArBenchActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { ArBenchScene() } }
    }
}

private class BenchState {
    var session = "starting"
    var planes = 0
    var anchor by mutableStateOf<Anchor?>(null)
    var attached = false
    var size = IntSize.Zero
    var height = 0f

    fun update(session: Session, frame: Frame, modelReady: Boolean) {
        val tracking = frame.camera.trackingState == TrackingState.TRACKING
        this.session = if (tracking) "tracking" else "paused"
        planes =
            session.getAllTrackables(Plane::class.java).count { plane ->
                plane.type == Plane.Type.HORIZONTAL_UPWARD_FACING &&
                    plane.trackingState == TrackingState.TRACKING
            }
        if (tracking && modelReady && anchor == null && size.width > 0 && size.height > 0) {
            placeAtCenter(frame = frame, state = this)
        }
    }
}

@Composable
private fun ArBenchScene() {
    val engine = rememberEngine()
    val loader = rememberModelLoader(engine)
    val loaded = rememberModelLoadState(modelLoader = loader, fileLocation = "bench/model.glb")
    val instance = (loaded as? ModelLoadState.Ready)?.instance
    val state = remember { BenchState() }
    state.height = instance?.model?.restPoseBoundingBox?.halfExtent?.get(1)?.times(2) ?: 0f
    LaunchedEffect(state) {
        while (true) {
            val placed = state.attached && state.anchor?.trackingState == TrackingState.TRACKING
            Log.i(
                "MeshyArBench",
                "session=${state.session} planes=${state.planes} " +
                    "placed=${if (placed) "yes" else "no"} height_m=${state.height}",
            )
            delay(1000)
        }
    }
    Box(Modifier.fillMaxSize().onSizeChanged { state.size = it }) {
        ARSceneView(
            modifier = Modifier.fillMaxSize(),
            engine = engine,
            modelLoader = loader,
            planeFindingMode = Config.PlaneFindingMode.HORIZONTAL,
            planeRenderer = false,
            onSessionCreated = {
                state.session = "created"
                state.anchor = null
                state.attached = false
            },
            onSessionPaused = { state.session = "paused" },
            onSessionFailed = { state.session = "failed" },
            onSessionUpdated = { session, frame ->
                state.update(session = session, frame = frame, modelReady = instance != null)
            },
        ) {
            state.anchor?.let { anchor ->
                AnchorNode(anchor = anchor) {
                    instance?.let { model ->
                        // Preserve the GLB's dimensions: scale 1, no fit-to-unit conversion.
                        ModelNode(modelInstance = model, apply = { state.attached = true })
                    }
                }
            }
        }
    }
}

private fun placeAtCenter(frame: Frame, state: BenchState) {
    val hit =
        frame.hitTest(state.size.width / 2f, state.size.height / 2f).firstOrNull { result ->
            val plane = result.trackable as? Plane
            plane?.type == Plane.Type.HORIZONTAL_UPWARD_FACING &&
                plane.trackingState == TrackingState.TRACKING &&
                plane.isPoseInPolygon(result.hitPose)
        } ?: return
    // A transient tracking change must allow another frame to try again.
    runCatching { hit.createAnchor() }.onSuccess { state.anchor = it }
}
