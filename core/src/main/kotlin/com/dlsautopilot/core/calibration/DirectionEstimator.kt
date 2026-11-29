package com.dlsautopilot.core.calibration

import com.dlsautopilot.core.model.Vec2
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Estimates the rotation between the on-screen joystick and the minimap (pitch) frame from
 * observations: while we hold the ball, the ball's displacement on the minimap follows the joystick.
 *
 * The main DLS camera is not guaranteed to show the attack direction as "screen up" (the camera and the
 * attacking side can change, e.g. at half-time), so the agent must not assume it. Model:
 * pitchDisplacement ~ R(angle) * joystickVector. The least-squares angle for a pure rotation is
 * atan2(sum cross(m, d), sum dot(m, d)). Evidence decays exponentially so a change at half-time is
 * picked up. Until enough consistent evidence exists, [angleRad] stays at the configured prior
 * (0 = joystick up moves towards the opponent goal) and [confident] is false.
 */
class DirectionEstimator(
    private val priorRad: Float = 0f,
    private val decay: Float = 0.97f,
    private val minSamples: Float = 15f,
    private val minCoherence: Float = 0.6f,
    /** Snap to multiples of 90 degrees when within this many degrees (camera views are axis-aligned). */
    private val snapDeg: Float = 20f,
) {
    private var sCross = 0f
    private var sDot = 0f
    private var sNorm = 0f
    private var n = 0f

    var angleRad: Float = priorRad
        private set
    var confident: Boolean = false
        private set

    /** Mean resultant length in [0,1]: 1 = all samples agree on one rotation. */
    var coherence: Float = 0f
        private set
    val samples: Float get() = n

    fun reset() {
        sCross = 0f; sDot = 0f; sNorm = 0f; n = 0f
        angleRad = priorRad; confident = false; coherence = 0f
    }

    /**
     * [joystick]: the joystick vector that was applied (x right, y up, length <= 1).
     * [ballDelta]: the observed ball displacement in pitch coordinates over the same interval.
     * Only call while our team reliably had the ball for the whole interval.
     */
    fun addSample(joystick: Vec2, ballDelta: Vec2) {
        val ml = joystick.length()
        val dl = ballDelta.length()
        if (ml < 0.5f || dl < 0.01f || dl > 0.25f) return // too small to be informative, or a pass/shot/jump
        val m = joystick * (1f / ml)
        val d = ballDelta * (1f / dl)
        sCross = sCross * decay + (m.x * d.y - m.y * d.x)
        sDot = sDot * decay + (m.x * d.x + m.y * d.y)
        sNorm = sNorm * decay + 1f
        n = n * decay + 1f
        coherence = if (sNorm > 0f) sqrt(sCross * sCross + sDot * sDot) / sNorm else 0f
        if (n >= minSamples && coherence >= minCoherence) {
            var a = atan2(sCross, sDot)
            val quarter = (PI / 2).toFloat()
            val k = (a / quarter).roundToInt()
            if (kotlin.math.abs(a - k * quarter) * 180f / PI.toFloat() <= snapDeg) a = k * quarter
            angleRad = a
            confident = true
        }
    }

    /** Joystick vector (x right, y up) that moves the player in pitch direction [pitchDir]. */
    fun pitchToJoystick(pitchDir: Vec2): Vec2 = pitchDir.rotated(-angleRad)

    fun angleDeg(): Float = angleRad * 180f / PI.toFloat()
}
