package dev.sceneview.samples.meshy

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.sceneview.samples.meshy.meshy.MeshyClient
import dev.sceneview.samples.meshy.meshy.MeshyException
import dev.sceneview.samples.meshy.meshy.MeshyTask
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class GenerationStage { Preview, Refine, Image }

sealed interface GenerationState {
    data object Idle : GenerationState
    data object Submitting : GenerationState
    data class Generating(
        val stage: GenerationStage,
        val progress: Int,
        val thumbnailUrl: String? = null,
        val previewFile: File? = null,
    ) : GenerationState
    data class Ready(val glbFile: File, val heightMeters: Float? = null) : GenerationState
    data class Error(val message: String, val retryable: Boolean, val previewFile: File? = null) : GenerationState
}

class GenerationViewModel(private val client: MeshyClient, private val cacheDir: File) : ViewModel() {
    private val mutableState = MutableStateFlow<GenerationState>(GenerationState.Idle)
    val state: StateFlow<GenerationState> = mutableState.asStateFlow()
    private var job: Job? = null
    private var resumeTask: (suspend () -> Unit)? = null
    private var previewFile: File? = null

    fun generateText(prompt: String) = start {
        previewFile = null
        resumeTask = null
        mutableState.value = GenerationState.Submitting
        val preview = client.createTextPreview(prompt)
        finishPreview(preview, prompt)
    }

    private suspend fun finishPreview(preview: MeshyTask, prompt: String) {
        resumeTask = { finishPreview(preview, prompt) }
        val completed = waitFor(preview, GenerationStage.Preview)
        previewFile = client.downloadGlb(completed, cacheDir)
        mutableState.value = GenerationState.Generating(GenerationStage.Refine, 0, completed.output?.thumbnailUrl, previewFile)
        // Clear recovery before the billable POST: its response can be lost after creation.
        resumeTask = null
        val refine = client.createRefine(preview.id, prompt)
        finishModel(refine, GenerationStage.Refine)
    }

    fun generateImage(photo: suspend () -> String) = start {
        previewFile = null
        resumeTask = null
        mutableState.value = GenerationState.Submitting
        val dataUri = withContext(Dispatchers.IO) { photo() }
        finishModel(client.createImageTo3d(dataUri), GenerationStage.Image)
    }

    private suspend fun finishModel(task: MeshyTask, stage: GenerationStage) {
        resumeTask = { finishModel(task, stage) }
        val completed = waitFor(task, stage)
        val file = client.downloadGlb(completed, cacheDir)
        resumeTask = null
        mutableState.value = GenerationState.Ready(file)
    }

    private suspend fun waitFor(task: MeshyTask, stage: GenerationStage): MeshyTask {
        var thumbnail = task.output?.thumbnailUrl
        mutableState.value = GenerationState.Generating(stage, task.progress, thumbnail, previewFile)
        var final = task
        client.awaitTask(task.id).collect { update ->
            final = update
            thumbnail = update.output?.thumbnailUrl ?: thumbnail
            mutableState.value = GenerationState.Generating(stage, update.progress.coerceIn(0, 100), thumbnail, previewFile)
        }
        return final
    }

    /** Resume reads/downloads for the known task, never silently create another paid task. */
    fun retry() { resumeTask?.let { action -> start(action) } }

    fun cancel() {
        job?.cancel()
        job = null
        resumeTask = null
        mutableState.value = GenerationState.Idle
    }

    fun reportHeight(file: File, height: Float) {
        val ready = mutableState.value as? GenerationState.Ready ?: return
        if (ready.glbFile == file) mutableState.value = ready.copy(heightMeters = height)
    }

    private fun start(action: suspend () -> Unit) {
        job?.cancel()
        job = viewModelScope.launch {
            try { action() }
            catch (cancellation: CancellationException) { throw cancellation }
            catch (error: Exception) {
                val retryable = resumeTask != null && when (error) {
                    is MeshyException.Network, is MeshyException.Timeout, is MeshyException.RateLimited -> true
                    else -> false
                }
                if (!retryable) resumeTask = null
                mutableState.value = GenerationState.Error(error.message ?: "Generation failed.", retryable, previewFile)
            }
        }
    }
}
