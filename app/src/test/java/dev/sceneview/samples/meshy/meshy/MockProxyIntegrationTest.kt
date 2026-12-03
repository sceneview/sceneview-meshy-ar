package dev.sceneview.samples.meshy.meshy

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/** Opt in only against wrangler dev --var MOCK:1. These requests must never spend credits. */
class MockProxyIntegrationTest {
    private lateinit var client: MeshyClient
    private val dir = Files.createTempDirectory("meshy-integration").toFile()
    @Before fun setUp() {
        val url = System.getProperty("MESHY_PROXY_URL") ?: System.getenv("MESHY_PROXY_URL")
        assumeTrue("Set MESHY_PROXY_URL to a running mock proxy", !url.isNullOrBlank())
        // Check the mock-only asset before any billable POST, even if a real URL was supplied.
        val mockAsset = OkHttpClient().newCall(Request.Builder().url(url!!.trimEnd('/') + "/mock/model.glb").build()).execute().use {
            it.isSuccessful && it.body.source().readUtf8(4) == "glTF"
        }
        assumeTrue("Integration tests require a proxy in mock mode", mockAsset)
        client = MeshyClient(url, System.getenv("MESHY_APP_TOKEN").orEmpty())
    }
    @After fun tearDown() { dir.deleteRecursively() }

    @Test fun `text preview then PBR refine downloads both GLBs`() = runBlocking {
        val preview = client.createTextPreview("a wooden chair")
        assertTrue("Only run integration tests against mock mode", preview.id.startsWith("mock-"))
        val mesh = client.awaitTask(preview.id).last()
        assertTrue(client.downloadGlb(mesh, dir).length() > 12)
        val refine = client.createRefine(preview.id, "oiled walnut")
        val textured = client.awaitTask(refine.id).last()
        assertEquals(TaskStatus.SUCCEEDED, textured.status)
        assertTrue(client.downloadGlb(textured, dir).length() > 12)
    }
    @Test fun `image generates and downloads GLB`() = runBlocking {
        val jpeg = ByteArrayOutputStream().use { out ->
            ImageIO.write(BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB), "jpg", out)
            out.toByteArray()
        }
        val created = client.createImageTo3d(jpegDataUri(jpeg))
        assertTrue(created.id.startsWith("mock-"))
        assertTrue(client.downloadGlb(client.awaitTask(created.id).last(), dir).length() > 12)
    }
    @Test fun `fail prompt reaches task failure`() = runBlocking {
        val created = client.createTextPreview("fail")
        assertTrue(created.id.startsWith("mock-"))
        val error = expectFailure<MeshyException.TaskFailed> { client.awaitTask(created.id).last() }
        assertEquals("invalid_input", error.taskError.type)
    }
}
