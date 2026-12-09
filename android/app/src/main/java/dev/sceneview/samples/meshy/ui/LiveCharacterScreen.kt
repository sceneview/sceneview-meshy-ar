package dev.sceneview.samples.meshy.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.onSizeChanged
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.ar.core.*
import dev.sceneview.samples.meshy.character.*
import io.github.sceneview.ModelLoadState
import io.github.sceneview.ar.ARSceneView
import io.github.sceneview.math.Position
import io.github.sceneview.math.Rotation
import io.github.sceneview.node.ModelNode
import io.github.sceneview.node.Node
import io.github.sceneview.rememberEngine
import io.github.sceneview.rememberModelLoadState
import io.github.sceneview.rememberModelLoader
import io.github.sceneview.rememberOnGestureListener
import java.io.File

@Composable
fun LiveCharacterScreen(viewModel: CharacterViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var prompt by rememberSaveable { mutableStateOf("") }
    Box(Modifier.fillMaxSize()) {
        state.assets?.let { assets -> LiveCharacterScene(assets = assets, generated = state.motion,
            controls = { play ->
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        assets.actions.forEach { name ->
                            OutlinedButton(onClick = { play(name) }) { Text(name.replace('_', ' ')) }
                        }
                    }
                    OutlinedTextField(value = prompt, onValueChange = { prompt = it.take(400) },
                        label = { Text("Make it…") }, enabled = !state.busy,
                        modifier = Modifier.fillMaxWidth(), singleLine = true)
                    Button(onClick = { viewModel.makeIt(prompt) }, enabled = !state.busy && prompt.isNotBlank()) {
                        Text("Create motion · 6 credits")
                    }
                    state.message?.let { Text(it) }
                    if (state.canResume) TextButton(onClick = viewModel::retry) { Text("Resume task") }
                }
            }) }
        if (state.assets == null) {
            Column(Modifier.align(Alignment.Center).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(state.message ?: "Preparing character…")
                if (state.canResume) Button(onClick = viewModel::retry) { Text("Resume task") }
                else if (!state.busy) {
                    Text("Starting again creates new paid tasks, even if an earlier response was lost.")
                    OutlinedButton(onClick = viewModel::startAgain) { Text("Start again · up to 17 credits") }
                }
            }
        }
        TextButton(onClick = onBack, modifier = Modifier.align(Alignment.TopStart).padding(12.dp)) { Text("Back") }
    }
}

/** The bench uses exactly this renderer and movement controller. Every clip is preloaded;
 * switching GLBs changes visibility, never the anchor, scale or character transform.
 */
