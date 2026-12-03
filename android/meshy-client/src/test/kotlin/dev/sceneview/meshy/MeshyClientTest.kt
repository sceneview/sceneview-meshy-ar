package dev.sceneview.meshy

import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MeshyClientTest {
    @Test
    fun `text preview sends exactly the documented v2 JSON`() = runBlocking {
        ClientHarness().use { h ->
            h.server.enqueue(response(body = fixture("pending"), code = 202, retry = "2"))
            h.client().createTextPreview("a wooden chair")
            val request = h.server.takeRequest(2, TimeUnit.SECONDS)!!
            assertEquals("POST", request.method)
            assertEquals("/openapi/v2/text-to-3d", request.target)
            assertEquals("test-app-token", request.headers["X-App-Token"])
            assertNull(request.headers["Authorization"])
            assertJson(
                expected =
                    """
{
  "prompt": "a wooden chair",
  "should_texture": false,
  "ai_model": "latest",
  "auto_size": true,
  "origin_at": "bottom",
  "target_formats": [
    "glb"
  ],
  "should_remesh": true,
  "target_polycount": 30000
}
""",
                actual = request.body!!.utf8(),
            )
        }
    }

    @Test
    fun `refine uses retexture with automatic UVs`() = runBlocking {
        ClientHarness().use { h ->
            h.server.enqueue(response(body = fixture("pending"), code = 202))
            h.client().createRefine(previewId = "preview-123", texturePrompt = "oiled walnut")
            val request = h.server.takeRequest()
            assertEquals("/openapi/v2/retexture", request.target)
            assertJson(
                expected =
                    """
{
  "input_task_id": "preview-123",
  "texture_prompt": "oiled walnut",
  "texture_model": "meshy-7",
  "uv_mode": "auto",
  "enable_pbr": true,
  "texture_resolution": "2k",
  "target_formats": [
    "glb"
  ]
}
""",
                actual = request.body!!.utf8(),
            )
        }
    }

    @Test
    fun `polls every task via tasks and honors creation and read Retry-After on virtual time`() =
        runBlocking {
            ClientHarness().use { h ->
                h.server.enqueue(response(body = fixture("pending"), code = 202, retry = "2"))
                h.server.enqueue(response(body = fixture("pending"), retry = "3"))
                h.server.enqueue(response(body = fixture("in_progress"), retry = "7"))
                h.server.enqueue(response(fixture("succeeded")))
                val client = h.client()
                val task = client.createTextPreview("a chair")
                assertEquals(
                    listOf(TaskStatus.PENDING, TaskStatus.IN_PROGRESS, TaskStatus.SUCCEEDED),
                    client.awaitTask(task.id).toList().map { it.status },
                )
                assertEquals(listOf(2000L, 3000L, 7000L), h.delays)
                assertEquals(12000L, h.time.currentTime)
                h.server.takeRequest()
                repeat(3) {
                    assertEquals("/openapi/v2/tasks/task-123", h.server.takeRequest().target)
                }
            }
        }

    @Test
    fun `missing Retry-After defaults to five seconds`() = runBlocking {
        ClientHarness().use { h ->
            h.server.enqueue(response(fixture("pending")))
            h.server.enqueue(response(fixture("succeeded")))
            h.client().awaitTask("task-123").toList()
            assertEquals(listOf(5000L), h.delays)
        }
    }

    @Test
    fun `failed task emits final status then surfaces task_error`() = runBlocking {
        ClientHarness().use { h ->
            h.server.enqueue(response(fixture("failed")))
            val states = mutableListOf<TaskStatus>()
            val error =
                expectFailure<MeshyException.TaskFailed> {
                    h.client().awaitTask("task-123").collect { states += it.status }
                }
            assertEquals(listOf(TaskStatus.FAILED), states)
            assertEquals("invalid_input", error.taskError.type)
            assertEquals("No clear object found.", error.message)
        }
    }

    @Test
    fun `canceled is final`() = runBlocking {
        ClientHarness().use { h ->
            h.server.enqueue(response(fixture("canceled")))
            expectFailure<MeshyException.TaskFailed> { h.client().awaitTask("task-123").toList() }
            assertEquals(1, h.server.requestCount)
        }
    }

    @Test
    fun `unknown statuses and fields remain decodable`() = runBlocking {
        ClientHarness().use { h ->
            h.server.enqueue(response(body = fixture("future_status"), retry = "1"))
            h.server.enqueue(response(fixture("succeeded")))
            assertEquals(
                listOf(TaskStatus.UNKNOWN, TaskStatus.SUCCEEDED),
                h.client().awaitTask("task-123").toList().map { it.status },
            )
        }
    }

    @Test
    fun `401 maps even with a message-only body`() = runBlocking {
        errorResponse(code = 401, body = """{"message":"Invalid key"}""") {
            assertTrue(it is MeshyException.Unauthorized)
        }
    }

    @Test
    fun `402 maps to insufficient credits`() = runBlocking {
        errorResponse(
            code = 402,
            body =
                """{"type":"permission_denied","code":"plan_upgrade_required","message":"Upgrade"}""",
        ) {
            assertTrue(it is MeshyException.InsufficientCredits)
        }
    }

    @Test
    fun `429 request rate limit carries Retry-After`() = runBlocking {
        errorResponse(
            code = 429,
            body = """{"type":"rate_limited","code":"rate_limit_exceeded","message":"Slow down"}""",
            retry = "9",
        ) {
            assertEquals(9L, (it as MeshyException.RateLimited).retryAfter)
            assertEquals("rate_limit_exceeded", it.code)
            assertEquals("Too many requests. Wait 9 seconds.", it.message)
        }
    }

    @Test
    fun `429 pending task limit has no Retry-After`() = runBlocking {
        errorResponse(
            code = 429,
            body =
                """{"type":"rate_limited","code":"pending_task_limit_reached","message":"Queue full"}""",
        ) {
            assertNull((it as MeshyException.RateLimited).retryAfter)
            assertEquals("pending_task_limit_reached", it.code)
            assertEquals("Too many tasks are queued. Wait for one to finish.", it.message)
        }
    }

    @Test
    fun `429 messages use the code even when timing headers differ`() = runBlocking {
        errorResponse(code = 429, body = """{"code":"rate_limit_exceeded","message":"Wait"}""") {
            assertEquals("Too many requests.", it.message)
        }
        errorResponse(
            code = 429,
            body = """{"code":"pending_task_limit_reached","message":"Wait"}""",
            retry = "8",
        ) {
            assertEquals("Too many tasks are queued. Wait for one to finish.", it.message)
        }
        for (retry in listOf(null, "4")) {
            errorResponse(
                code = 429,
                body = """{"code":"future_code","message":"Meshy guidance"}""",
                retry = retry,
            ) { assertEquals("Meshy guidance", it.message) }
        }
        errorResponse(code = 429, body = """{"message":"Message only"}""") {
            assertEquals("Message only", it.message)
        }
    }

    @Test
    fun `delete accepts an empty success body and sends API headers`() = runBlocking {
        ClientHarness().use { h ->
            h.server.enqueue(response(body = "", code = 200))
            h.client().deleteTask(id = "task-123")
            val request = h.server.takeRequest()
            assertEquals("DELETE", request.method)
            assertEquals("/openapi/v2/tasks/task-123", request.target)
            assertEquals("test-app-token", request.headers["X-App-Token"])
            assertEquals(0L, request.bodySize)
        }
    }

    @Test
    fun `delete surfaces conflicts and server failures without retrying`() = runBlocking {
        for (code in listOf(409, 503)) {
            ClientHarness().use { h ->
                h.server.enqueue(response(body = """{"message":"Task is running"}""", code = code))
                val error = expectFailure<MeshyException> { h.client().deleteTask(id = "task-123") }
                if (code == 409) {
                    assertTrue(error is MeshyException.BadRequest)
                    assertEquals("Task is running", error.message)
                } else assertTrue(error is MeshyException.Network)
                assertEquals(1, h.server.requestCount)
                assertTrue(h.delays.isEmpty())
            }
        }
    }

    @Test
    fun `400 keeps the actionable message`() = runBlocking {
        errorResponse(code = 400, body = """{"message":"prompt is too long"}""") {
            assertEquals("prompt is too long", it.message)
        }
    }

    @Test
    fun `403 and 404 remain readable errors`() = runBlocking {
        for (code in listOf(403, 404)) errorResponse(
            code = code,
            body =
                """{"type":"permission_denied","code":"access_denied","message":"Access denied"}""",
        ) {
            assertTrue(it is MeshyException.BadRequest)
            assertEquals("Access denied", it.message)
        }
    }

    @Test
    fun `transient 503 on reads retries with backoff then succeeds`() = runBlocking {
        ClientHarness().use { h ->
            h.server.enqueue(response(body = "{}", code = 503))
            h.server.enqueue(response(fixture("succeeded")))
            assertEquals(TaskStatus.SUCCEEDED, h.client().getTask("task-123").status)
            assertEquals(listOf(1000L), h.delays)
        }
    }

    @Test
    fun `retries stop after three attempts and do not retry billable creation`() = runBlocking {
        ClientHarness().use { h ->
            repeat(5) { h.server.enqueue(response(body = "{}", code = 503)) }
            expectFailure<MeshyException.Network> { h.client().getTask("task-123") }
            assertEquals(listOf(1000L, 2000L, 4000L), h.delays)
            expectFailure<MeshyException.Network> { h.client().createTextPreview("a chair") }
            assertEquals(5, h.server.requestCount)
        }
    }

    @Test
    fun `overall timeout includes polling waits`() = runBlocking {
        ClientHarness().use { h ->
            h.server.enqueue(response(body = fixture("pending"), retry = "5"))
            expectFailure<MeshyException.Timeout> {
                h.client(timeout = 3000).awaitTask("task-123").toList()
            }
            assertEquals(3000L, h.time.currentTime)
            assertEquals(1, h.server.requestCount)
        }
    }

    @Test
    fun `downloads signed GLB without credentials and caches by task id`() = runBlocking {
        ClientHarness().use { h ->
            h.server.enqueue(response("glTFmodel-bytes"))
            val task =
                meshyJson.decodeFromString<MeshyTask>(
                    taskResponse(
                        status = "SUCCEEDED",
                        glb = h.server.url("/signed.glb?signature=xyz").toString(),
                    )
                )
            val client = h.client()
            val file = client.downloadGlb(task = task, target = File(h.dir, "models/task-123.glb"))
            assertEquals("glTFmodel-bytes", file.readText())
            assertEquals(File(h.dir, "models/task-123.glb"), file)
            val request = h.server.takeRequest()
            assertEquals("/signed.glb?signature=xyz", request.target)
            assertNull(request.headers["Authorization"])
            assertNull(request.headers["X-App-Token"])
            assertEquals(
                file,
                client.downloadGlb(task = task, target = File(h.dir, "models/task-123.glb")),
            )
            assertEquals(1, h.server.requestCount)
            assertEquals(listOf("task-123.glb"), file.parentFile!!.list()!!.toList())
        }
    }

    @Test
    fun `invalid magic never leaves a cached file or temporary download`() = runBlocking {
        ClientHarness().use { h ->
            h.server.enqueue(response("<html>not GLB</html>"))
            val task =
                meshyJson.decodeFromString<MeshyTask>(
                    taskResponse(status = "SUCCEEDED", glb = h.server.url("/bad").toString())
                )
            expectFailure<MeshyException.BadRequest> {
                h.client().downloadGlb(task = task, target = File(h.dir, "models/task-123.glb"))
            }
            assertEquals(0, File(h.dir, "models").list()!!.size)
        }
    }

    @Test
    fun `invalid task IDs cannot escape the model cache or tasks route`() = runBlocking {
        ClientHarness().use { h ->
            expectFailure<IllegalArgumentException> { h.client().getTask("../escape") }
            expectFailure<IllegalArgumentException> { h.client().deleteTask(id = "../escape") }
            expectFailure<IllegalArgumentException> {
                h.client()
                    .downloadGlb(
                        task = MeshyTask(id = "../escape", status = TaskStatus.SUCCEEDED),
                        target = File(h.dir, "unused.glb"),
                    )
            }
            assertEquals(0, h.server.requestCount)
        }
    }

    @Test
    fun `prompt validation happens before a paid request`() = runBlocking {
        ClientHarness().use { h ->
            expectFailure<IllegalArgumentException> { h.client().createTextPreview(" ") }
            expectFailure<IllegalArgumentException> {
                h.client().createTextPreview("a".repeat(801))
            }
            assertEquals(0, h.server.requestCount)
        }
    }

    @Test
    fun `network errors use bounded backoff`() = runBlocking {
        ClientHarness().use { h ->
            val client = h.client()
            h.server.close()
            expectFailure<MeshyException.Network> { client.getTask("task-123") }
            assertEquals(listOf(1000L, 2000L, 4000L), h.delays)
        }
    }

    @Test
    fun `cancellation aborts a slow response body`() = runBlocking {
        ClientHarness().use { h ->
            h.server.enqueue(
                mockwebserver3.MockResponse.Builder()
                    .body(fixture("succeeded"))
                    .bodyDelay(20, TimeUnit.SECONDS)
                    .build()
            )
            val client = h.client()
            val job = launch(Dispatchers.Default) { client.getTask("task-123") }
            assertNotNull(h.server.takeRequest(5, TimeUnit.SECONDS))
            withTimeout(2000) { job.cancelAndJoin() }
            assertTrue(job.isCancelled)
            assertTrue(h.delays.isEmpty())
        }
    }

    @Test
    fun `callers can override mobile request defaults`() = runBlocking {
        ClientHarness().use { h ->
            h.server.enqueue(response(body = fixture("pending"), code = 202))
            h.client()
                .createTextPreview(
                    TextPreviewRequest(
                        prompt = "a chair",
                        targetPolycount = 10_000,
                        autoSize = false,
                    )
                )
            val body = meshyJson.parseToJsonElement(h.server.takeRequest().body!!.utf8())
            val input = body as kotlinx.serialization.json.JsonObject
            assertEquals("10000", input["target_polycount"].toString())
            assertEquals("false", input["auto_size"].toString())
        }
    }

    @Test
    fun `server headers reach the API but never signed storage`() = runBlocking {
        ClientHarness().use { h ->
            h.server.enqueue(response(fixture("succeeded")))
            h.server.enqueue(response("glTFmodel"))
            val client =
                MeshyClient(
                    baseUrl = h.server.url("/").toString(),
                    headers = mapOf("Authorization" to "Bearer server-only-key"),
                )
            client.getTask("task-123")
            assertEquals("Bearer server-only-key", h.server.takeRequest().headers["Authorization"])
            val task =
                MeshyTask(
                    id = "task-123",
                    status = TaskStatus.SUCCEEDED,
                    output = TaskOutput(modelUrls = ModelUrls(h.server.url("/signed").toString())),
                )
            client.downloadGlb(task = task, target = File(h.dir, "chosen-name.glb"))
            assertNull(h.server.takeRequest().headers["Authorization"])
        }
    }

    @Test
    fun `overall timeout includes read backoff even with an injected clock`() = runBlocking {
        ClientHarness().use { h ->
            repeat(2) { h.server.enqueue(response(body = "{}", code = 503)) }
            h.server.enqueue(response(fixture("succeeded")))
            expectFailure<MeshyException.Timeout> {
                h.client(timeout = 2000).awaitTask("task-123").toList()
            }
            assertEquals(listOf(1000L, 2000L), h.delays)
        }
    }

    @Test
    fun `malformed responses become typed network errors`() = runBlocking {
        ClientHarness().use { h ->
            repeat(4) { h.server.enqueue(response("not JSON")) }
            expectFailure<MeshyException.Network> { h.client().getTask("task-123") }
            assertEquals(4, h.server.requestCount)
        }
    }

    @Test
    fun `missing output is rejected before downloading`() = runBlocking {
        ClientHarness().use { h ->
            expectFailure<MeshyException.BadRequest> {
                h.client()
                    .downloadGlb(
                        task = MeshyTask(id = "task-123", status = TaskStatus.SUCCEEDED),
                        target = File(h.dir, "chosen-name.glb"),
                    )
            }
            assertEquals(0, h.server.requestCount)
        }
    }

    private fun assertJson(expected: String, actual: String) =
        assertEquals(meshyJson.parseToJsonElement(expected), meshyJson.parseToJsonElement(actual))

    private suspend fun errorResponse(
        code: Int,
        body: String,
        retry: String? = null,
        check: (MeshyException) -> Unit,
    ) {
        ClientHarness().use { h ->
            h.server.enqueue(response(body = body, code = code, retry = retry))
            check(expectFailure { h.client().getTask("task-123") })
            assertEquals(1, h.server.requestCount)
        }
    }
}
