package dev.sceneview.samples.meshy.meshy

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import androidx.core.graphics.scale
import android.net.Uri
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt
import okio.ByteString.Companion.toByteString

/** Pure sizing and encoding helpers are also usable by JVM tests. */
fun photoSize(width: Int, height: Int): Pair<Int, Int> {
    require(width > 0 && height > 0) { "Cannot read this photo." }
    val ratio = minOf(1.0, 1024.0 / max(width, height))
    return (width * ratio).roundToInt().coerceAtLeast(1) to
        (height * ratio).roundToInt().coerceAtLeast(1)
}

fun jpegDataUri(jpeg: ByteArray): String {
    require(jpeg.isNotEmpty() && jpeg.size < 10 * 1024 * 1024) { "Photo is too large." }
    return "data:image/jpeg;base64," + jpeg.toByteString().base64()
}

/** Decode at bounded resolution, honor EXIF orientation, then send a JPEG at quality 85. */
fun preparePhoto(resolver: ContentResolver, uri: Uri): String {
    fun open() = requireNotNull(resolver.openInputStream(uri)) { "Cannot open this photo." }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    open().use { BitmapFactory.decodeStream(it, null, bounds) }
    photoSize(bounds.outWidth, bounds.outHeight) // Validate before allocating a bitmap.
    val orientation = open().use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
    val options = BitmapFactory.Options().apply {
        inSampleSize = 1
        while (max(bounds.outWidth, bounds.outHeight) / inSampleSize > 2048) inSampleSize *= 2
    }
    var bitmap = open().use { requireNotNull(BitmapFactory.decodeStream(it, null, options)) { "Cannot decode this photo." } }
    fun replace(next: Bitmap) { if (next !== bitmap) { bitmap.recycle(); bitmap = next } }
    try {
        val matrix = Matrix().apply {
            when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
                ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(-90f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(-90f)
            }
        }
        replace(Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true))
        val (width, height) = photoSize(bitmap.width, bitmap.height)
        require(minOf(width, height) >= 32) { "Use a photo with at least 32 pixels on each side after resizing." }
        replace(bitmap.scale(width, height))
        return ByteArrayOutputStream().use { output ->
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, output)) { "Cannot encode this photo." }
            jpegDataUri(output.toByteArray())
        }
    } finally { bitmap.recycle() }
}
