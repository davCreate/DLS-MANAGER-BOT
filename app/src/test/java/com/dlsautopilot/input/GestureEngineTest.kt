package com.dlsautopilot.input

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.Application
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class GestureEngineTest {
    private class Sent(val g: GestureDescription, val cb: AccessibilityService.GestureResultCallback)

    private val sent = mutableListOf<Sent>()
    private var now = 1_000L
    private lateinit var engine: GestureEngine

    private val center = 100f to 100f
    private val target = 150f to 100f

    @Before fun setUp() {
        engine = GestureEngine({ g, cb -> sent.add(Sent(g, cb)); true }, 100, { now })
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun idleFor(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    private fun strokes(g: GestureDescription) = (0 until g.strokeCount).map { g.getStroke(it) }
    private fun complete(i: Int) { sent[i].cb.onCompleted(sent[i].g); idle() }

    @Test fun haltedByDefaultDispatchesNothing() {
        assertFalse(engine.armed)
        engine.setJoystick(center, target, 1000)
        engine.pressButton("A", 10f, 10f, 100)
        idle()
        assertTrue(sent.isEmpty())
    }

    @Test fun armedJoystickDispatchesOneInFlight() {
        engine.arm()
        engine.setJoystick(center, target, 1000)
        idle()
        assertEquals(1, sent.size)
        assertEquals(1, sent[0].g.strokeCount)
        assertTrue(sent[0].g.getStroke(0).willContinue())
        engine.setJoystick(center, 160f to 100f, 1000)
        idle()
        assertEquals(1, sent.size)
        complete(0)
        assertEquals(2, sent.size)
        assertTrue(engine.status.value.joystickHeld)
    }

    @Test fun releaseAllLiftsAndStaysHalted() {
        engine.arm()
        engine.setJoystick(center, target, 1000)
        engine.pressButton("A", 10f, 10f, 1000)
        idle()
        complete(0)
        engine.releaseAll("test")
        idle()
        assertEquals(2, sent.size)
        complete(1)
        val last = sent[2]
        assertTrue(strokes(last.g).isNotEmpty())
        assertTrue(strokes(last.g).none { it.willContinue() })
        complete(2)
        val n = sent.size
        engine.setJoystick(center, target, 1000)
        engine.pressButton("B", 10f, 10f, 100)
        idleFor(500)
        assertEquals(n, sent.size)
        assertFalse(engine.status.value.joystickHeld)
        engine.arm()
        engine.setJoystick(center, target, 1000)
        idle()
        assertEquals(n + 1, sent.size)
    }

    @Test fun idleLiftsButStaysArmed() {
        engine.arm()
        engine.setJoystick(center, target, 1000)
        idle()
        complete(0)
        engine.idle("not playing")
        idle()
        complete(1)
        val lift = sent[2]
        assertTrue(strokes(lift.g).none { it.willContinue() })
        complete(2)
        assertTrue(engine.armed)
        assertFalse(engine.status.value.joystickHeld)
        engine.setJoystick(center, target, 1000)
        idle()
        assertEquals(4, sent.size)
        assertTrue(sent[3].g.getStroke(0).willContinue())
    }

    @Test fun joystickDeadlineExpiryLifts() {
        engine.arm()
        engine.setJoystick(center, target, 200)
        idle()
        complete(0)
        assertTrue(sent[1].g.getStroke(0).willContinue())
        now += 1000
        complete(1)
        assertEquals(3, sent.size)
        assertTrue(strokes(sent[2].g).none { it.willContinue() })
        complete(2)
        assertFalse(engine.status.value.joystickHeld)
        assertEquals(3, sent.size)
    }

    @Test fun cancelledGestureDoesNotWedge() {
        engine.arm()
        engine.setJoystick(center, target, 100_000)
        idle()
        complete(0)
        assertTrue(engine.status.value.joystickHeld)
        sent[1].cb.onCancelled(sent[1].g)
        assertFalse(engine.status.value.joystickHeld)
        assertEquals(1, engine.status.value.segmentsCancelled)
        idleFor(100)
        assertEquals(3, sent.size)
        assertTrue(sent[2].g.getStroke(0).willContinue())
    }

    @Test fun buttonWithJoystickSameGesture() {
        engine.arm()
        engine.setJoystick(center, target, 1000)
        engine.pressButton("A", 10f, 10f, 50)
        idle()
        assertEquals(1, sent.size)
        assertEquals(2, sent[0].g.strokeCount)
    }
}
