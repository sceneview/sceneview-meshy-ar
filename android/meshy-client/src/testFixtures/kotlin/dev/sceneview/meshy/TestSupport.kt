package dev.sceneview.meshy

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestCoroutineScheduler
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.fail

fun fixture(name: String): String =
    checkNotNull(ClientHarness::class.java.getResource("/fixtures/$name.json")).readText()

fun response(body: String, code: Int = 200, retry: String? = null): MockResponse =
    MockResponse.Builder()
        .code(code)
        .body(body)
        .apply { retry?.let { addHeader("Retry-After", it) } }
        .build()

fun taskResponse(status: String, id: String = "task-123", glb: String? = null): String =
    fixture(status.lowercase()).replace("task-123", id).let { body ->
        if (glb == null) body else body.replace("http://localhost/model.glb", glb)
    }

@OptIn(ExperimentalCoroutinesApi::class)
class ClientHarness : AutoCloseable {
    val server = MockWebServer().apply { start() }
    val time = TestCoroutineScheduler()
    val delays = mutableListOf<Long>()
    val dir: File = Files.createTempDirectory("meshy-test").toFile()

    fun client(timeout: Long = TASK_TIMEOUT_MILLIS) =
        MeshyClient(
            baseUrl = server.url("/").toString(),
            headers = mapOf("X-App-Token" to "test-app-token"),
            pollDelay = {
                delays += it
                time.advanceTimeBy(it)
                time.runCurrent()
            },
            clockMillis = { time.currentTime },
            timeoutMillis = timeout,
        )

    override fun close() {
        server.close()
        dir.deleteRecursively()
    }
}

suspend inline fun <reified T : Throwable> expectFailure(noinline action: suspend () -> Unit): T {
    try {
        action()
    } catch (error: Throwable) {
        if (error is T) return error
        throw AssertionError("Expected ${T::class.java.simpleName}, got $error", error)
    }
    fail("Expected ${T::class.java.simpleName}")
    error("unreachable")
}
