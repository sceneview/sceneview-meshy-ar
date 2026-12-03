package dev.sceneview.samples.meshy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class BenchModelTest {
    @Test
    fun `missing model uses the original chair`() {
        assertEquals("bench/model.glb", benchModelPath(model = null))
    }

    @Test
    fun `both bench chairs can be selected`() {
        for (path in listOf("bench/model.glb", "bench/model-centered.glb")) {
            assertEquals(path, benchModelPath(model = path))
        }
    }

    @Test
    fun `model rejects traversal external URLs and other assets`() {
        for (path in listOf(
            "", "model.glb", "bench/../model.glb", "bench/nested/../../model.glb",
            "/bench/model.glb", "https://example.com/model.glb", "bench/room.mp4",
            "bench/model.glb?query", "bench/model.glb\n", "bench/..glb",
        )) {
            assertThrows(IllegalArgumentException::class.java) { benchModelPath(model = path) }
        }
    }
}
