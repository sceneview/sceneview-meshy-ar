package dev.sceneview.samples.meshy.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.sceneview.samples.meshy.GenerationState
import dev.sceneview.samples.meshy.GenerationViewModel
import dev.sceneview.samples.meshy.meshy.preparePhoto
import io.github.sceneview.ModelLoadState
import io.github.sceneview.SceneView
import io.github.sceneview.model.model
import io.github.sceneview.model.restPoseBoundingBox
import io.github.sceneview.rememberEngine
import io.github.sceneview.rememberModelLoader
import io.github.sceneview.rememberModelLoadState
import java.io.File
import java.util.Locale

@Composable
fun GenerateScreen(state: GenerationState, viewModel: GenerationViewModel, onPlace: (File) -> Unit) {
    var prompt by rememberSaveable { mutableStateOf("") }
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let { viewModel.generateImage { preparePhoto(context.contentResolver, it) } }
    }
    val busy = state is GenerationState.Submitting || state is GenerationState.Generating
    val file = when (state) {
        is GenerationState.Ready -> state.glbFile
        is GenerationState.Generating -> state.previewFile
        is GenerationState.Error -> state.previewFile
        else -> null
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("SceneView × Meshy", style = MaterialTheme.typography.headlineSmall)
        Text("Describe one object, or pick a photo. Text generation shows the mesh first, then adds PBR textures.")
        OutlinedTextField(
            value = prompt,
            onValueChange = { prompt = it.take(800) },
            label = { Text("Describe a 3D model") },
            supportingText = { Text("${prompt.length}/800") },
            enabled = !busy,
            minLines = 2, maxLines = 5,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            modifier = Modifier.fillMaxWidth(),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { viewModel.generateText(prompt.trim()) }, enabled = !busy && prompt.isNotBlank()) { Text("Generate") }
            OutlinedButton(onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, enabled = !busy) { Text("Pick a photo") }
        }
        when (state) {
            GenerationState.Submitting -> { LinearProgressIndicator(Modifier.fillMaxWidth()); Text("Preparing and submitting…") }
            is GenerationState.Generating -> {
                Text("${state.stage} · ${state.progress}%", style = MaterialTheme.typography.titleMedium)
                LinearProgressIndicator(progress = { state.progress / 100f }, modifier = Modifier.fillMaxWidth())
                state.thumbnailUrl?.let { url ->
                    AsyncImage(model = url, contentDescription = "Generation thumbnail", modifier = Modifier.size(112.dp))
                }
                if (state.previewFile != null) Text("Preview mesh — textures are being generated.")
            }
            is GenerationState.Error -> {
                Text(state.message, color = MaterialTheme.colorScheme.error)
                if (state.retryable) OutlinedButton(onClick = viewModel::retry) { Text("Resume task") }
                Text("Generate and Pick a photo create new tasks and may spend credits.", style = MaterialTheme.typography.bodySmall)
            }
            is GenerationState.Ready -> Text("Textured model ready", style = MaterialTheme.typography.titleMedium)
            GenerationState.Idle -> Unit
        }
        if (busy) TextButton(onClick = viewModel::cancel) { Text("Stop waiting") }
        file?.let { modelFile ->
            ModelPreview(modelFile, onHeight = { viewModel.reportHeight(modelFile, it) }, onPlace = { onPlace(modelFile) })
        }
        Text("Meshy estimates real-world size. Verify dimensions before relying on the AR view.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ModelPreview(file: File, onHeight: (Float) -> Unit, onPlace: () -> Unit) {
    val engine = rememberEngine()
    val loader = rememberModelLoader(engine)
    val loaded = rememberModelLoadState(loader, file.toURI().toString())
    val instance = (loaded as? ModelLoadState.Ready)?.instance
    val height = instance?.model?.restPoseBoundingBox?.halfExtent?.get(1)?.times(2)
    LaunchedEffect(file, height) { height?.let(onHeight) }
    Box(Modifier.fillMaxWidth().height(300.dp)) {
        // SceneView's default environment provides IBL lighting; fit the camera, not the mesh.
        SceneView(Modifier.fillMaxSize(), engine = engine, modelLoader = loader, autoFitContent = true) {
            instance?.let { ModelNode(modelInstance = it) }
        }
        when (loaded) {
            is ModelLoadState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            is ModelLoadState.Failed -> Text("Could not display this GLB: ${loaded.error.message}", Modifier.align(Alignment.Center).padding(16.dp))
            is ModelLoadState.Ready -> Unit
        }
    }
    height?.let { Text(String.format(Locale.US, "Estimated height: %.2f m", it)) }
    Button(onClick = onPlace, enabled = instance != null, modifier = Modifier.fillMaxWidth()) { Text("Place in AR") }
}
