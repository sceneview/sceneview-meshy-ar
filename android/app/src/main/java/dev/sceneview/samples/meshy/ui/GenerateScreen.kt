package dev.sceneview.samples.meshy.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import dev.sceneview.samples.meshy.GenerationStage
import dev.sceneview.samples.meshy.GenerationState
import dev.sceneview.samples.meshy.GenerationViewModel
import io.github.sceneview.ExperimentalSceneViewApi
import io.github.sceneview.ModelLoadState
import io.github.sceneview.SceneView
import io.github.sceneview.environment.rememberHDREnvironment
import io.github.sceneview.math.Position
import io.github.sceneview.math.Rotation
import io.github.sceneview.model.model
import io.github.sceneview.model.restPoseBoundingBox
import io.github.sceneview.rememberEngine
import io.github.sceneview.rememberEnvironment
import io.github.sceneview.rememberEnvironmentLoader
import io.github.sceneview.rememberModelLoadState
import io.github.sceneview.rememberModelLoader
import java.io.File
import java.util.Locale
import kotlin.math.sin

/**
 * @param prompt held by the caller, so it survives a trip to AR and back.
 * @param showCharacterEntry the "Bring it to life" step of the living-character sample.
 */
@Composable
fun GenerateScreen(
    state: GenerationState,
    viewModel: GenerationViewModel,
    prompt: String,
    onPromptChange: (String) -> Unit,
    onPlace: (File) -> Unit,
    onBringToLife: (String) -> Unit,
    showCharacterEntry: Boolean = true,
) {
    val busy = state is GenerationState.Submitting || state is GenerationState.Generating
    val file =
        when (state) {
            is GenerationState.Ready -> state.glbFile
            is GenerationState.PreviewReady -> state.previewFile
            is GenerationState.Submitting -> state.previewFile
            is GenerationState.Generating -> state.previewFile
            is GenerationState.Error -> state.previewFile
            else -> null
        }
    // Once there is a model to look at, the prompt folds to two lines and the stage leads.
    val folded = file != null || busy
    var height by remember(file) { mutableStateOf<Float?>(null) }
    Column(
        modifier =
            Modifier.fillMaxSize()
                .background(StudioObsidian)
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                "SceneView × Meshy",
                color = StudioText,
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                "Text to 3D, PBR textures, then your room.",
                color = StudioMuted,
                fontSize = 13.sp,
            )
        }
        if (folded) {
            FoldedPrompt(prompt)
        } else {
            OutlinedTextField(
                value = prompt,
                onValueChange = { onPromptChange(it.take(800)) },
                label = { Text("Describe one object") },
                supportingText = { Text("${prompt.length}/800", style = TabularSmall) },
                minLines = 2,
                maxLines = 5,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                shape = RoundedCornerShape(20.dp),
                colors =
                    OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = StudioSurface,
                        unfocusedContainerColor = StudioSurface,
                        unfocusedBorderColor = StudioHairline,
                    ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Stage(state = state, file = file, height = height, onHeight = { measured ->
            height = measured
            file?.let { viewModel.reportHeight(file = it, height = measured) }
        })
        Actions(
            state = state,
            file = file,
            canGenerate = !busy && state !is GenerationState.PreviewReady && prompt.isNotBlank(),
            onGenerate = { viewModel.generateText(prompt.trim()) },
            viewModel = viewModel,
            onPlace = onPlace,
        )
        if (showCharacterEntry && state is GenerationState.Ready && state.taskId != null) {
            Text(
                "For a humanoid in a T-pose or A-pose: rig at 1.7 m, then add Idle, Wave, Dance " +
                    "and Jumping Jacks. 17 additional credits.",
                color = StudioMuted,
                fontSize = 13.sp,
            )
            OutlinedButton(onClick = { onBringToLife(state.taskId) }) { Text("Bring it to life") }
        }
        Text(
            "Meshy estimates real-world size. Check it in AR before you rely on it.",
            color = StudioMuted,
            fontSize = 12.sp,
        )
    }
}

private val TabularSmall = TextStyle(fontSize = 12.sp, fontFeatureSettings = "tnum")

@Composable
private fun FoldedPrompt(prompt: String) {
    Text(
        text = prompt.ifBlank { "Your prompt" },
        color = StudioText,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier =
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(StudioSurface)
                .border(1.dp, StudioHairline, RoundedCornerShape(16.dp))
                .padding(horizontal = 14.dp, vertical = 10.dp),
    )
}

