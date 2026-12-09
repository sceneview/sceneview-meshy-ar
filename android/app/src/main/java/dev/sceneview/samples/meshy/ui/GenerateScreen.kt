package dev.sceneview.samples.meshy.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.sceneview.samples.meshy.GenerationState
import dev.sceneview.samples.meshy.GenerationViewModel
import io.github.sceneview.ModelLoadState
import io.github.sceneview.SceneView
import io.github.sceneview.math.Position
import io.github.sceneview.model.model
import io.github.sceneview.model.restPoseBoundingBox
import io.github.sceneview.rememberEngine
import io.github.sceneview.rememberModelLoadState
import io.github.sceneview.rememberModelLoader
import java.io.File
import java.util.Locale

@Composable
fun GenerateScreen(
    state: GenerationState,
    viewModel: GenerationViewModel,
    onPlace: (File) -> Unit,
    onBringToLife: (String) -> Unit,
) {
    var prompt by rememberSaveable { mutableStateOf("") }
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
    Column(
        modifier =
            Modifier.fillMaxSize()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(text = "SceneView × Meshy", style = MaterialTheme.typography.headlineSmall)
        Text("Describe one object. Generate a preview mesh, add PBR textures, then place it in AR.")
        OutlinedTextField(
            value = prompt,
            onValueChange = { prompt = it.take(800) },
            label = { Text("Describe a 3D model") },
            supportingText = { Text("${prompt.length}/800") },
            enabled = !busy && state !is GenerationState.PreviewReady,
            minLines = 2,
            maxLines = 5,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            modifier = Modifier.fillMaxWidth(),
        )
        val canGenerate = !busy && state !is GenerationState.PreviewReady && prompt.isNotBlank()
        val onGenerate = { viewModel.generateText(prompt.trim()) }
        // One filled button per screen: once a model is shown, its next step is the primary one.
        if (file == null) {
            Button(onClick = onGenerate, enabled = canGenerate) { Text("Generate") }
        } else {
            OutlinedButton(onClick = onGenerate, enabled = canGenerate) { Text("Generate") }
        }
        GenerationProgress(state = state, onRetry = viewModel::retry)
        if (state is GenerationState.PreviewReady) {
            Text("Review the untextured mesh. Adding textures spends additional Meshy credits.")
            state.error?.let { message ->
                Text(text = message, color = MaterialTheme.colorScheme.error)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = viewModel::addTextures) { Text("Add textures") }
                OutlinedButton(onClick = viewModel::discard) { Text("Discard") }
            }
        }
        if (state is GenerationState.Generating) {
            TextButton(onClick = viewModel::cancel) { Text("Stop waiting") }
        }
        file?.let { modelFile ->
            ModelPreview(
                file = modelFile,
                canPlace = state is GenerationState.Ready,
                onHeight = { viewModel.reportHeight(file = modelFile, height = it) },
                onPlace = { onPlace(modelFile) },
            )
        }
        if (state is GenerationState.Ready && state.taskId != null) {
            Text("For a humanoid in a T-pose or A-pose: rig at 1.7 m, then add Idle, Wave, Dance and Jumping Jacks. 17 additional credits.")
            OutlinedButton(onClick = { onBringToLife(state.taskId) }) { Text("Bring it to life") }
        }
        Text(
            text =
                "Meshy estimates real-world size. Verify dimensions before relying on the AR view.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun GenerationProgress(state: GenerationState, onRetry: () -> Unit) {
    when (state) {
        is GenerationState.Submitting -> {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Preparing and submitting…")
        }
        is GenerationState.Generating -> {
            Text(
                text = "${state.stage} · ${state.progress}%",
                style = MaterialTheme.typography.titleMedium,
            )
            LinearProgressIndicator(
                progress = { state.progress / 100f },
                modifier = Modifier.fillMaxWidth(),
            )
            state.thumbnailUrl?.let { url ->
                AsyncImage(
                    model = url,
                    contentDescription = "Generation thumbnail",
                    modifier = Modifier.size(112.dp),
                )
            }
            if (state.previewFile != null) Text("Preview mesh — textures are being generated.")
        }
        is GenerationState.Error -> {
            Text(text = state.message, color = MaterialTheme.colorScheme.error)
            if (state.retryable) OutlinedButton(onClick = onRetry) { Text("Resume task") }
            Text(
                text = "Generate creates new tasks and may spend credits.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        is GenerationState.Ready ->
            Text(text = "Textured model ready", style = MaterialTheme.typography.titleMedium)
        is GenerationState.PreviewReady ->
            Text(text = "Preview ready for review", style = MaterialTheme.typography.titleMedium)
        GenerationState.Idle -> Unit
    }
}

@Composable
private fun ModelPreview(
    file: File,
    canPlace: Boolean,
    onHeight: (Float) -> Unit,
    onPlace: () -> Unit,
) {
    val engine = rememberEngine()
    val loader = rememberModelLoader(engine)
    val loaded =
        rememberModelLoadState(modelLoader = loader, fileLocation = file.toURI().toString())
    val instance = (loaded as? ModelLoadState.Ready)?.instance
    val height = instance?.model?.restPoseBoundingBox?.halfExtent?.get(1)?.times(2)
    LaunchedEffect(key1 = file, key2 = height) { height?.let(onHeight) }
    Box(
        Modifier.fillMaxWidth()
            .height(300.dp)
            .clip(MaterialTheme.shapes.large)
            .background(MaterialTheme.colorScheme.surfaceVariant)
    ) {
        // SceneView's default environment provides IBL lighting; fit the camera, not the mesh.
        // A translucent view lets the card color show instead of a black background.
        SceneView(
            modifier = Modifier.fillMaxSize(),
            engine = engine,
            modelLoader = loader,
            isOpaque = false,
            autoFitContent = true,
        ) {
            instance?.let { model ->
                FloorContactShadow(model = model)
                ModelNode(modelInstance = model, centerOrigin = Position(x = 0f, y = -1f, z = 0f))
            }
        }
        when (loaded) {
            is ModelLoadState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            is ModelLoadState.Failed ->
                Text(
                    text = "Could not display this GLB: ${loaded.error.message}",
                    modifier = Modifier.align(Alignment.Center).padding(16.dp),
                )
            is ModelLoadState.Ready -> Unit
        }
    }
    height?.let { Text(String.format(Locale.US, "Estimated height: %.2f m", it)) }
    if (canPlace) {
        Button(onClick = onPlace, enabled = instance != null, modifier = Modifier.fillMaxWidth()) {
            Text("Place in AR")
        }
    }
}
