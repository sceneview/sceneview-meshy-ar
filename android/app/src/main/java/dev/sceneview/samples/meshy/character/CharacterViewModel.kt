package dev.sceneview.samples.meshy.character

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.sceneview.meshy.AnimationRequest
import dev.sceneview.meshy.MeshyClient
import dev.sceneview.meshy.MeshyException
import dev.sceneview.meshy.MeshyTask
import dev.sceneview.meshy.ModelUrls
import dev.sceneview.meshy.RiggingRequest
import dev.sceneview.meshy.TaskOutput
import dev.sceneview.meshy.TextToMotionRequest
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Local, in-place clip files. One rig owns every clip, including generated motions. */
data class CharacterAssets(
    val rigId: String,
    val idle: GlbGaits.Prepared,
    val walk: GlbGaits.Prepared,
    val run: GlbGaits.Prepared,
    val actions: List<String>,
) {
    val walkingClip get() = walk.clips.firstOrNull { it.name.equals("Walking", true) || it.name == "Walk" }
        ?: error("Walking clip missing from rig output.")
    val runningClip get() = run.clips.firstOrNull { it.name.equals("Running", true) || it.name == "Run" }
        ?: error("Running clip missing from rig output.")
}

data class CharacterState(
    val assets: CharacterAssets? = null,
    val motion: GlbGaits.Prepared? = null,
    val motionPrompt: String? = null,
    val busy: Boolean = false,
    val message: String? = null,
    val canResume: Boolean = false,
)

/** Each accepted paid task is checkpointed before polling. Resume only reads known tasks;
 * an ambiguous create failure never silently resubmits a billed request.
 */
class CharacterViewModel(private val client: MeshyClient, private val cacheDir: File) : ViewModel() {
    private val mutableState = MutableStateFlow(CharacterState())
    val state = mutableState.asStateFlow()
    private var resume: (suspend () -> Unit)? = null
    private var sourceId: String? = null
    private var pendingMotionPrompt: String? = null

    fun begin(modelTaskId: String) {
        if (mutableState.value.busy || sourceId == modelTaskId) return
        sourceId = modelTaskId
        mutableState.value = CharacterState()
        launch {
            resume = null
            val rig = client.createRigging(RiggingRequest(inputTaskId = modelTaskId))
            finishRig(rig)
        }
    }

    private suspend fun finishRig(task: MeshyTask) {
        resume = { finishRig(task) }
        val rig = waitFor(task, "Rigging")
        val output = requireNotNull(rig.output)
        val walk = download(rig, requireNotNull(output.basicAnimations?.walkingGlbUrl), "walk")
        val run = download(rig, requireNotNull(output.basicAnimations?.runningGlbUrl), "run")
        // Validate gait measurements before spending on the library clips.
        require(walk.clips.firstOrNull { it.name == "Walking" || it.name == "Walk" }?.gait != null &&
            run.clips.firstOrNull { it.name == "Running" || it.name == "Run" }?.gait != null) {
            "Could not measure the feet in this rig. Use a character with named foot or toe joints."
        }
        resume = null
        val animated = client.createAnimation(AnimationRequest(rigTaskId = rig.id, actionIds = listOf(0, 28, 591, 326)))
        finishLibrary(animated, rig.id, walk, run)
    }

    private suspend fun finishLibrary(task: MeshyTask, rigId: String, walk: GlbGaits.Prepared, run: GlbGaits.Prepared) {
        resume = { finishLibrary(task, rigId, walk, run) }
        val completed = waitFor(task, "Adding Idle, Wave, Dance and Jumping Jacks")
        val idle = download(completed, requireNotNull(completed.output?.animationGlbUrl), "library")
        require(idle.clips.any { it.name == "Idle" || it.name == "Survey" }) { "Idle clip missing." }
        mutableState.value = CharacterState(assets = CharacterAssets(rigId, idle, walk, run,
            idle.clips.map { it.name }.filter { it != "Idle" && it != "Survey" }))
        resume = null
    }

    fun makeIt(prompt: String) {
        val rig = mutableState.value.assets ?: return
        if (mutableState.value.busy || prompt.isBlank()) return
        launch {
            pendingMotionPrompt = prompt.trim()
            resume = null
            val task = client.createTextToMotion(TextToMotionRequest(prompt.trim()))
            finishMotion(task, rig.rigId)
        }
    }

    private suspend fun finishMotion(task: MeshyTask, rigId: String) {
        resume = { finishMotion(task, rigId) }
        val motion = waitFor(task, "Making your motion")
        resume = null
        val animation = client.createAnimation(AnimationRequest(rigTaskId = rigId, motionTaskId = motion.id))
        finishAppliedMotion(animation)
    }

    private suspend fun finishAppliedMotion(task: MeshyTask) {
        resume = { finishAppliedMotion(task) }
        val completed = waitFor(task, "Applying motion to your character")
        val clip = download(completed, requireNotNull(completed.output?.animationGlbUrl), "motion")
        require(clip.clips.isNotEmpty()) { "The generated GLB contains no animation." }
        mutableState.update { it.copy(motion = clip, motionPrompt = pendingMotionPrompt,
            busy = false, message = null, canResume = false) }
        resume = null
    }

    fun retry() { resume?.let { launch(it) } }

    /** Explicitly start new paid tasks after a permanent or ambiguous creation failure. */
    fun startAgain() {
        if (mutableState.value.busy || mutableState.value.assets != null) return
        val modelTaskId = sourceId ?: return
        sourceId = null
        begin(modelTaskId)
    }

    private suspend fun waitFor(task: MeshyTask, label: String): MeshyTask {
        var result = task
        client.awaitTask(task.id).collect { update ->
            result = update
            mutableState.update { it.copy(message = "$label · ${update.progress}%") }
        }
        return result
    }

    private suspend fun download(task: MeshyTask, url: String, suffix: String): GlbGaits.Prepared {
        val file = client.downloadGlb(task.copy(output = TaskOutput(modelUrls = ModelUrls(url))),
            File(cacheDir, "characters/${task.id}-$suffix.glb"))
        return withContext(Dispatchers.IO) {
            GlbGaits.prepare(file, File(cacheDir, "characters/${task.id}-$suffix-in-place.glb"))
        }
    }

    private fun launch(action: suspend () -> Unit) {
        if (mutableState.value.busy) return
        mutableState.update { it.copy(busy = true, message = "Submitting…", canResume = false) }
        viewModelScope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val retryable = resume != null && (error is MeshyException.Network ||
                    error is MeshyException.Timeout || error is MeshyException.RateLimited)
                if (!retryable) resume = null
                mutableState.update { it.copy(busy = false, message = error.message ?: "Character preparation failed.", canResume = retryable) }
            }
        }
    }
}
