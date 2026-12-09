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

    @Test fun `arrives before gently facing the camera and keeps the exact floor point`() {
        val c = character()
        val target = FloorPoint(0f, .1f)
        val camera = FloorPoint(1f, .1f)
        c.moveTo(target); c.tick(.1f, camera); c.tick(1f, camera)
        assertEquals(target, c.position)
        assertNull(c.target) // The destination ring disappears as soon as the feet arrive.
        assertEquals(CharacterPhase.FacingCamera, c.phase)
        c.tick(.1f, camera)
        assertEquals(12f, c.headingDegrees, .001f)
        assertEquals(target, c.position)
        repeat(20) { c.tick(.05f, camera) }
        assertEquals(90f, c.headingDegrees, .001f)
        assertEquals(CharacterPhase.Idle, c.phase)
    }

    @Test fun `faces the camera before playing an action without consuming its duration`() {
        val c = character()
        c.playAction("Big_Wave_Hello", 2f, FloorPoint(-1f, 0f))
        assertEquals(CharacterPhase.FacingCamera, c.phase)
        repeat(10) { c.tick(.1f) }
        assertEquals(-90f, c.headingDegrees, .001f)
        assertEquals(CharacterPhase.Action, c.phase)
        c.tick(1f)
        assertEquals(CharacterPhase.Action, c.phase)
        c.tick(1f)
        assertEquals(CharacterPhase.Idle, c.phase)
        assertEquals(FloorPoint(0f, 0f), c.position)
    }

    @Test fun `new floor taps and reset interrupt a pending camera-facing action`() {
        val c = character()
        c.playAction("Hip_Hop_Dance", 5f, FloorPoint(0f, -1f))
        c.tick(.1f)
        val heading = c.headingDegrees
        c.moveTo(FloorPoint(.01f, -1f)); c.tick(.01f)
        assertTrue(kotlin.math.abs(c.headingDegrees - heading) <= 2.4f)
        assertNull(c.action)
        c.reset(); c.tick(5f)
        assertEquals(CharacterPhase.Idle, c.phase)
        assertEquals(0f, c.headingDegrees, 0f)
        assertEquals(FloorPoint(0f, 0f), c.position)
        assertNull(c.target)
    }

    @Test fun `arrival facing snapshots the camera so a moving camera cannot prolong it`() {
        val c = character()
        c.moveTo(FloorPoint(0f, .1f)); c.tick(.1f); c.tick(1f, FloorPoint(1f, .1f))
        c.tick(0f, FloorPoint(-1f, .1f))
        assertEquals(0f, c.headingDegrees, 0f)
        repeat(10) { c.tick(.1f, FloorPoint(-1f, .1f)) }
        assertEquals(CharacterPhase.Idle, c.phase)
        assertEquals(90f, c.headingDegrees, .001f)
    }
}