@Composable
fun LiveCharacterScene(
    assets: CharacterAssets,
    generated: GlbGaits.Prepared? = null,
    playback: File? = null,
    scripted: Boolean = false,
    onBenchEvent: (String) -> Unit = {},
    controls: @Composable ((String) -> Unit) -> Unit = {},
) {
    val engine = rememberEngine()
    val loader = rememberModelLoader(engine)
    val idle = rememberModelLoadState(loader, assets.idle.file.toURI().toString())
    val walk = rememberModelLoadState(loader, assets.walk.file.toURI().toString())
    val run = rememberModelLoadState(loader, assets.run.file.toURI().toString())
    // Do not load one file into several ModelNodes: each must own a distinct instance.
    val motion = generated?.let { rememberModelLoadState(loader, it.file.toURI().toString()) }
    val states = listOfNotNull(idle, walk, run, motion)
    val ready = states.all { it is ModelLoadState.Ready }
    val walking = assets.walkingClip
    val running = assets.runningClip
    val state = remember(assets) { LiveSceneState(CharacterMotion(requireNotNull(walking.gait), requireNotNull(running.gait))) }
    val models = listOfNotNull(
        (idle as? ModelLoadState.Ready)?.instance?.let { "idle" to it },
        (walk as? ModelLoadState.Ready)?.instance?.let { "walk" to it },
        (run as? ModelLoadState.Ready)?.instance?.let { "run" to it },
        (motion as? ModelLoadState.Ready)?.instance?.let { "motion" to it },
    ).toMap()
    fun play(name: String) {
        val clip = assets.idle.clips.firstOrNull { it.name == name } ?: return
        state.motion.playAction(name, clip.seconds)
    }
    LaunchedEffect(generated?.file, motion) {
        if (motion is ModelLoadState.Ready && generated != null) {
            state.generatedAction = generated.clips.first().name
            state.motion.playAction(state.generatedAction!!, generated.clips.first().seconds)
        }
    }
    DisposableEffect(state) { onDispose { state.players.clear(); state.root = null } }
    Box(Modifier.fillMaxSize()) {
        ARSceneView(
            modifier = Modifier.fillMaxSize(), engine = engine, modelLoader = loader,
            playbackDataset = playback, planeFindingMode = Config.PlaneFindingMode.HORIZONTAL,
            planeRenderer = false,
            onARCoreAvailability = { state.blocked = it != null },
            onCameraPermissionStateChanged = { state.denied = it != null },
            onSessionCreated = {
                state.anchor = null; state.root = null; state.players.clear()
                state.motion.reset(); state.previousTime = 0L; state.scriptStep = 0
                state.firstWalkCaptured = false; state.secondWalkCaptured = false
                state.actionCaptured = false; state.actionSeconds = 0f
            },
            onSessionPaused = { state.previousTime = 0L; state.tracking = false; state.freeze() },
            onSessionUpdated = { _, frame ->
                state.frame = frame
                state.tracking = frame.camera.trackingState == TrackingState.TRACKING
                if (scripted && ready && state.tracking && state.anchor == null) {
                    // The recorded room's floor is in the lower part of the view.
                    // Screen hit coordinates come from the measured Compose view, below.
                    if (state.width > 0) frame.hitTest(state.width * .5f, state.height * .72f)
                        .firstOrNull(::isFloorHit)?.let { hit ->
                            runCatching { hit.createAnchor() }.onSuccess { state.anchor = it }
                        }
                }
                val tracking = state.tracking && state.anchor?.trackingState == TrackingState.TRACKING
                val now = frame.timestamp
                val dt = if (state.previousTime == 0L || !tracking) 0f else
                    ((now - state.previousTime) / 1_000_000_000f).coerceIn(0f, if (scripted) 1f else .25f)
                state.previousTime = if (tracking) now else 0L
                if (tracking && ready && state.players.size == models.size &&
                    state.players.values.none { it.node.isModelDestroyed }) {
                    if (scripted) state.script(assets, onBenchEvent)
                    val newAction = state.lastActionSequence != state.motion.actionSequence
                    state.lastActionSequence = state.motion.actionSequence
                    val tickSeconds = if (newAction && state.motion.phase == CharacterPhase.Action) 0f else dt
                    state.motion.tick(tickSeconds)
                    if (scripted) state.captureMilestones(tickSeconds, onBenchEvent)
                    state.root?.position = Position(state.motion.position.x, 0f, state.motion.position.z)
                    state.root?.rotation = Rotation(y = state.motion.headingDegrees)
                    val phase = state.motion.phase
                    val slot = when (phase) {
                        CharacterPhase.Walking -> "walk"
                        CharacterPhase.Running -> "run"
                        CharacterPhase.Action -> if (state.motion.action == state.generatedAction) "motion" else "idle"
                        else -> "idle"
                    }
                    val clip = when (phase) {
                        CharacterPhase.Walking -> walking.name
                        CharacterPhase.Running -> running.name
                        CharacterPhase.Action -> state.motion.action!!
                        else -> assets.idle.clips.first { it.name == "Idle" || it.name == "Survey" }.name
                    }
                    state.players.forEach { (key, player) ->
                        player.node.isVisible = key == slot
                        if (key == slot) player.update(clip, phase != CharacterPhase.Action, dt,
                            state.motion.playbackRate, phase, state.motion.actionSequence)
                        else player.pause()
                    }
                    if (scripted && state.scriptStep == 3 && state.motion.phase == CharacterPhase.Idle) {
                        state.scriptStep = 4; onBenchEvent("complete")
                    }
                } else state.freeze()
            },
            onGestureListener = rememberOnGestureListener(onSingleTapConfirmed = { event, _ ->
                if (ready && state.tracking) state.frame?.hitTest(event)?.firstOrNull(::isFloorHit)?.let { hit ->
                    val anchor = state.anchor
                    if (anchor == null) runCatching { hit.createAnchor() }.onSuccess { state.anchor = it }
                    else if (anchor.trackingState == TrackingState.TRACKING) {
                        val local = anchor.pose.inverse().compose(hit.hitPose)
                        // Ignore shelves/tabletops and floor-height changes; stay on the placed floor.
                        if (kotlin.math.abs(local.ty()) < 0.12f) state.motion.moveTo(FloorPoint(local.tx(), local.tz()))
                    }
                }
            }),
        ) {
            state.anchor?.let { anchor -> AnchorNode(anchor = anchor) {
                Node(apply = { state.root = this }) {
                    models["idle"]?.let { FloorContactShadow(it, intensity = AR_SHADOW_INTENSITY, footprintScale = .45f) }
                    models.forEach { (slot, instance) -> key(instance) {
                        DisposableEffect(instance) {
                            onDispose {
                                if (state.players[slot]?.node?.modelInstance === instance) state.players.remove(slot)
                            }
                        }
                        ModelNode(modelInstance = instance, autoAnimate = false,
                            centerOrigin = Position(0f, -1f, 0f), isVisible = false,
                            apply = { state.players[slot] = ClipPlayer(this) })
                    } }
                }
            } }
        }
        // Size must be in view pixels for ARCore's screen hit test.
        Box(Modifier.fillMaxSize().onSizeChanged { state.width = it.width; state.height = it.height })
        if (!state.blocked && !state.denied) Surface(Modifier.align(Alignment.BottomCenter).imePadding().padding(16.dp),
            shape = MaterialTheme.shapes.medium) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(when {
                    states.any { it is ModelLoadState.Failed } -> "Could not load a character clip. Go back and resume the task."
                    !ready -> "Loading character clips…"
                    !state.tracking -> "Move slowly to scan the floor and restore tracking."
                    state.anchor == null -> "Tap the floor to place your character at real size."
                    else -> "Tap the floor to walk · farther than 2.5 m to run"
                })
                if (state.anchor != null) controls(::play)
            }
        }
    }
}

