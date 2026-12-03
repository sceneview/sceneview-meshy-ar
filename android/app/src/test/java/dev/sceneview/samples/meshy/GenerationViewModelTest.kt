package dev.sceneview.samples.meshy

import androidx.lifecycle.ViewModelStore
import dev.sceneview.meshy.ClientHarness
import dev.sceneview.meshy.MeshyClient
import dev.sceneview.meshy.fixture
import dev.sceneview.meshy.meshyJson
import dev.sceneview.meshy.response
import dev.sceneview.meshy.taskResponse
import java.util.concurrent.TimeUnit
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.logging.Logger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GenerationViewModelTest {
    private val store = ViewModelStore()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        store.clear()
        Dispatchers.resetMain()
    }

    private fun viewModel(h: ClientHarness) =
        GenerationViewModel(client = h.client(), cacheDir = h.dir).also {
            store.put("generation", it)
        }

    @Test
    fun `text waits for review then shows preview while refining and swaps to textured GLB`() = runBlocking {
        ClientHarness().use { h ->
            h.server.enqueue(
                response(
                    body = taskResponse(status = "PENDING", id = "preview"),
                    code = 202,
                    retry = "1",
                )
            )
            h.server.enqueue(
                response(body = taskResponse(status = "IN_PROGRESS", id = "preview"), retry = "1")
            )
            h.server.enqueue(
                response(
                    taskResponse(
                        status = "SUCCEEDED",
                        id = "preview",
                        glb = h.server.url("/preview.glb").toString(),
                    )
                )
            )
            h.server.enqueue(response("glTFpreview"))
            h.server.enqueue(
                response(
                    body = taskResponse(status = "PENDING", id = "refine"),
                    code = 202,
                    retry = "1",
                )
            )
            h.server.enqueue(
                response(
                    taskResponse(
                        status = "SUCCEEDED",
                        id = "refine",
                        glb = h.server.url("/refine.glb").toString(),
                    )
                )
            )
            h.server.enqueue(response("glTFtextured"))
            val vm = viewModel(h)
            val states = mutableListOf<GenerationState>()
            val collect = launch(Dispatchers.Unconfined) { vm.state.collect { states += it } }
            vm.generateText("a wooden chair")
            val preview = withTimeout(10_000) {
                vm.state.first { it is GenerationState.PreviewReady }
            } as GenerationState.PreviewReady
            assertEquals("glTFpreview", preview.previewFile.readText())
            assertEquals("preview", preview.previewId)
            assertEquals("a wooden chair", preview.texturePrompt)
            assertEquals(4, h.server.requestCount)
            vm.retry()
            assertEquals(preview, vm.state.value)
            assertEquals(4, h.server.requestCount)
            vm.addTextures()
            val ready =
                withTimeout(10_000) { vm.state.first { it is GenerationState.Ready } }
                    as GenerationState.Ready
            collect.cancelAndJoin()
            assertEquals(GenerationState.Idle, states.first())
            assertTrue(states.contains(GenerationState.Submitting()))
            assertTrue(states.contains(GenerationState.Submitting(previewFile = preview.previewFile)))
            val generating = states.filterIsInstance<GenerationState.Generating>()
            assertEquals(
                listOf(GenerationStage.Preview, GenerationStage.Refine),
                generating.map { it.stage }.distinct(),
            )
            assertTrue(
                generating
                    .filter { it.stage == GenerationStage.Refine }
                    .all { it.previewFile?.readText() == "glTFpreview" }
            )
            assertTrue(generating.any { it.thumbnailUrl != null })
            assertEquals("refine.glb", ready.glbFile.name)
            assertEquals("glTFtextured", ready.glbFile.readText())
            vm.reportHeight(file = ready.glbFile, height = 1.2f)
            assertEquals(1.2f, (vm.state.value as GenerationState.Ready).heightMeters)
        }
    }

    @Test
    fun `resume after read failure keeps task ID and does not create another paid task`() =
        runBlocking {
            ClientHarness().use { h ->
                h.server.enqueue(
                    response(
                        body = taskResponse(status = "PENDING", id = "preview"),
                        code = 202,
                        retry = "1",
                    )
                )
                repeat(4) { h.server.enqueue(response(body = "{}", code = 503)) }
                val vm = viewModel(h)
                vm.generateText("a chair")
                val error =
                    withTimeout(10_000) { vm.state.first { it is GenerationState.Error } }
                        as GenerationState.Error
                assertTrue(error.retryable)
                h.server.enqueue(
                    response(
                        taskResponse(
                            status = "SUCCEEDED",
                            id = "preview",
                            glb = h.server.url("/preview.glb").toString(),
                        )
                    )
                )
                h.server.enqueue(response("glTFresumed"))
                h.server.enqueue(
                    response(
                        body = taskResponse(status = "PENDING", id = "refine"),
                        code = 202,
                        retry = "0",
                    )
                )
                h.server.enqueue(
                    response(
                        taskResponse(
                            status = "SUCCEEDED",
                            id = "refine",
                            glb = h.server.url("/refine.glb").toString(),
                        )
                    )
                )
                h.server.enqueue(response("glTFrefined"))
                vm.retry()
                withTimeout(10_000) { vm.state.first { it is GenerationState.PreviewReady } }
                assertEquals(7, h.server.requestCount)
                vm.addTextures()
                withTimeout(10_000) { vm.state.first { it is GenerationState.Ready } }
                val requests = List(h.server.requestCount) { h.server.takeRequest() }
                assertEquals(1, requests.count { it.target == "/openapi/v2/text-to-3d" })
                assertEquals(1, requests.count { it.target == "/openapi/v2/retexture" })
                assertEquals(5, requests.count { it.target == "/openapi/v2/tasks/preview" })
            }
        }

    @Test
    fun `task input errors are actionable without a retry button`() = runBlocking {
        ClientHarness().use { h ->
            h.server.enqueue(response(body = fixture("pending"), code = 202, retry = "0"))
            h.server.enqueue(response(fixture("failed")))
            val vm = viewModel(h)
            vm.generateText("fail")
            val error =
                withTimeout(10_000) { vm.state.first { it is GenerationState.Error } }
                    as GenerationState.Error
            assertFalse(error.retryable)
            assertEquals("No clear object found.", error.message)
        }
    }

    @Test
    fun `discarding preview returns to idle without creating or deleting a task`() = runBlocking {
        ClientHarness().use { h ->
            h.server.enqueue(response(body = taskResponse(status = "PENDING"), code = 202))
            h.server.enqueue(response(taskResponse(
                status = "SUCCEEDED",
                glb = h.server.url("/preview.glb").toString(),
            )))
            h.server.enqueue(response("glTFpreview"))
            val vm = viewModel(h)
            vm.generateText("a chair")
            withTimeout(10_000) { vm.state.first { it is GenerationState.PreviewReady } }
            vm.discard()
            vm.retry()
            vm.addTextures()
            assertEquals(GenerationState.Idle, vm.state.value)
            assertEquals(3, h.server.requestCount)
        }
    }

    @Test
    fun `lost preview create response cannot be resumed or automatically recreated`() = runBlocking {
        ClientHarness().use { h ->
            h.server.enqueue(response(body = "{}", code = 503))
            val vm = viewModel(h)
            vm.generateText("a chair")
            val error = withTimeout(10_000) {
                vm.state.first { it is GenerationState.Error }
            } as GenerationState.Error
            assertFalse(error.retryable)
            vm.retry()
            assertEquals(1, h.server.requestCount)
        }
    }

    @Test
    fun `lost texture create response cannot be resumed or automatically recreated`() = runBlocking {
        ClientHarness().use { h ->
            h.server.enqueue(response(body = taskResponse(status = "PENDING"), code = 202))
            h.server.enqueue(response(taskResponse(
                status = "SUCCEEDED",
                glb = h.server.url("/preview.glb").toString(),
            )))
            h.server.enqueue(response("glTFpreview"))
            h.server.enqueue(response(body = "{}", code = 503))
            val vm = viewModel(h)
            vm.generateText("a chair")
            withTimeout(10_000) { vm.state.first { it is GenerationState.PreviewReady } }
            vm.addTextures()
            val error = withTimeout(10_000) {
                vm.state.first { it is GenerationState.Error }
            } as GenerationState.Error
            assertFalse(error.retryable)
            assertEquals("glTFpreview", error.previewFile?.readText())
            vm.retry()
            vm.addTextures()
            assertEquals(4, h.server.requestCount)
        }
    }

    @Test
    fun `402 while creating textures preserves the paid preview for an explicit retry`() = runBlocking {
        checkTextureRecovery(createCode = 402)
    }

    @Test
    fun `429 pending task limit preserves the paid preview for an explicit retry`() = runBlocking {
        checkTextureRecovery(createCode = 429)
    }

    @Test
    fun `400 while creating textures preserves the paid preview for an explicit retry`() = runBlocking {
        checkTextureRecovery(createCode = 400)
    }

    @Test
    fun `401 while creating textures preserves the paid preview for an explicit retry`() = runBlocking {
        checkTextureRecovery(createCode = 401)
    }

    @Test
    fun `FAILED retexture preserves the paid preview for an explicit retry`() = runBlocking {
        checkTextureRecovery(finalStatus = "FAILED")
    }

    @Test
    fun `CANCELED retexture preserves the paid preview for an explicit retry`() = runBlocking {
        checkTextureRecovery(finalStatus = "CANCELED")
    }

    @Test
    fun `FAILED retexture after resuming preserves the paid preview`() = runBlocking {
        checkTextureRecovery(finalStatus = "FAILED", resumeRead = true)
    }

    private suspend fun checkTextureRecovery(
        createCode: Int? = null,
        finalStatus: String = "FAILED",
        resumeRead: Boolean = false,
    ) {
        ClientHarness().use { h ->
            h.server.enqueue(response(body = taskResponse(status = "PENDING", id = "preview"), code = 202))
            h.server.enqueue(response(body = taskResponse(
                status = "SUCCEEDED",
                id = "preview",
                glb = h.server.url("/preview.glb").toString(),
            )))
            h.server.enqueue(response(body = "glTFpreview"))
            if (createCode != null) {
                val code = when (createCode) {
                    401 -> "api_key_invalid"
                    402 -> "insufficient_credits"
                    429 -> "pending_task_limit_reached"
                    else -> "input_task_expired"
                }
                h.server.enqueue(response(
                    body = """{"code":"$code","message":"Texture rejected."}""",
                    code = createCode,
                ))
            } else {
                h.server.enqueue(response(
                    body = taskResponse(status = "PENDING", id = "refine"),
                    code = 202,
                ))
                if (resumeRead) repeat(4) { h.server.enqueue(response(body = "{}", code = 503)) }
                h.server.enqueue(response(body = taskResponse(status = finalStatus, id = "refine")))
            }
            val vm = viewModel(h = h)
            vm.generateText(prompt = "a chair")
            val preview = withTimeout(timeMillis = 10_000) {
                vm.state.first { it is GenerationState.PreviewReady }
            } as GenerationState.PreviewReady
            vm.addTextures()
            if (resumeRead) {
                val error = withTimeout(timeMillis = 10_000) {
                    vm.state.first { it is GenerationState.Error }
                } as GenerationState.Error
                assertTrue(error.retryable)
                vm.retry()
            }
            val recovered = withTimeout(timeMillis = 10_000) {
                vm.state.first { it is GenerationState.PreviewReady && it.error != null }
            } as GenerationState.PreviewReady
            assertEquals(preview.previewFile, recovered.previewFile)
            assertEquals("glTFpreview", recovered.previewFile.readText())
            assertEquals(preview.previewId, recovered.previewId)
            assertEquals(preview.texturePrompt, recovered.texturePrompt)
            val expectedMessage = when (createCode) {
                402 -> "Check your Meshy credits, monthly limit and paid plan."
                429 -> "Too many tasks are queued. Wait for one to finish."
                400 -> "Texture rejected."
                401 -> "Authentication failed. Check the proxy's key and app token."
                else -> if (finalStatus == "CANCELED") "Task was canceled." else "No clear object found."
            }
            assertEquals(expectedMessage, recovered.error)
            val countBeforeRetry = h.server.requestCount
            vm.retry()
            assertEquals(recovered, vm.state.value)
            assertEquals(countBeforeRetry, h.server.requestCount)

            // Only another explicit Add textures action spends credits; geometry is never recreated.
            h.server.enqueue(response(
                body = taskResponse(status = "PENDING", id = "refine-retry"),
                code = 202,
            ))
            h.server.enqueue(response(body = taskResponse(
                status = "SUCCEEDED",
                id = "refine-retry",
                glb = h.server.url("/refine.glb").toString(),
            )))
            h.server.enqueue(response(body = "glTFtextured"))
            vm.addTextures()
            withTimeout(timeMillis = 10_000) { vm.state.first { it is GenerationState.Ready } }
            val requests = List(h.server.requestCount) { h.server.takeRequest() }
            assertEquals(1, requests.count { it.target == "/openapi/v2/text-to-3d" })
            val creates = requests.filter { it.target == "/openapi/v2/retexture" }
            assertEquals(2, creates.size)
            creates.forEach { request ->
                assertEquals(
                    "preview",
                    meshyJson.parseToJsonElement(request.body!!.utf8())
                        .jsonObject.getValue("input_task_id").jsonPrimitive.content,
                )
            }
        }
    }

    @Test
    fun `stop waiting deletes the last known pending task`() = runBlocking {
        checkStopWaiting(status = "PENDING")
    }

    @Test
    fun `stop waiting only stops polling once the task is in progress`() = runBlocking {
        checkStopWaiting(status = "IN_PROGRESS")
    }

    @Test
    fun `stop waiting ignores and logs deletion errors including a raced 409`() = runBlocking {
        for (code in listOf(409, 503)) checkStopWaiting(status = "PENDING", deleteCode = code)
    }

    @Test
    fun `resuming preserves in-progress status until a newer read arrives`() = runBlocking {
        ClientHarness().use { h ->
            h.server.enqueue(response(body = taskResponse(status = "PENDING"), code = 202))
            h.server.enqueue(response(taskResponse(status = "IN_PROGRESS")))
            h.server.enqueue(response(body = """{"code":"rate_limit_exceeded"}""", code = 429))
            val paused = CompletableDeferred<Unit>()
            var waits = 0
            val vm = GenerationViewModel(
                client = MeshyClient(
                    baseUrl = h.server.url("/").toString(),
                    pollDelay = {
                        waits += 1
                        if (waits == 3) {
                            paused.complete(Unit)
                            awaitCancellation()
                        }
                    },
                ),
                cacheDir = h.dir,
            )
            store.put("generation", vm)
            vm.generateText("a chair")
            val error = withTimeout(10_000) {
                vm.state.first { it is GenerationState.Error }
            } as GenerationState.Error
            assertTrue(error.retryable)
            vm.retry()
            withTimeout(10_000) { paused.await() }
            assertEquals(45, (vm.state.value as GenerationState.Generating).progress)
            vm.cancel()
            assertEquals(GenerationState.Idle, vm.state.value)
            repeat(3) { h.server.takeRequest() }
            assertEquals(null, h.server.takeRequest(200, TimeUnit.MILLISECONDS))
            assertEquals(3, h.server.requestCount)
        }
    }

    private suspend fun checkStopWaiting(status: String, deleteCode: Int = 200) {
        ClientHarness().use { h ->
            val paused = CompletableDeferred<Unit>()
            val logged = CompletableDeferred<LogRecord>()
            val logger = Logger.getLogger(GenerationViewModel::class.java.name)
            val handler = object : Handler() {
                override fun publish(record: LogRecord) { logged.complete(record) }
                override fun flush() = Unit
                override fun close() = Unit
            }
            logger.addHandler(handler)
            try {
                h.server.enqueue(response(body = taskResponse(status = "PENDING"), code = 202))
                h.server.enqueue(response(taskResponse(status = status)))
                if (status == "PENDING") {
                    h.server.enqueue(response(body = "{}", code = deleteCode))
                }
                var waits = 0
                val vm = GenerationViewModel(
                    client = MeshyClient(
                        baseUrl = h.server.url("/").toString(),
                        pollDelay = {
                            waits += 1
                            if (waits == 2) {
                                paused.complete(Unit)
                                awaitCancellation()
                            }
                        },
                    ),
                    cacheDir = h.dir,
                )
                store.put("generation", vm)
                vm.generateText("a chair")
                withTimeout(10_000) { paused.await() }
                vm.cancel()
                assertEquals(GenerationState.Idle, vm.state.value)
                assertEquals("POST", h.server.takeRequest().method)
                assertEquals("GET", h.server.takeRequest().method)
                if (status == "PENDING") {
                    val request = h.server.takeRequest(5, TimeUnit.SECONDS)!!
                    assertEquals("DELETE", request.method)
                    assertEquals("/openapi/v2/tasks/task-123", request.target)
                    if (deleteCode != 200) {
                        val record = withTimeout(10_000) { logged.await() }
                        assertTrue(record.message.contains("polling has stopped"))
                        assertTrue(record.thrown != null)
                    }
                } else {
                    assertEquals(null, h.server.takeRequest(200, TimeUnit.MILLISECONDS))
                }
                vm.retry()
                assertEquals(GenerationState.Idle, vm.state.value)
                assertEquals(if (status == "PENDING") 3 else 2, h.server.requestCount)
            } finally {
                logger.removeHandler(handler)
            }
        }
    }
}
