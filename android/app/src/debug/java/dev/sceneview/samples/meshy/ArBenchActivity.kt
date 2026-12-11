package dev.sceneview.samples.meshy

import android.content.Context
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.google.ar.core.Anchor
import com.google.ar.core.Config
import com.google.ar.core.Frame
import com.google.ar.core.HitResult
import com.google.ar.core.Plane
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import dev.sceneview.samples.meshy.ui.LiveCharacterScene
import dev.sceneview.samples.meshy.character.CharacterAssets
import dev.sceneview.samples.meshy.character.GlbGaits
import dev.sceneview.samples.meshy.ui.AR_SHADOW_INTENSITY
import dev.sceneview.samples.meshy.ui.ArFillLight
import dev.sceneview.samples.meshy.ui.FloorContactShadow
import io.github.sceneview.ModelLoadState
import io.github.sceneview.SceneScope
import io.github.sceneview.ar.ARSceneView
import io.github.sceneview.math.Position
import io.github.sceneview.math.Scale
import io.github.sceneview.model.ModelInstance
import io.github.sceneview.model.model
import io.github.sceneview.model.restPoseBoundingBox
import io.github.sceneview.rememberEngine
import io.github.sceneview.rememberModelLoadState
import io.github.sceneview.rememberModelLoader
import java.io.File
import java.io.FileNotFoundException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Debug-only, offline entry point. Never creates a Meshy client or spends credits.
 *
 * When the debug assets contain `bench/room.mp4` (an ARCore session recording, added by CI or
 * copied by hand), the AR session replays it instead of the live camera, so a phone on a stand
 * or an emulator sees a real room with planes to place on.
 */
class ArBenchActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.getBooleanExtra("live_character", false)) enableEdgeToEdge()
        val model = benchModelPath(model = intent.getStringExtra("model"))
        // Optional, to compare shadow strengths on a device: --ef shadow_intensity 0.9
        val shadow = intent.getFloatExtra("shadow_intensity", AR_SHADOW_INTENSITY)
        // Optional: --ez compare true places the recentered copy next to the model, same anchor.
        val compare = intent.getBooleanExtra("compare", false)
        val live = intent.getBooleanExtra("live_character", false)
        // Captures for the guide: --ez capture true hides the system bars, --ez label false the
        // height label, --ef place_y 0.6 aims further back (share of the screen height), and
        // --ef model_scale 7.61 shows the model at another size (the chair keeps scale 1).
        if (intent.getBooleanExtra("capture", false)) hideSystemBarsForCapture()
        val label = intent.getBooleanExtra("label", true)
        val placeY = intent.getFloatExtra("place_y", DEFAULT_PLACE_Y)
        val modelScale = intent.getFloatExtra("model_scale", 1f)
        val placeAfter = intent.getFloatExtra("place_after", 0f)
        // A comparison in one frame: the same model again at its file size, between the scaled
        // model and the chair, so both sizes share one anchor and one camera angle.
        val unscaledCopy = intent.getBooleanExtra("unscaled_copy", false)
        val mainX = intent.getFloatExtra("main_x", -COMPARE_OFFSET_METERS)
        val copyX = intent.getFloatExtra("copy_x", 0.1f)
        val copyZ = intent.getFloatExtra("copy_z", 0f)
        val mainZ = intent.getFloatExtra("main_z", 0f)
        // --ef group_z -1.4 moves the whole comparison away from the camera, so a tall model fits.
        val groupZ = intent.getFloatExtra("group_z", 0f)
        // --ef group_x 0.3 slides the comparison sideways; --ef chair_x 0.8 moves the chair.
        val groupX = intent.getFloatExtra("group_x", 0f)
        val chairX = intent.getFloatExtra("chair_x", COMPARE_OFFSET_METERS)
        // --ef fill_lux 30000: the soft key light the sample adds in AR (0 turns it off).
        val fillLux = intent.getFloatExtra("fill_lux", 30_000f)
        setContent {
            MaterialTheme {
                if (live) LiveBenchScene(character = intent.getStringExtra("character") ?: "bench/astronaut-character.glb",
                    // --ez scripted false: drive the replayed room by hand, e.g. to film a clip.
                    scripted = intent.getBooleanExtra("scripted", true),
                    wallClock = intent.getBooleanExtra("wall_clock", true), onBack = { finish() }) else ArBenchScene(model = model, shadowIntensity = shadow, compare = compare, label = label, placeY = placeY, modelScale = modelScale, placeAfter = placeAfter, unscaledCopy = unscaledCopy, mainX = mainX, copyX = copyX, copyZ = copyZ, mainZ = mainZ, groupZ = groupZ, fillLux = fillLux, groupX = groupX, chairX = chairX)
            }
        }
    }
}

