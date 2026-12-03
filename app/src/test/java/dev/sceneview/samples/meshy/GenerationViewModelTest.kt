package dev.sceneview.samples.meshy

import androidx.lifecycle.ViewModelStore
import dev.sceneview.samples.meshy.meshy.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GenerationViewModelTest {
    private val store = ViewModelStore()
    @Before fun setUp() { Dispatchers.setMain(UnconfinedTestDispatcher()) }
    @After fun tearDown() { store.clear(); Dispatchers.resetMain() }
    private fun viewModel(h: ClientHarness) = GenerationViewModel(h.client(), h.dir).also { store.put("generation", it) }

    @Test fun `text shows preview while refining then swaps to textured GLB`() = runBlocking {
        ClientHarness().use { h ->
            h.server.enqueue(response(taskResponse("PENDING", "preview"), 202, "1"))
            h.server.enqueue(response(taskResponse("IN_PROGRESS", "preview"), retry = "1"))
            h.server.enqueue(response(taskResponse("SUCCEEDED", "preview", h.server.url("/preview.glb").toString())))
            h.server.enqueue(response("glTFpreview"))
            h.server.enqueue(response(taskResponse("PENDING", "refine"), 202, "1"))
            h.server.enqueue(response(taskResponse("SUCCEEDED", "refine", h.server.url("/refine.glb").toString())))
            h.server.enqueue(response("glTFtextured"))
            val vm = viewModel(h)
            val states = mutableListOf<GenerationState>()
            val collect = launch(Dispatchers.Unconfined) { vm.state.collect { states += it } }
            vm.generateText("a wooden chair")
            val ready = withTimeout(10_000) { vm.state.first { it is GenerationState.Ready } } as GenerationState.Ready
            collect.cancelAndJoin()
            assertEquals(GenerationState.Idle, states.first())
            assertTrue(states.contains(GenerationState.Submitting))
            val generating = states.filterIsInstance<GenerationState.Generating>()
            assertEquals(listOf(GenerationStage.Preview, GenerationStage.Refine), generating.map { it.stage }.distinct())
            assertTrue(generating.filter { it.stage == GenerationStage.Refine }.all { it.previewFile?.readText() == "glTFpreview" })
            assertTrue(generating.any { it.thumbnailUrl != null })
            assertEquals("refine.glb", ready.glbFile.name)
            assertEquals("glTFtextured", ready.glbFile.readText())
            vm.reportHeight(ready.glbFile, 1.2f)
            assertEquals(1.2f, (vm.state.value as GenerationState.Ready).heightMeters)
        }
    }
    @Test fun `image flow goes directly from submission to image generation and ready`() = runBlocking {
        ClientHarness().use { h ->
            h.server.enqueue(response(taskResponse("PENDING", "image"), 202, "1"))
            h.server.enqueue(response(taskResponse("SUCCEEDED", "image", h.server.url("/image.glb").toString())))
            h.server.enqueue(response("glTFimage"))
            val vm = viewModel(h)
            val states = mutableListOf<GenerationState>()
            val collect = launch(Dispatchers.Unconfined) { vm.state.collect { states += it } }
            vm.generateImage { "data:image/jpeg;base64,AQID" }
            withTimeout(10_000) { vm.state.first { it is GenerationState.Ready } }
            collect.cancelAndJoin()
            assertTrue(states.contains(GenerationState.Submitting))
            assertEquals(listOf(GenerationStage.Image), states.filterIsInstance<GenerationState.Generating>().map { it.stage }.distinct())
            assertEquals("/openapi/v2/image-to-3d", h.server.takeRequest(2, TimeUnit.SECONDS)!!.target)
            assertEquals("glTFimage", (vm.state.value as GenerationState.Ready).glbFile.readText())
        }
    }
    @Test fun `resume after read failure keeps task ID and does not create another paid task`() = runBlocking {
        ClientHarness().use { h ->
            h.server.enqueue(response(taskResponse("PENDING", "image"), 202, "1"))
            repeat(4) { h.server.enqueue(response("{}", 503)) }
            val vm = viewModel(h)
            vm.generateImage { "data:image/jpeg;base64,AQID" }
            val error = withTimeout(10_000) { vm.state.first { it is GenerationState.Error } } as GenerationState.Error
            assertTrue(error.retryable)
            h.server.enqueue(response(taskResponse("SUCCEEDED", "image", h.server.url("/image.glb").toString())))
            h.server.enqueue(response("glTFresumed"))
            vm.retry()
            withTimeout(10_000) { vm.state.first { it is GenerationState.Ready } }
            val requests = List(h.server.requestCount) { h.server.takeRequest() }
            assertEquals(1, requests.count { it.method == "POST" })
            assertEquals(5, requests.count { it.target == "/openapi/v2/tasks/image" })
        }
    }
    @Test fun `task input errors are actionable without a retry button`() = runBlocking {
        ClientHarness().use { h ->
            h.server.enqueue(response(fixture("pending"), 202, "0"))
            h.server.enqueue(response(fixture("failed")))
            val vm = viewModel(h)
            vm.generateText("fail")
            val error = withTimeout(10_000) { vm.state.first { it is GenerationState.Error } } as GenerationState.Error
            assertFalse(error.retryable)
            assertEquals("No clear object found.", error.message)
        }
    }
    @Test fun `cancellation returns to idle without submitting an image`() = runBlocking {
        ClientHarness().use { h ->
            val vm = viewModel(h)
            vm.generateImage { awaitCancellation() }
            assertEquals(GenerationState.Submitting, vm.state.value)
            vm.cancel()
            assertEquals(GenerationState.Idle, vm.state.value)
            assertEquals(0, h.server.requestCount)
        }
    }
}
