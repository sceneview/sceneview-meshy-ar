package dev.sceneview.samples.meshy.character

import kotlin.math.*

/** Anchor-local meters: +Z is the glTF/Meshy forward direction. */
data class FloorPoint(val x: Float, val z: Float) {
    fun distance(other: FloorPoint) = hypot(other.x - x, other.z - z)
}

/** A measured cycle at playback speed 1. Translation and animation always use the same rate. */
data class Gait(val strideMeters: Float, val cycleSeconds: Float) {
    init { require(strideMeters.isFinite() && strideMeters > 0 && cycleSeconds.isFinite() && cycleSeconds > 0) }
    val metersPerSecond get() = strideMeters / cycleSeconds
}

enum class CharacterPhase { Idle, Turning, Walking, Running, FacingCamera, Action }

/** Pure movement/clip state machine. Tick only while the camera AND anchor track.
 * Targets stay on the original floor; the renderer never re-anchors during a walk.
 */
class CharacterMotion(val walking: Gait, val running: Gait) {
    var position = FloorPoint(0f, 0f)
        private set
    var headingDegrees = 0f
        private set
    var phase = CharacterPhase.Idle
        private set
    var target: FloorPoint? = null
        private set
    var action: String? = null
        private set
    var playbackRate = 1f
        private set
    var actionSequence = 0
        private set
    private var actionRemaining = 0f
    private var travelPhase = CharacterPhase.Walking
    private var facingPoint: FloorPoint? = null

    /** Far taps run. Retargeting interrupts actions and turns by the shortest arc. */
    fun moveTo(point: FloorPoint) {
        if (!point.x.isFinite() || !point.z.isFinite()) return
        if (position.distance(point) < 0.03f) { stop(); return }
        target = point
        facingPoint = null
        action = null
        travelPhase = if (position.distance(point) > 2.5f) CharacterPhase.Running else CharacterPhase.Walking
        phase = CharacterPhase.Turning
    }

    fun playAction(name: String, durationSeconds: Float, camera: FloorPoint? = null) {
        require(durationSeconds.isFinite() && durationSeconds > 0)
        target = null
        action = name
        actionSequence++
        actionRemaining = durationSeconds
        facingPoint = camera
        phase = if (camera != null) CharacterPhase.FacingCamera else CharacterPhase.Action
        playbackRate = 1f
    }

    fun reset() {
        stop()
        position = FloorPoint(0f, 0f)
        headingDegrees = 0f
    }

    fun stop() {
        target = null
        facingPoint = null
        action = null
        phase = CharacterPhase.Idle
        playbackRate = 1f
    }

    fun tick(seconds: Float, camera: FloorPoint? = null) {
        if (!seconds.isFinite() || seconds <= 0) return
        if (phase == CharacterPhase.FacingCamera) {
            val point = facingPoint
            if (point == null || turnToward(point, 120f * seconds)) {
                facingPoint = null
                phase = if (action == null) CharacterPhase.Idle else CharacterPhase.Action
            }
            return
        }
        if (phase == CharacterPhase.Action) {
            actionRemaining -= seconds
            if (actionRemaining <= 0) stop()
            return
        }
        val goal = target ?: return
        val desired = Math.toDegrees(atan2((goal.x - position.x).toDouble(), (goal.z - position.z).toDouble())).toFloat()
        val delta = (((desired - headingDegrees) % 360f + 540f) % 360f) - 180f
        if (phase == CharacterPhase.Turning) {
            val turn = 240f * seconds
            headingDegrees += delta.coerceIn(-turn, turn)
            if (abs(delta) > turn) return
            phase = travelPhase
            // Start the gait on the next tick, after the renderer has selected its clip.
            return
        }
        headingDegrees += delta
        val distance = position.distance(goal)
        val gait = if (phase == CharacterPhase.Running) running else walking
        // Slow the final 20 cm by changing BOTH playback speed and translation speed.
        playbackRate = (distance / 0.2f).coerceIn(0.35f, 1f)
        val step = min(distance, gait.metersPerSecond * playbackRate * seconds)
        if (distance > 0) position = FloorPoint(position.x + (goal.x - position.x) * step / distance,
            position.z + (goal.z - position.z) * step / distance)
        if (step >= distance) {
            position = goal
            stop()
            // Snapshot the camera on arrival: a moving camera must not keep us turning forever.
            if (camera != null) { facingPoint = camera; phase = CharacterPhase.FacingCamera }
        }
    }

    private fun turnToward(point: FloorPoint, maxDegrees: Float): Boolean {
        if (position.distance(point) < .01f) return true
        val desired = Math.toDegrees(atan2((point.x - position.x).toDouble(),
            (point.z - position.z).toDouble())).toFloat()
        val delta = (((desired - headingDegrees) % 360f + 540f) % 360f) - 180f
        headingDegrees += delta.coerceIn(-maxDegrees, maxDegrees)
        return abs(delta) <= maxDegrees
    }
}
