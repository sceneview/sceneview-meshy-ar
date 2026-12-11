package dev.sceneview.samples.meshy

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.sceneview.meshy.MeshyClient
import dev.sceneview.meshy.MeshyException
import dev.sceneview.meshy.MeshyTask
import dev.sceneview.meshy.TaskStatus
import java.io.File
import java.util.logging.Level
import java.util.logging.Logger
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

    data class Submitting(val previewFile: File? = null) : GenerationState

    data class Generating(
        val stage: GenerationStage,
        val progress: Int,
        val thumbnailUrl: String? = null,
        val previewFile: File? = null,
    ) : GenerationState

    data class PreviewReady(
        val previewFile: File,
        val previewId: String,
        val texturePrompt: String,
        val error: String? = null,
    ) : GenerationState

    data class Ready(val glbFile: File, val heightMeters: Float? = null, val taskId: String? = null) : GenerationState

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
    private var lastKnownTask: MeshyTask? = null

    fun generateText(prompt: String) = start {
        previewFile = null
        lastKnownTask = null
        resumeTask = null
        mutableState.value = GenerationState.Submitting()
        val preview = client.createTextPreview(prompt)
        finishPreview(preview = preview, prompt = prompt)
    }

    private suspend fun finishPreview(preview: MeshyTask, prompt: String) {
        resumeTask = { finishPreview(preview = preview, prompt = prompt) }
        val completed = waitFor(task = preview, stage = GenerationStage.Preview)
        val file =
            client.downloadGlb(
                task = completed,
                target = File(cacheDir, "models/${completed.id}.glb"),
            )
        previewFile = file
        resumeTask = null
        mutableState.value = GenerationState.PreviewReady(
            previewFile = file,
            previewId = completed.id,
            texturePrompt = prompt,
        )
    }

    /** Only an explicit review decision starts the billable texture pass. */
    fun addTextures() {
        val preview = mutableState.value as? GenerationState.PreviewReady ?: return
        start {
            // Clear recovery before the billable POST: its response can be lost after creation.
            resumeTask = null
            lastKnownTask = null
            mutableState.value = GenerationState.Submitting(previewFile = preview.previewFile)
            val refine = try {
                client.createRefine(
                    previewId = preview.previewId,
                    texturePrompt = preview.texturePrompt,
                )
            } catch (error: MeshyException) {
                // A Network failure can hide an accepted, billed task. Never recreate it blindly.
                if (error is MeshyException.Network) throw error
                restorePreview(preview = preview, error = error)
                return@start
            }
            finishModel(task = refine, preview = preview)
        }
    }

    /**
     * Debug captures only: shows a GLB generated earlier as a finished preview or textured
     * model, so a new debug build can film the same model without paying for it again.
     */
    internal fun showCached(file: File, textured: Boolean, prompt: String) {
        job?.cancel()
        mutableState.value =
            if (textured) GenerationState.Ready(glbFile = file)
            else GenerationState.PreviewReady(previewFile = file, previewId = "cached", texturePrompt = prompt)
    }

    /** Discarding a completed preview spends no additional credits. */
    fun discard() {
        if (mutableState.value is GenerationState.PreviewReady) cancel()
    }

    private fun restorePreview(preview: GenerationState.PreviewReady, error: MeshyException) {
        resumeTask = null
        lastKnownTask = null
        mutableState.value = preview.copy(error = error.message)
    }

    private suspend fun finishModel(task: MeshyTask, preview: GenerationState.PreviewReady) {
        resumeTask = { finishModel(task = task, preview = preview) }
        try {
            val completed = waitFor(task = task, stage = GenerationStage.Refine)
            val file = client.downloadGlb(
                task = completed,
                target = File(cacheDir, "models/${completed.id}.glb"),
            )
            resumeTask = null
            mutableState.value = GenerationState.Ready(glbFile = file, taskId = completed.id)
        } catch (error: MeshyException.TaskFailed) {
            // FAILED and CANCELED are final, including when observed after resuming a task.
            restorePreview(preview = preview, error = error)
        }
    }

    private suspend fun waitFor(task: MeshyTask, stage: GenerationStage): MeshyTask {
        // A resumed read must not replace a newer status with the original create response.
        val knownTask = lastKnownTask?.takeIf { it.id == task.id } ?: task
        lastKnownTask = knownTask
        var thumbnail = knownTask.output?.thumbnailUrl
        mutableState.value =
            GenerationState.Generating(
                stage = stage,
                progress = knownTask.progress,
                thumbnailUrl = thumbnail,
                previewFile = previewFile,
            )
        var final = knownTask
        client.awaitTask(task.id).collect { update ->
            lastKnownTask = update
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
        val queuedTask = lastKnownTask?.takeIf { it.status == TaskStatus.PENDING }
        job?.cancel()
        job = null
        resumeTask = null
        lastKnownTask = null
        previewFile = null
        mutableState.value = GenerationState.Idle
        if (queuedTask != null) {
            // Independent cleanup: a new generation must not cancel this refund attempt.
            viewModelScope.launch {
                try {
                    client.deleteTask(id = queuedTask.id)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: Exception) {
                    // The task may have started since the last read (HTTP 409).
                    Logger.getLogger(GenerationViewModel::class.java.name).log(
                        Level.WARNING,
                        "Could not delete the queued Meshy task; polling has stopped.",
                        error,
                    )
                }
            }
        }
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
