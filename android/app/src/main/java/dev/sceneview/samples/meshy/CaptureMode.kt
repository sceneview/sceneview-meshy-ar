package dev.sceneview.samples.meshy

import android.app.Activity
import android.content.Context
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Debug captures only: hides the status and navigation bars, so a screen recording shows the app
 * and nothing else. A swipe from an edge still brings the bars back for a moment.
 */
internal fun Activity.hideSystemBarsForCapture() {
    WindowCompat.getInsetsController(window, window.decorView).apply {
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        hide(WindowInsetsCompat.Type.systemBars())
    }
}

/**
 * The ARCore recording of a real room that debug builds carry as `bench/room.mp4` (CI fetches it;
 * see ArBenchActivity), copied to a file because ARCore replays from a path. Null when the APK has
 * no recording, as in release builds.
 */
internal suspend fun extractReplayRoom(context: Context): File? = withContext(Dispatchers.IO) {
    val target = File(context.getExternalFilesDir("bench"), "room.mp4")
    try {
        context.assets.open("bench/room.mp4").use { input ->
            if (!target.exists()) target.outputStream().use { input.copyTo(it) }
        }
        target
    } catch (missing: FileNotFoundException) {
        null
    }
}