/** The product stage: always the same size, so nothing jumps while a model arrives. */
@Composable
private fun Stage(
    state: GenerationState,
    file: File?,
    height: Float?,
    onHeight: (Float) -> Unit,
) {
    val shape = RoundedCornerShape(24.dp)
    Box(
        Modifier.fillMaxWidth()
            .height(420.dp)
            .clip(shape)
            .background(StudioStageBrush)
            .border(1.dp, StudioHairline, shape)
    ) {
        var shown by remember(file) { mutableStateOf(false) }
        if (file != null) {
            ModelStage(file = file, onHeight = onHeight, onShown = { shown = true })
        }
        // A veil the colour of the stage stays over the view until the model's first frame,
        // then fades: no empty box between "mesh downloaded" and "mesh on screen".
        val veil by animateFloatAsState(if (file != null && shown) 0f else 1f, tween(320), label = "Stage veil")
        if (veil > 0f) {
            Box(Modifier.fillMaxSize().alpha(veil).background(StudioStageBrush))
        }
        StageProgress(state = state, modelShown = file != null && shown)
        val pill =
            when {
                height == null || !shown -> null
                state is GenerationState.Ready -> "PBR textured · " + estimate(height)
                state is GenerationState.PreviewReady -> "Untextured mesh · " + estimate(height)
                else -> null
            }
        // Top left, like the progress pill: the boots and their shadow stay clear.
        pill?.let { StudioPill(it, Modifier.align(Alignment.TopStart).padding(14.dp)) }
    }
}

private fun estimate(height: Float) = String.format(Locale.US, "Est. %.2f m", height)

@Composable
private fun androidx.compose.foundation.layout.BoxScope.StageProgress(
    state: GenerationState,
    modelShown: Boolean,
) {
    when (state) {
        is GenerationState.Submitting ->
            CenterProgress(label = "Submitting…", progress = null, thumbnail = null)
        is GenerationState.Generating -> {
            val label =
                when (state.stage) {
                    GenerationStage.Preview -> "Text to 3D"
                    GenerationStage.Refine -> "Adding textures"
                }
            if (modelShown) {
                // Textures on the way: the preview mesh stays on stage, the progress on top.
                StudioPill("$label · ${state.progress}%", Modifier.align(Alignment.TopStart).padding(14.dp))
                LinearProgressIndicator(
                    progress = { state.progress / 100f },
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp),
                    color = StudioAccent,
                    trackColor = StudioHairline,
                )
            } else {
                CenterProgress(label = label, progress = state.progress, thumbnail = state.thumbnailUrl)
            }
        }
        GenerationState.Idle ->
            Text(
                "Your model appears here",
                color = StudioMuted,
                fontSize = 13.sp,
                modifier = Modifier.align(Alignment.Center),
            )
        else -> Unit
    }
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.CenterProgress(
    label: String,
    progress: Int?,
    thumbnail: String?,
) {
    Column(
        Modifier.align(Alignment.Center),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        thumbnail?.let { url ->
            AsyncImage(
                model = url,
                contentDescription = "Generation thumbnail",
                modifier = Modifier.size(120.dp).clip(RoundedCornerShape(16.dp)),
            )
        }
        if (progress == null) {
            CircularProgressIndicator(color = StudioAccent, trackColor = StudioHairline)
        } else {
            CircularProgressIndicator(
                progress = { progress / 100f },
                color = StudioAccent,
                trackColor = StudioHairline,
            )
        }
        Text(
            if (progress == null) label else "$label · $progress%",
            color = StudioText,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            style = TextStyle(fontFeatureSettings = "tnum"),
        )
    }
}

/** One filled orange button per step; the alternatives stay quiet. */
@Composable
private fun Actions(
    state: GenerationState,
    file: File?,
    canGenerate: Boolean,
    onGenerate: () -> Unit,
    viewModel: GenerationViewModel,
    onPlace: (File) -> Unit,
) {
    val primary = ButtonDefaults.buttonColors(containerColor = StudioAccent, contentColor = StudioText)
    val tall = Modifier.fillMaxWidth().heightIn(min = 52.dp)
    when (state) {
        is GenerationState.PreviewReady -> {
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = viewModel::addTextures, colors = primary, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) {
                    Text("Add textures · 10 credits", fontWeight = FontWeight.SemiBold)
                }
                TextButton(onClick = viewModel::discard) { Text("Discard", color = StudioMuted) }
            }
        }
        is GenerationState.Ready ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { onPlace(state.glbFile) }, colors = primary, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) {
                    Text("Place in AR", fontWeight = FontWeight.SemiBold)
                }
                TextButton(onClick = onGenerate, enabled = canGenerate) { Text("New model", color = StudioMuted) }
            }
        is GenerationState.Generating ->
            TextButton(onClick = viewModel::cancel, modifier = Modifier.fillMaxWidth()) {
                Text("Stop waiting", color = StudioMuted)
            }
        is GenerationState.Submitting -> Unit
        is GenerationState.Error -> {
            Text(state.message, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (state.retryable) {
                    Button(onClick = viewModel::retry, colors = primary) { Text("Resume task") }
                }
                TextButton(onClick = onGenerate, enabled = canGenerate) { Text("Generate again", color = StudioMuted) }
            }
            Text("Generate creates new tasks and may spend credits.", color = StudioMuted, fontSize = 12.sp)
        }
        GenerationState.Idle ->
            Button(onClick = onGenerate, enabled = canGenerate && file == null, colors = primary, modifier = tall) {
                Text("Generate · 5 credits", fontWeight = FontWeight.SemiBold)
            }
    }
}

