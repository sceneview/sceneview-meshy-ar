package dev.sceneview.meshy

import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** Default overall polling deadline, including reads and backoff. */
const val TASK_TIMEOUT_MILLIS = 10 * 60 * 1000L
private const val DEFAULT_POLL_MILLIS = 5000L
private const val MAX_RETRIES = 3

/**
 * Reusable v2 client for a proxy base URL or https://api.meshy.ai (without /openapi/v2). Apps must
 * never embed a Meshy key. Only servers may supply Authorization in [headers]. [pollDelay] and
 * monotonic [clockMillis] can be injected for deterministic polling tests. Creates are never
 * retried, even when the supplied [httpClient] enables transport retries.
 */
class MeshyClient(
    baseUrl: String,
    httpClient: OkHttpClient = OkHttpClient(),
    private val headers: Map<String, String> = emptyMap(),
    private val pollDelay: suspend (Long) -> Unit = { delay(it) },
    private val clockMillis: () -> Long = { System.nanoTime() / 1_000_000 },
    private val timeoutMillis: Long = TASK_TIMEOUT_MILLIS,
) {
    private val base = baseUrl.trimEnd('/')
    private val http =
        httpClient
            .newBuilder()
            .callTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    // Storage must never receive API headers, interceptors, cookies or authenticators.
    private val storageHttp =
        OkHttpClient.Builder()
            .callTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()

    init {
        require(timeoutMillis > 0) { "Use a positive timeout." }
        require(base.startsWith("https://") || base.startsWith("http://")) {
            "Use an HTTP base URL."
        }
    }

    private val nextPollAt = ConcurrentHashMap<String, Long>()

    /** Submit one billable mesh creation. A lost response may still mean a billed task. */
    suspend fun createTextPreview(request: TextPreviewRequest): MeshyTask {
        validPrompt(request.prompt)
        return create(route = "text-to-3d", body = meshyJson.encodeToString(request))
    }

    /** Convenience overload using [TextPreviewRequest]'s mobile defaults. */
    suspend fun createTextPreview(prompt: String): MeshyTask =
        createTextPreview(TextPreviewRequest(prompt = prompt))

    /**
     * Add PBR textures. Meshy Retexture docs: with input_task_id and kept UVs, the mesh keeps
     * its size and position. Otherwise it keeps its size and Meshy centers it.
     */
    suspend fun createRefine(request: RefineRequest): MeshyTask {
        validPrompt(request.texturePrompt)
        validId(request.inputTaskId)
        return create(route = "retexture", body = meshyJson.encodeToString(request))
    }

    /** Convenience overload using [RefineRequest]'s mobile defaults. */
    suspend fun createRefine(previewId: String, texturePrompt: String): MeshyTask =
        createRefine(RefineRequest(inputTaskId = previewId, texturePrompt = texturePrompt))

    /** Create a rig; the sample proxy accepts only input_task_id from its own flow. */
    suspend fun createRigging(request: RiggingRequest): MeshyTask {
        require((request.inputTaskId != null) xor (request.modelUrl != null))
        request.inputTaskId?.let { validId(it) }
        require(request.modelUrl == null || request.modelUrl.isNotBlank())
        require(request.animationType in listOf("biped", "quadruped"))
        require(request.heightMeters.isFinite() && request.heightMeters > 0)
        return create("rigging", meshyJson.encodeToString(request).withoutNulls())
    }

    /** Paid riggability check. Inspect riggable, animatable and reasons in output. */
    suspend fun createRiggingCheck(request: RiggingCheckRequest): MeshyTask {
        validId(request.inputTaskId)
        return create("rigging/check", meshyJson.encodeToString(request))
    }

    /** Apply library actions or a completed motion; never retries a billable POST. */
    suspend fun createAnimation(request: AnimationRequest): MeshyTask {
        validId(request.rigTaskId)
        require(listOf(request.actionId, request.actionIds, request.motionTaskId).count { it != null } == 1)
        request.actionId?.let { require(it >= 0) }
        request.actionIds?.let { ids ->
            require(ids.size in 1..10 && ids.distinct().size == ids.size && ids.all { it >= 0 })
        }
        request.motionTaskId?.let { validId(it) }
        return create("animations", meshyJson.encodeToString(request).withoutNulls())
    }

    /** Generate a motion only; Animation applies it to the rig. */
    suspend fun createTextToMotion(request: TextToMotionRequest): MeshyTask {
        require(request.prompt.isNotBlank() && request.prompt.length <= 400)
        require(request.duration in 2f..10f && request.duration * 2 % 1f == 0f)
        require(request.mode in listOf("swift", "prime"))
        return create("text-to-motion", meshyJson.encodeToString(request))
    }

    /** Free library listing, using the same authenticated transport and bounded read retries. */
    suspend fun listAnimations(): List<LibraryAnimation> = withContext(Dispatchers.IO) {
        retryTransient {
            networkErrors {
                http.newCall(apiRequest("/openapi/v2/animations/library").build()).await { response ->
                    checkStatus(response)
                    meshyJson.decodeFromString<List<LibraryAnimation>>(response.body.string())
                }
            }
        }
    }

    private fun String.withoutNulls(): String {
        val fields = meshyJson.decodeFromString<kotlinx.serialization.json.JsonObject>(this)
        return kotlinx.serialization.json.JsonObject(fields.filterValues {
            it != kotlinx.serialization.json.JsonNull
        }).toString()
    }

    private suspend fun create(route: String, body: String): MeshyTask =
        readTask(
            request =
                apiRequest("/openapi/v2/$route")
                    .post(body.toRequestBody("application/json".toMediaType()))
                    .build(),
            retry = false,
        )

    /** Read a task, retrying transient transport/5xx failures with bounded backoff. */
    suspend fun getTask(id: String): MeshyTask =
        readTask(request = apiRequest("/openapi/v2/tasks/${validId(id)}").build(), retry = true)

    /** Delete a task. PENDING credits are refunded; IN_PROGRESS returns HTTP 409. No retries. */
    suspend fun deleteTask(id: String) {
        val request = apiRequest("/openapi/v2/tasks/${validId(id)}").delete().build()
        withContext(Dispatchers.IO) {
            networkErrors {
                http.newCall(request).await { response -> checkStatus(response) }
            }
            nextPollAt.remove(id)
        }
    }

    /**
     * Emit progress through the final state, honoring Retry-After even before the first read.
     * Failure/cancellation emits the final task then throws; coroutine cancellation stops I/O.
     * Stopping collection does not cancel the remote task or refund credits.
     */
    fun awaitTask(id: String): Flow<MeshyTask> = flow {
        val started = clockMillis()
        val completed =
            withTimeoutOrNull(timeoutMillis) {
                var finished = false
                while (!finished) {
                    val remaining = timeoutMillis - (clockMillis() - started)
                    if (remaining <= 0) throw MeshyException.Timeout()
                    val wait = (nextPollAt[id]?.minus(clockMillis()) ?: 0L).coerceAtLeast(0)
                    if (wait >= remaining) {
                        pollDelay(remaining)
                        throw MeshyException.Timeout()
                    }
                    if (wait > 0) pollDelay(wait)
                    val task = getTask(id)
                    if (clockMillis() - started >= timeoutMillis) throw MeshyException.Timeout()
                    emit(task)
                    when (task.status) {
                        TaskStatus.FAILED ->
                            throw MeshyException.TaskFailed(
                                task.taskError
                                    ?: TaskError(
                                        type = "server_error",
                                        message = "Generation failed.",
                                    )
                            )
                        TaskStatus.CANCELED ->
                            throw MeshyException.TaskFailed(
                                TaskError(type = "invalid_input", message = "Task was canceled.")
                            )
                        TaskStatus.SUCCEEDED -> finished = true
                        else ->
                            Unit // Future statuses remain pollable, bounded by the overall timeout.
                    }
                }
                true
            }
        if (completed == null) throw MeshyException.Timeout()
    }

    /**
     * Meshy keeps API outputs for at most three days (except Enterprise). Signed URLs expire at
     * `expires_at`, which is always null on Text to 3D tasks: keep your own copy.
     * Download atomically to the caller's [target], reusing a file with valid glTF magic.
     * No API credentials are sent to storage. The caller owns cache eviction and file naming.
     */
    suspend fun downloadGlb(task: MeshyTask, target: File): File =
        withContext(Dispatchers.IO) {
            validId(task.id)
            val models = target.absoluteFile.parentFile
            check(models.isDirectory || models.mkdirs())
            if (target.isFile && hasGlbMagic(target)) return@withContext target
            val url =
                task.output?.modelUrls?.glb ?: task.output?.animationGlbUrl ?: task.output?.riggedCharacterGlbUrl
                    ?: throw MeshyException.BadRequest("Task has no GLB output.")
            val temp = File.createTempFile("download-", ".glb", models)
            try {
                retryTransient {
                    // Signed URLs go directly to storage.
                    // Neither app token nor Authorization is sent.
                    storageHttp.newCall(Request.Builder().url(url).build()).await { response ->
                        checkStatus(response)
                        val body = response.body
                        body.byteStream().use { input ->
                            temp.outputStream().use { output ->
                                input.copyTo(output)
                            }
                        }
                    }
                }
                if (!hasGlbMagic(temp))
                    throw MeshyException.BadRequest(
                        "Downloaded file is not a GLB (missing glTF header)."
                    )
                if (!temp.renameTo(target))
                    throw MeshyException.Network("Could not save the model cache.")
                target
            } finally {
                temp.delete()
            }
        }

    private fun apiRequest(path: String) =
        Request.Builder().url(base + path).apply {
            headers.forEach { (name, value) -> header(name, value) }
        }

    private suspend fun readTask(request: Request, retry: Boolean): MeshyTask =
        withContext(Dispatchers.IO) {
            val operation: suspend () -> MeshyTask = {
                http.newCall(request).await { response ->
                    checkStatus(response)
                    val body = response.body.string()
                    val task =
                        try {
                            meshyJson.decodeFromString<MeshyTask>(body)
                        } catch (error: SerializationException) {
                            throw MeshyException.Network(
                                message = "Invalid task response.",
                                cause = error,
                            )
                        }
                    nextPollAt[task.id] =
                        clockMillis() + (retryAfter(response) ?: DEFAULT_POLL_MILLIS / 1000) * 1000
                    if (task.status.isFinal) nextPollAt.remove(task.id)
                    task
                }
            }
            if (retry) retryTransient(operation) else networkErrors(operation)
        }

    private suspend fun <T> retryTransient(operation: suspend () -> T): T {
        var attempt = 0
        while (true) {
            try {
                return networkErrors(operation)
            } catch (error: MeshyException.Network) {
                if (attempt == MAX_RETRIES) throw error
                val backoffMillis = 1000L shl attempt
                attempt += 1
                pollDelay(backoffMillis)
            }
        }
    }

    private suspend fun <T> networkErrors(operation: suspend () -> T): T =
        try {
            operation()
        } catch (error: CancellationException) {
            throw error
        } catch (error: IOException) {
            throw MeshyException.Network(cause = error)
        }

    private fun checkStatus(response: Response) {
        if (response.isSuccessful) return
        if (response.code >= 500)
            throw MeshyException.Network("Service unavailable (HTTP ${response.code}).")
        val error =
            runCatching { meshyJson.decodeFromString<ApiError>(response.body.string()) }
                .getOrDefault(ApiError())
        throw when (response.code) {
            401 -> MeshyException.Unauthorized()
            402 -> MeshyException.InsufficientCredits()
            429 -> MeshyException.RateLimited(
                retryAfter = retryAfter(response),
                code = error.code,
                message = error.message,
            )
            else -> MeshyException.BadRequest(error.message)
        }
    }

    private fun retryAfter(response: Response): Long? =
        response.header("Retry-After")?.toLongOrNull()?.coerceAtLeast(0)

    private fun validPrompt(prompt: String) {
        require(prompt.isNotBlank() && prompt.length <= 800) { "Use a prompt of 1–800 characters." }
    }

    private fun validId(id: String): String =
        id.also {
            require(it.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,199}"))) { "Invalid task ID." }
        }

    private fun hasGlbMagic(file: File) =
        file.inputStream().use { input ->
            val header = ByteArray(4)
            input.read(header) == 4 && header.contentEquals(byteArrayOf(0x67, 0x6c, 0x54, 0x46))
        }
}

/** Keep the continuation suspended through body consumption so cancellation closes the socket. */
private suspend fun <T> Call.await(read: (Response) -> T): T =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWith(Result.failure(e))
                }

                override fun onResponse(call: Call, response: Response) {
                    continuation.resumeWith(runCatching { response.use(read) })
                }
            }
        )
    }
