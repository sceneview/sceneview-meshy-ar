package dev.sceneview.samples.meshy

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.sceneview.meshy.MeshyClient
import dev.sceneview.meshy.MeshyException
import dev.sceneview.meshy.MeshyTask
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class GenerationStage {
    Preview,
    Refine,
}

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

    data class Error(val message: String, val retryable: Boolean, val previewFile: File? = null) :
        GenerationState
}

class GenerationViewModel(private val client: MeshyClient, private val cacheDir: File) :
    ViewModel() {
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
        finishPreview(preview = preview, prompt = prompt)
    }

    private suspend fun finishPreview(preview: MeshyTask, prompt: String) {
        resumeTask = { finishPreview(preview = preview, prompt = prompt) }
        val completed = waitFor(task = preview, stage = GenerationStage.Preview)
        previewFile =
            client.downloadGlb(
                task = completed,
                target = File(cacheDir, "models/${completed.id}.glb"),
            )
        mutableState.value =
            GenerationState.Generating(
                stage = GenerationStage.Refine,
                progress = 0,
                thumbnailUrl = completed.output?.thumbnailUrl,
                previewFile = previewFile,
            )
        // Clear recovery before the billable POST: its response can be lost after creation.
        resumeTask = null
        val refine = client.createRefine(previewId = preview.id, texturePrompt = prompt)
        finishModel(task = refine, stage = GenerationStage.Refine)
    }

    private suspend fun finishModel(task: MeshyTask, stage: GenerationStage) {
        resumeTask = { finishModel(task = task, stage = stage) }
        val completed = waitFor(task = task, stage = stage)
        val file =
            client.downloadGlb(
                task = completed,
                target = File(cacheDir, "models/${completed.id}.glb"),
            )
        resumeTask = null
        mutableState.value = GenerationState.Ready(file)
    }

    private suspend fun waitFor(task: MeshyTask, stage: GenerationStage): MeshyTask {
        var thumbnail = task.output?.thumbnailUrl
        mutableState.value =
            GenerationState.Generating(
                stage = stage,
                progress = task.progress,
                thumbnailUrl = thumbnail,
                previewFile = previewFile,
            )
        var final = task
        client.awaitTask(task.id).collect { update ->
            final = update
            thumbnail = update.output?.thumbnailUrl ?: thumbnail
            mutableState.value =
                GenerationState.Generating(
                    stage = stage,
                    progress = update.progress.coerceIn(0, 100),
                    thumbnailUrl = thumbnail,
                    previewFile = previewFile,
                )
        }
        return final
    }

    /** Resume reads/downloads for the known task, never silently create another paid task. */
    fun retry() {
        resumeTask?.let { action -> start(action) }
    }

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
        job =
            viewModelScope.launch {
                try {
                    action()
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: Exception) {
                    val retryable =
                        resumeTask != null &&
                            when (error) {
                                is MeshyException.Network,
                                is MeshyException.Timeout,
                                is MeshyException.RateLimited -> true
                                else -> false
                            }
                    if (!retryable) resumeTask = null
                    mutableState.value =
                        GenerationState.Error(
                            message = error.message ?: "Generation failed.",
                            retryable = retryable,
                            previewFile = previewFile,
                        )
                }
            }
    }
}
