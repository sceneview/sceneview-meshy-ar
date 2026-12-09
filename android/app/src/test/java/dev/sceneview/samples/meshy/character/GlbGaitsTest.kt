package dev.sceneview.samples.meshy.character

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class GlbGaitsTest {
    @Test fun `licensed Fox measures meters and keeps the animation set`() {
        val source = File("src/debug/assets/bench/character.glb")
        val output = File.createTempFile("fox-in-place", ".glb")
        try {
            val prepared = GlbGaits.prepare(source, output)
            assertEquals(listOf("Idle", "Walking", "Running", "Big_Wave_Hello", "Arm_Circle_Shuffle"), prepared.clips.map { it.name })
            val walk = prepared.clips.first { it.name == "Walking" }.gait!!
            val run = prepared.clips.first { it.name == "Running" }.gait!!
            assertTrue("walking speed should be in meters, not centimeters", walk.metersPerSecond in .1f..3f)
            assertTrue("running should be faster", run.metersPerSecond > walk.metersPerSecond)
            val bytes = output.readBytes()
            assertEquals(bytes.size, ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(8))
            val again = GlbGaits.prepare(output, File.createTempFile("fox-second", ".glb").apply { deleteOnExit() })
            assertEquals(walk.metersPerSecond, again.clips.first { it.name == "Walking" }.gait!!.metersPerSecond, .001f)
        } finally { output.delete() }
    }

    @Test fun `Meshy in-place clips still measure a ground speed`() {
        // Real Meshy API output (rig 0.35 m + library clips): every clip is in place, no root travel.
        val source = File("src/debug/assets/bench/astronaut-character.glb")
        val output = File.createTempFile("astronaut", ".glb")
        try {
            val prepared = GlbGaits.prepare(source, output)
            assertTrue(prepared.clips.map { it.name }.containsAll(listOf("Idle", "Walking", "Running", "Big_Wave_Hello", "Victory")))
            val walk = prepared.clips.first { it.name == "Walking" }.gait!!
            val run = prepared.clips.first { it.name == "Running" }.gait!!
            assertTrue("a 35 cm figure walks slowly, got ${walk.metersPerSecond}", walk.metersPerSecond in .03f..1.5f)
            assertTrue("running should be faster", run.metersPerSecond > walk.metersPerSecond)
        } finally { output.delete() }
    }
}
