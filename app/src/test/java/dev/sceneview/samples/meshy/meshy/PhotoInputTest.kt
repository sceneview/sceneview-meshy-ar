package dev.sceneview.samples.meshy.meshy

import org.junit.Assert.*
import org.junit.Test

class PhotoInputTest {
    @Test fun `long side is limited to 1024 and aspect ratio is preserved`() {
        assertEquals(1024 to 512, photoSize(4096, 2048))
        assertEquals(512 to 1024, photoSize(1500, 3000))
    }
    @Test fun `small photos are never upscaled`() { assertEquals(320 to 240, photoSize(320, 240)) }
    @Test fun `zero and negative dimensions are rejected`() {
        assertThrows(IllegalArgumentException::class.java) { photoSize(0, 200) }
        assertThrows(IllegalArgumentException::class.java) { photoSize(100, -1) }
    }
    @Test fun `data URI uses JPEG and unwrapped base64`() {
        assertEquals("data:image/jpeg;base64,AQID", jpegDataUri(byteArrayOf(1, 2, 3)))
        assertFalse(jpegDataUri(ByteArray(200)).contains('\n'))
    }
    @Test fun `empty and oversized encoded photos are rejected`() {
        assertThrows(IllegalArgumentException::class.java) { jpegDataUri(byteArrayOf()) }
        assertThrows(IllegalArgumentException::class.java) { jpegDataUri(ByteArray(10 * 1024 * 1024)) }
    }
}
