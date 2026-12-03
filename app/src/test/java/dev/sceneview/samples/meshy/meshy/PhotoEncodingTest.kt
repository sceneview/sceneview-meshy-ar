package dev.sceneview.samples.meshy.meshy

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import okio.ByteString.Companion.decodeBase64

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class PhotoEncodingTest {
    @Test fun `picked large photo becomes a bounded JPEG data URI`() {
        val context = RuntimeEnvironment.getApplication()
        val photo = File(context.cacheDir, "picked.png")
        val bitmap = Bitmap.createBitmap(2400, 1200, Bitmap.Config.ARGB_8888)
        photo.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        val dataUri = preparePhoto(context.contentResolver, Uri.fromFile(photo))
        val bytes = dataUri.substringAfter(',').decodeBase64()!!.toByteArray()
        assertEquals(0xff.toByte(), bytes[0]); assertEquals(0xd8.toByte(), bytes[1])
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        assertEquals(1024, decoded.width); assertEquals(512, decoded.height)
        assertTrue(bytes.size < 1024 * 1024)
        decoded.recycle(); photo.delete()
    }
}