/**
 * The model under a studio light: SceneView's dark showroom HDR (CC0, made for SceneView's own
 * viewer) gives the gold visor and glossy paint their highlights, without a skybox so the stage
 * gradient stays behind. A 3/4 view from slightly above, swaying gently until the first touch.
 */
@OptIn(ExperimentalSceneViewApi::class)
@Composable
private fun ModelStage(file: File, onHeight: (Float) -> Unit, onShown: () -> Unit) {
    val engine = rememberEngine()
    val loader = rememberModelLoader(engine)
    val environmentLoader = rememberEnvironmentLoader(engine)
    val studio = rememberHDREnvironment(environmentLoader, STUDIO_HDR, createSkybox = false)
    LaunchedEffect(studio) { studio?.indirectLight?.intensity = STUDIO_IBL_INTENSITY }
    val fallback = rememberEnvironment(environmentLoader, isOpaque = false)
    val loaded =
        rememberModelLoadState(modelLoader = loader, fileLocation = file.toURI().toString())
    val instance = (loaded as? ModelLoadState.Ready)?.instance
    val height = instance?.model?.restPoseBoundingBox?.halfExtent?.get(1)?.times(2)
    LaunchedEffect(file, height) { height?.let(onHeight) }
    var swaying by remember { mutableStateOf(true) }
    var turntable by remember { mutableStateOf<io.github.sceneview.node.Node?>(null) }
    var framesWithModel by remember(file) { mutableStateOf(0) }
    val start = remember { System.nanoTime() }
    Box(
        Modifier.fillMaxSize().pointerInput(Unit) {
            // Watch the first touch without taking it: the camera gestures still get it.
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                swaying = false
            }
        }
    ) {
        SceneView(
            modifier = Modifier.fillMaxSize(),
            engine = engine,
            modelLoader = loader,
            environmentLoader = environmentLoader,
            environment = studio ?: fallback,
            isOpaque = false,
            autoFitContent = true,
            onFrame = { now ->
                if (swaying) {
                    val seconds = (now - start) / 1e9f
                    turntable?.rotation = Rotation(x = HERO_PITCH, y = HERO_YAW + SWAY * sin(seconds * SWAY_SPEED))
                }
                // The second frame with the model in the scene is the first one on screen.
                if (instance != null && studio != null && framesWithModel < 2 && ++framesWithModel == 2) onShown()
            },
        ) {
            instance?.let { model ->
                Node(
                    rotation = Rotation(x = HERO_PITCH, y = HERO_YAW),
                    apply = { turntable = this },
                ) {
                    FloorContactShadow(model = model)
                    ModelNode(modelInstance = model, centerOrigin = Position(x = 0f, y = -1f, z = 0f))
                }
            }
        }
        if (loaded is ModelLoadState.Failed) {
            Text(
                "Could not display this GLB: ${loaded.error.message}",
                color = StudioText,
                modifier = Modifier.align(Alignment.Center).padding(16.dp),
            )
        }
    }
}

private const val STUDIO_HDR = "environments/studio_showroom_dark_2k.hdr"

/** The intensity SceneView's own viewer gives this map (ShowroomStage.DARK_SHOWROOM_INTENSITY). */
private const val STUDIO_IBL_INTENSITY = 32_000f

/** A 3/4 view: turned 25° and seen from slightly above (the stage tilts toward the camera). */
private const val HERO_YAW = 25f
private const val HERO_PITCH = 8f

/** ±20° around the 3/4 view, at most ~11°/s: the model breathes but never turns its back. */
private const val SWAY = 20f
private const val SWAY_SPEED = .55f