private class BenchState {
    var replay = "pending"
    var session = "starting"
    var planes = 0
    var anchor by mutableStateOf<Anchor?>(null)
    var attached = false
    var size = IntSize.Zero
    var height = 0f
    var placeY = DEFAULT_PLACE_Y
    /** Seconds of camera frames to wait before placing, so a capture can pick its view. */
    var placeAfter = 0f
    private var firstFrameNanos = 0L

    fun update(session: Session, frame: Frame, modelReady: Boolean) {
        val tracking = frame.camera.trackingState == TrackingState.TRACKING
        this.session = if (tracking) "tracking" else "paused"
        planes =
            session.getAllTrackables(Plane::class.java).count { plane ->
                plane.type == Plane.Type.HORIZONTAL_UPWARD_FACING &&
                    plane.trackingState == TrackingState.TRACKING
            }
        if (firstFrameNanos == 0L) firstFrameNanos = frame.timestamp
        val waited = (frame.timestamp - firstFrameNanos) / 1e9f >= placeAfter
        if (tracking && waited && modelReady && anchor == null && size.width > 0 && size.height > 0) {
            placeAhead(frame = frame, state = this)
        }
    }
}

@Composable
private fun ArBenchScene(
    model: String,
    shadowIntensity: Float,
    compare: Boolean,
    label: Boolean,
    placeY: Float,
    placeAfter: Float,
    modelScale: Float,
    unscaledCopy: Boolean = false,
    mainX: Float = -COMPARE_OFFSET_METERS,
    copyX: Float = 0.1f,
    copyZ: Float = 0f,
    mainZ: Float = 0f,
    groupZ: Float = 0f,
    fillLux: Float = 30_000f,
    groupX: Float = 0f,
    chairX: Float = COMPARE_OFFSET_METERS,
) {
    val engine = rememberEngine()
    val loader = rememberModelLoader(engine)
    val loaded = rememberModelLoadState(modelLoader = loader, fileLocation = model)
    val instance = (loaded as? ModelLoadState.Ready)?.instance
    val centered =
        if (compare) {
            val other = rememberModelLoadState(modelLoader = loader, fileLocation = CENTERED_MODEL)
            (other as? ModelLoadState.Ready)?.instance
        } else {
            null
        }
    val copy =
        if (compare && unscaledCopy) {
            val again = rememberModelLoadState(modelLoader = loader, fileLocation = model)
            (again as? ModelLoadState.Ready)?.instance
        } else {
            null
        }
    val modelsReady =
        instance != null && (!compare || centered != null) && (!unscaledCopy || copy != null)
    val state = remember { BenchState().also {
        it.placeY = placeY
        it.placeAfter = placeAfter
    } }
    val context = LocalContext.current
    // null while extracting; then the recording, or no file for the live camera.
    var playback by remember { mutableStateOf<Result<File?>?>(null) }
    LaunchedEffect(Unit) {
        playback = runCatching { extractReplay(context) }
        state.replay = if (playback?.getOrNull() != null) "yes" else "no"
    }
    state.height = (instance?.model?.restPoseBoundingBox?.halfExtent?.get(1)?.times(2) ?: 0f) * modelScale
    LaunchedEffect(state) {
        while (true) {
            val placed = state.attached && state.anchor?.trackingState == TrackingState.TRACKING
            Log.i(
                "MeshyArBench",
                "replay=${state.replay} session=${state.session} planes=${state.planes} " +
                    "placed=${if (placed) "yes" else "no"} height_m=${state.height} model=$model " +
                    "shadow=$shadowIntensity compare=$compare",
            )
            delay(1000)
        }
    }
    val dataset = playback ?: return
    Box(Modifier.fillMaxSize().onSizeChanged { state.size = it }) {
        // ARCore reads the dataset once, before the session starts: key the view on it.
        key(dataset) {
            ARSceneView(
                modifier = Modifier.fillMaxSize(),
                engine = engine,
                modelLoader = loader,
                playbackDataset = dataset.getOrNull(),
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
                    state.update(session = session, frame = frame, modelReady = modelsReady)
                },
            ) {
                ArFillLight(fillLux)
                state.anchor?.let { anchor ->
                    AnchorNode(anchor = anchor) {
                        if (centered == null) {
                            instance?.let { model ->
                                BenchModelNode(model = model, intensity = shadowIntensity, scale = modelScale) {
                                    state.attached = true
                                }
                            }
                        } else {
                            Node(position = Position(x = groupX, z = groupZ)) {
                                // Side by side on one anchor: both must stand on the same floor.
                                Node(position = Position(x = mainX, z = mainZ)) {
                                    instance?.let { model ->
                                        BenchModelNode(model = model, intensity = shadowIntensity, scale = modelScale) {
                                            state.attached = true
                                        }
                                    }
                                }
                                Node(position = Position(x = chairX)) {
                                    BenchModelNode(model = centered, intensity = shadowIntensity) {}
                                }
                                copy?.let { small ->
                                    Node(position = Position(x = copyX, z = copyZ)) {
                                        BenchModelNode(model = small, intensity = shadowIntensity) {}
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (label && state.height > 0f) {
            // The measured bounds, on screen, so a capture shows the scale the bench placed.
            Surface(
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 48.dp),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
            ) {
                Text(
                    text = String.format(Locale.US, "Bench model height: %.2f m", state.height),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/**
 * Copies the bundled recording out of the APK: ARCore replays from a file path. On API 30
 * emulators `adb push` cannot write to the app's external files, so the APK carries it.
 */
private suspend fun extractReplay(context: Context): File? = withContext(Dispatchers.IO) {
    val target = File(context.getExternalFilesDir("bench"), "room.mp4")
    try {
        context.assets.open("bench/room.mp4").use { input ->
            if (!target.exists()) target.outputStream().use { input.copyTo(it) }
        }
        target
    } catch (missing: FileNotFoundException) {
        null
    }
}

private fun placeAhead(frame: Frame, state: BenchState) {
    // The recording opens on a bed with the floor in the lower part of the frame: aim there, so
    // the model lands on open floor in front of the camera instead of behind the bed.
    val x = state.size.width / 2f
    val hit =
        floorHit(frame = frame, x = x, y = state.size.height * state.placeY)
            ?: floorHit(frame = frame, x = x, y = state.size.height * 0.6f)
            ?: return
    // A transient tracking change must allow another frame to try again.
    runCatching { hit.createAnchor() }.onSuccess { state.anchor = it }
}

private fun floorHit(frame: Frame, x: Float, y: Float): HitResult? =
    frame.hitTest(x, y).firstOrNull { result ->
        val plane = result.trackable as? Plane
        plane?.type == Plane.Type.HORIZONTAL_UPWARD_FACING &&
            plane.trackingState == TrackingState.TRACKING &&
            plane.isPoseInPolygon(result.hitPose)
    }

/** Where the bench aims on the screen, as a share of its height: open floor in the recording. */
private const val DEFAULT_PLACE_Y = 0.72f

/** Half the distance between the two models in compare mode, in meters. */
private const val COMPARE_OFFSET_METERS = 0.45f

private const val CENTERED_MODEL = "bench/model-centered.glb"

/** The model with its floor shadow, origin moved to the bottom center of its bounds. */
@Composable
private fun SceneScope.BenchModelNode(
    model: ModelInstance,
    intensity: Float,
    scale: Float = 1f,
    onAttached: () -> Unit,
) {
    FloorContactShadow(model = model, scale = scale, intensity = intensity)
    // Scale 1 keeps the GLB's meters; the origin goes to the model's base.
    ModelNode(
        modelInstance = model,
        centerOrigin = Position(x = 0f, y = -1f, z = 0f),
        scale = Scale(scale),
        apply = { onAttached() },
    )
}

/** Uses the production controller/renderer, the same room and a licensed local animated GLB. */
@Composable
private fun LiveBenchScene(character: String, scripted: Boolean, wallClock: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    var prepared by remember { mutableStateOf<Result<Pair<CharacterAssets, File?>>?>(null) }
    LaunchedEffect(Unit) {
        prepared = runCatching {
            withContext(Dispatchers.IO) {
                val source = File(context.cacheDir, "bench-character.glb")
                require(character.startsWith("bench/") && character.endsWith(".glb") && ".." !in character)
                context.assets.open(character).use { input -> source.outputStream().use { input.copyTo(it) } }
                fun prepare(name: String) = GlbGaits.prepare(source, File(context.cacheDir, "bench-$name.glb"))
                val idle = prepare("idle")
                // Every clip that is not locomotion becomes an action button, wave first for the script.
                val actions = idle.clips.map { it.name }.filter { it !in setOf("Idle", "Survey", "Walking", "Running") }
                    .sortedBy { if (it == "Big_Wave_Hello") 0 else 1 }
                CharacterAssets("offline", idle, prepare("walk"), prepare("run"), actions) to extractReplay(context)
            }
        }
        prepared?.exceptionOrNull()?.let { Log.e("MeshyLiveBench", "preparation failed", it) }
    }
    val pair = prepared?.getOrNull()
    if (pair != null) LiveCharacterScene(assets = pair.first, playback = pair.second, scripted = scripted, wallClock = wallClock,
        onBack = onBack,
        onBenchEvent = { event -> Log.i("MeshyLiveBench", "event=$event replay=${pair.second != null}") })
}
