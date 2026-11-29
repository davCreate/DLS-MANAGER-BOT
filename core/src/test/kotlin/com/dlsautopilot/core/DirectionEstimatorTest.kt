package com.dlsautopilot.core

import com.dlsautopilot.core.calibration.DirectionEstimator
import com.dlsautopilot.core.model.Vec2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class DirectionEstimatorTest {
    private fun feed(e: DirectionEstimator, rotDeg: Float, n: Int, noise: Float = 0.2f) {
        val r = Math.toRadians(rotDeg.toDouble()).toFloat()
        for (i in 0 until n) {
            val a = i * 0.7f
            val m = Vec2(cos(a), sin(a))
            val d = m.rotated(r + noise * sin(i * 1.3f)) * 0.04f
            e.addSample(m, d)
        }
    }

    @Test fun priorUntilEnoughEvidence() {
        val e = DirectionEstimator()
        feed(e, 90f, 5)
        assertFalse(e.confident)
        assertEquals(0f, e.angleRad, 0f)
    }

    @Test fun detectsSideCamera() {
        val e = DirectionEstimator()
        feed(e, 90f, 40)
        assertTrue(e.confident)
        assertEquals(90f, e.angleDeg(), 0.01f) // snapped
        val j = e.pitchToJoystick(Vec2(0f, 1f)) // towards opponent goal
        assertEquals(1f, j.x, 1e-4f)            // = joystick right
        assertEquals(0f, j.y, 1e-4f)
    }

    @Test fun adaptsAfterSideSwitch() {
        val e = DirectionEstimator()
        feed(e, 90f, 40)
        feed(e, -90f, 120)
        assertEquals(-90f, e.angleDeg(), 0.01f)
    }

    @Test fun inconsistentEvidence_notConfident() {
        val e = DirectionEstimator()
        for (i in 0 until 60) e.addSample(Vec2(1f, 0f), Vec2(cos(i * 2.1f), sin(i * 2.1f)) * 0.05f)
        assertFalse(e.confident)
    }
}
