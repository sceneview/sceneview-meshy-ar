package dev.sceneview.samples.meshy.character

import org.junit.Assert.*
import org.junit.Test

class CharacterMotionTest {
    private fun character() = CharacterMotion(Gait(.8f, 1f), Gait(2.4f, .8f))

    @Test fun `turns before translation and walks to the exact target`() {
        val c = character()
        c.moveTo(FloorPoint(1f, 0f))
        c.tick(.1f)
        assertEquals(FloorPoint(0f,0f), c.position)
        assertEquals(24f, c.headingDegrees, .001f)
        repeat(100) { c.tick(.05f) }
        assertEquals(FloorPoint(1f,0f), c.position)
        assertEquals(CharacterPhase.Idle, c.phase)
        assertNull(c.target)
    }
    @Test fun `translation uses measured stride and the playback rate`() {
        val c = character()
        c.moveTo(FloorPoint(0f, 2f)); c.tick(.01f)
        c.tick(.5f)
        assertEquals(.4f, c.position.z, .0001f)
        assertEquals(1f, c.playbackRate, 0f)
    }
    @Test fun `far targets run but short targets walk`() {
        val c = character()
        c.moveTo(FloorPoint(0f, 2.5f)); c.tick(.1f)
        assertEquals(CharacterPhase.Walking, c.phase)
        c.moveTo(FloorPoint(0f, 2.51f)); c.tick(.1f)
        assertEquals(CharacterPhase.Running, c.phase)
        c.tick(.5f)
        assertEquals(1.5f, c.position.z, .001f)
    }
    @Test fun `action interrupts movement once and returns to idle without moving`() {
        val c = character()
        c.moveTo(FloorPoint(0f, 2f)); c.tick(.1f); c.tick(.4f)
        val position = c.position
        c.playAction("Big_Wave_Hello", 2f)
        c.tick(1f)
        assertEquals(CharacterPhase.Action, c.phase)
        c.tick(1f)
        assertEquals(CharacterPhase.Idle, c.phase)
        assertEquals(position, c.position)
    }
    @Test fun `retargeting an action turns on the shortest arc`() {
        val c = character()
        c.moveTo(FloorPoint(-.01f,-1f)); c.tick(1f)
        val heading = c.headingDegrees
        c.playAction("Dance", 10f)
        c.moveTo(FloorPoint(.01f,-1f)); c.tick(.01f)
        assertTrue(kotlin.math.abs(c.headingDegrees - heading) < 3f)
        assertNull(c.action)
    }
    @Test fun `arrival never overshoots even on a slow frame`() {
        val c = character(); c.moveTo(FloorPoint(0f,.1f)); c.tick(.1f); c.tick(20f)
        assertEquals(FloorPoint(0f,.1f),c.position)
        assertEquals(CharacterPhase.Idle,c.phase)
        c.moveTo(FloorPoint(Float.NaN, 0f)); c.tick(Float.POSITIVE_INFINITY)
        assertEquals(CharacterPhase.Idle,c.phase)
    }
}
