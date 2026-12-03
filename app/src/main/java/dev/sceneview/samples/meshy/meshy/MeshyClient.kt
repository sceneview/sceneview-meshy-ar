package dev.sceneview.samples.meshy.meshy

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

const val TASK_TIMEOUT_MILLIS = 10 * 60 * 1000L
private const val DEFAULT_POLL_MILLIS = 5000L
private const val MAX_RETRIES = 3

class MeshyClient(
    proxyUrl: String,
    private val appToken: String = "",
    private val http: OkHttpClient = OkHttpClient.Builder()
        .callTimeout(60, TimeUnit.SECONDS)
        // A transport retry of a POST can create a second billable task.
        .retryOnConnectionFailure(false).build(),
    private val pollDelay: suspend (Long) -> Unit = { delay(it) },
    private val clockMillis: () -> Long = { System.nanoTime() / 1_000_000 },
    private val timeoutMillis: Long = TASK_TIMEOUT_MILLIS,
) {
    private val base = proxyUrl.trimEnd('/')
    private val nextPollAt = ConcurrentHashMap<String, Long>()

    suspend fun createTextPreview(prompt: String): MeshyTask {
        require(prompt.isNotBlank() && prompt.length <= 800) { "Use a prompt of 1–800 characters." }
        return create("text-to-3d", meshyJson.encodeToString(TextPreviewRequest(prompt)))
    }

    suspend fun createRefine(previewId: String, texturePrompt: String): MeshyTask {
        require(texturePrompt.isNotBlank() && texturePrompt.length <= 800)
        return create("retexture", meshyJson.encodeToString(RefineRequest(validId(previewId), texturePrompt)))
    }

    suspend fun createImageTo3d(imageDataUri: String): MeshyTask =
        create("image-to-3d", meshyJson.encodeToString(ImageRequest(imageDataUri)))

    private suspend fun create(route: String, body: String): MeshyTask = readTask(
        apiRequest("/openapi/v2/$route").post(body.toRequestBody("application/json".toMediaType())).build(),
        retry = false,
    )

    suspend fun getTask(id: String): MeshyTask = readTask(
        apiRequest("/openapi/v2/tasks/${validId(id)}").build(), retry = true,
    )

    fun awaitTask(id: String): Flow<MeshyTask> = flow {
        val started = clockMillis()
        val completed = withTimeoutOrNull(timeoutMillis) {
            var finished = false
            while (!finished) {
                val remaining = timeoutMillis - (clockMillis() - started)
                if (remaining <= 0) throw MeshyException.Timeout()
                val wait = (nextPollAt[id]?.minus(clockMillis()) ?: 0L).coerceAtLeast(0)
                if (wait >= remaining) { pollDelay(remaining); throw MeshyException.Timeout() }
                if (wait > 0) pollDelay(wait)
                val task = getTask(id)
                emit(task)
                when (task.status) {
                    TaskStatus.FAILED -> throw MeshyException.TaskFailed(task.taskError ?: TaskError("server_error", message = "Generation failed."))
                    TaskStatus.CANCELED -> throw MeshyException.TaskFailed(TaskError("invalid_input", message = "Task was canceled."))
                    TaskStatus.SUCCEEDED -> finished = true
                    else -> Unit // Future statuses remain pollable, bounded by the overall timeout.
                }
            }
            true
        }
        if (completed == null) throw MeshyException.Timeout()
    }

    suspend fun downloadGlb(task: MeshyTask, dir: File): File = withContext(Dispatchers.IO) {
        val models = File(dir, "models").apply { check(isDirectory || mkdirs()) }
        val target = File(models, "${validId(task.id)}.glb")
        if (target.isFile && hasGlbMagic(target)) return@withContext target
        val url = task.output?.modelUrls?.glb ?: throw MeshyException.BadRequest("Task has no GLB output.")
        val temp = File.createTempFile("download-", ".glb", models)
        try {
            retryTransient {
                // Signed URLs go directly to storage. Neither app token nor Authorization is sent.
                http.newCall(Request.Builder().url(url).build()).await { response ->
                    checkStatus(response)
                    val body = response.body
                    body.byteStream().use { input ->
                        temp.outputStream().use { output ->
                            val buffer = ByteArray(16 * 1024)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                }
            }
            if (!hasGlbMagic(temp)) throw MeshyException.BadRequest("Downloaded file is not a GLB (missing glTF header).")
            if (!temp.renameTo(target)) throw MeshyException.Network("Could not save the model cache.")
            target
        } finally { temp.delete() }
    }

    private fun apiRequest(path: String) = Request.Builder().url(base + path).apply {
        if (appToken.isNotEmpty()) header("X-App-Token", appToken)
    }

    private suspend fun readTask(request: Request, retry: Boolean): MeshyTask = withContext(Dispatchers.IO) {
        val operation: suspend () -> MeshyTask = {
            http.newCall(request).await { response ->
                checkStatus(response)
                val body = response.body.string()
                val task = try { meshyJson.decodeFromString<MeshyTask>(body) }
                catch (error: SerializationException) { throw MeshyException.Network("Invalid task response.", error) }
                nextPollAt[task.id] = clockMillis() + (retryAfter(response) ?: DEFAULT_POLL_MILLIS / 1000) * 1000
                if (task.status.isFinal) nextPollAt.remove(task.id)
                task
            }
        }
        if (retry) retryTransient(operation) else networkErrors(operation)
    }

    private suspend fun <T> retryTransient(operation: suspend () -> T): T {
        var attempt = 0
        while (true) {
            try { return networkErrors(operation) }
            catch (error: MeshyException.Network) {
                if (attempt == MAX_RETRIES) throw error
                pollDelay(1000L shl attempt++)
            }
        }
    }

    private suspend fun <T> networkErrors(operation: suspend () -> T): T = try { operation() }
    catch (error: CancellationException) { throw error }
    catch (error: IOException) { throw MeshyException.Network(cause = error) }

    private fun checkStatus(response: Response) {
        if (response.isSuccessful) return
        if (response.code >= 500) throw MeshyException.Network("Service unavailable (HTTP ${response.code}).")
        val error = runCatching { meshyJson.decodeFromString<ApiError>(response.body.string()) }.getOrDefault(ApiError())
        throw when (response.code) {
            401 -> MeshyException.Unauthorized()
            402 -> MeshyException.InsufficientCredits()
            429 -> MeshyException.RateLimited(retryAfter(response), error.code)
            else -> MeshyException.BadRequest(error.message)
        }
    }

    private fun retryAfter(response: Response): Long? = response.header("Retry-After")?.toLongOrNull()?.coerceAtLeast(0)
    private fun validId(id: String): String = id.also { require(it.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,199}"))) { "Invalid task ID." } }
    private fun hasGlbMagic(file: File) = file.inputStream().use { input ->
        val header = ByteArray(4)
        input.read(header) == 4 && header.contentEquals(byteArrayOf(0x67, 0x6c, 0x54, 0x46))
    }
}

/** Keep the continuation suspended through body consumption so cancellation closes the socket. */
private suspend fun <T> Call.await(read: (Response) -> T): T = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) { continuation.resumeWith(Result.failure(e)) }
        override fun onResponse(call: Call, response: Response) {
            continuation.resumeWith(runCatching { response.use(read) })
        }
    })
}