private class LiveSceneState(val motion: CharacterMotion) {
    var anchor by mutableStateOf<Anchor?>(null)
    var tracking by mutableStateOf(false)
    var blocked by mutableStateOf(false)
    var denied by mutableStateOf(false)
    var frame: Frame? = null
    var root: Node? = null
    val players = mutableMapOf<String, ClipPlayer>()
    var previousTime = 0L
    var generatedAction: String? = null
    var lastActionSequence = 0
    var scriptStep = 0
    var firstWalkCaptured = false
    var secondWalkCaptured = false
    var actionCaptured = false
    var actionSeconds = 0f
    var width = 0
    var height = 0
    fun freeze() = players.values.forEach { it.pause() }
    fun captureMilestones(seconds: Float, event: (String) -> Unit) {
        if (scriptStep == 1 && !firstWalkCaptured && motion.position.distance(FloorPoint(0f, 0f)) > .18f) {
            firstWalkCaptured = true; event("walk-1")
        }
        if (scriptStep == 2 && !secondWalkCaptured && motion.position.distance(FloorPoint(.55f, 0f)) > .18f) {
            secondWalkCaptured = true; event("walk-2")
        }
        if (scriptStep == 3 && motion.phase == CharacterPhase.Action) {
            actionSeconds += seconds
            if (!actionCaptured && actionSeconds >= .7f) { actionCaptured = true; event("action") }
        }
    }
    fun script(assets: CharacterAssets, event: (String) -> Unit) {
        if (motion.phase != CharacterPhase.Idle) return
        when (scriptStep) {
            0 -> { event("placed"); motion.moveTo(FloorPoint(.55f, 0f)); scriptStep = 1 }
            1 -> { motion.moveTo(FloorPoint(.15f, -.4f)); scriptStep = 2 }
            2 -> { val clip = assets.idle.clips.first { it.name == assets.actions.first() }
                motion.playAction(clip.name, clip.seconds); scriptStep = 3 }
        }
    }
}

/** SceneView 4.79 has no ModelNode cross-fade. Its public PlayingAnimation map lets us
 * preserve accumulated clip time when the playback rate changes or AR tracking pauses.
 */
private class ClipPlayer(val node: ModelNode) {
    private var name: String? = null
    private var phase: CharacterPhase? = null
    private var elapsed = 0f
    private var sequence = -1
    fun pause() { node.playingAnimations.values.forEach { it.speed = 0f } }
    fun update(next: String, loop: Boolean, dt: Float, rate: Float, nextPhase: CharacterPhase, actionSequence: Int) {
        if (name != next || phase != nextPhase || sequence != actionSequence) {
            (0 until node.animationCount).forEach { node.stopAnimation(it) }
            node.playAnimation(next, speed = rate, loop = loop)
            name = next; phase = nextPhase; sequence = actionSequence; elapsed = 0f
        } else elapsed += dt * rate
        val index = (0 until node.animationCount).firstOrNull { node.animator.getAnimationName(it) == next } ?: return
        val duration = node.animator.getAnimationDuration(index)
        if (loop && duration > 0) elapsed %= duration
        node.playingAnimations[index] = ModelNode.PlayingAnimation(
            startTime = System.nanoTime() - (elapsed / rate * 1_000_000_000).toLong(), speed = rate, loop = loop)
    }
}

private fun isFloorHit(hit: HitResult): Boolean {
    val plane = hit.trackable as? Plane ?: return false
    return plane.type == Plane.Type.HORIZONTAL_UPWARD_FACING && plane.trackingState == TrackingState.TRACKING &&
        plane.isPoseInPolygon(hit.hitPose)
}
