package dev.sceneview.samples.meshy

import androidx.lifecycle.ViewModelStore
import dev.sceneview.meshy.ClientHarness
import dev.sceneview.meshy.fixture
import dev.sceneview.meshy.response
import dev.sceneview.meshy.taskResponse
import java.util.concurrent.TimeUnit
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
    fun `text shows preview while refining then swaps to textured GLB`() = runBlocking {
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
            val ready =
                withTimeout(10_000) { vm.state.first { it is GenerationState.Ready } }
                    as GenerationState.Ready
            collect.cancelAndJoin()
            assertEquals(GenerationState.Idle, states.first())
            assertTrue(states.contains(GenerationState.Submitting))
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
    fun `cancellation returns to idle while waiting for a task`() = runBlocking {
        ClientHarness().use { h ->
            h.server.enqueue(response(body = fixture("pending"), code = 202, retry = "60"))
            h.server.enqueue(
                mockwebserver3.MockResponse.Builder()
                    .body(fixture("pending"))
                    .bodyDelay(20, TimeUnit.SECONDS)
                    .build()
            )
            val vm = viewModel(h)
            vm.generateText("a chair")
            withTimeout(10_000) { vm.state.first { it is GenerationState.Generating } }
            vm.cancel()
            assertEquals(GenerationState.Idle, vm.state.value)
        }
    }
}
