package com.dlsautopilot.core

import com.dlsautopilot.core.model.Possession
import com.dlsautopilot.core.model.PossessionEstimate
import com.dlsautopilot.core.model.Vec2
import com.dlsautopilot.core.state.FrameCues
import com.dlsautopilot.core.state.GameState
import com.dlsautopilot.core.state.GameStateMachine
import com.dlsautopilot.core.tracking.KalmanBallTracker
import com.dlsautopilot.core.tracking.PossessionFilter
import com.dlsautopilot.core.vision.HudText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class KalmanBallTrackerTest {
    @Test fun followsConstantVelocity() {
        val t = KalmanBallTracker()
        var last = t.update(0, Vec2(0f, 0f), 0.9f)
        for (i in 1..20) last = t.update(i * 100L, Vec2(0.02f * i, 0f), 0.9f)
        assertTrue(last.valid)
        assertTrue(abs(last.position.x - 0.4f) < 0.03f)
        assertTrue("velocity ${last.velocity.x}", abs(last.velocity.x - 0.2f) < 0.08f)
    }

    @Test fun coastsThenInvalidates() {
        val t = KalmanBallTracker()
        for (i in 0..5) t.update(i * 100L, Vec2(0f, 0f), 0.9f)
        assertTrue(t.update(800, null, 0f).valid)      // 300 ms without detection: coasting
        assertFalse(t.update(1400, null, 0f).valid)    // > 700 ms: invalid
    }

    @Test fun rejectsSingleOutlier() {
        val t = KalmanBallTracker()
        for (i in 0..10) t.update(i * 100L, Vec2(0f, 0f), 0.9f)
        val p = t.update(1100, Vec2(0.9f, 0.9f), 0.9f)
        assertTrue(p.position.length() < 0.1f)
    }

    @Test fun noDetection_isInvalid() = assertFalse(KalmanBallTracker().update(0, null, 0f).valid)
}

class PossessionFilterTest {
    private fun e(p: Possession, ts: Long) = PossessionEstimate(p, 0.9f, "t", ts)

    @Test fun switchNeedsThreeFrames() {
        val f = PossessionFilter()
        f.update(e(Possession.OURS, 0))
        assertEquals(Possession.OURS, f.update(e(Possession.THEIRS, 100)).possession)
        assertEquals(Possession.OURS, f.update(e(Possession.THEIRS, 200)).possession)
        assertEquals(Possession.THEIRS, f.update(e(Possession.THEIRS, 300)).possession)
    }

    @Test fun shortUnknownHoldsThenExpires() {
        val f = PossessionFilter()
        f.update(e(Possession.OURS, 0))
        val held = f.update(PossessionEstimate.unknown(400))
        assertEquals(Possession.OURS, held.possession)
        assertTrue(held.confidence < 0.9f)
        assertEquals(Possession.UNKNOWN, f.update(PossessionEstimate.unknown(1500)).possession)
    }
}

class GameStateMachineTest {
    private fun playing(ts: Long) = FrameCues(ts, true, true, true, 0.8f, true, false)

    @Test fun entersPlayingAfterConsistentFrames() {
        val sm = GameStateMachine()
        for (i in 0 until 3) assertFalse(sm.update(playing(i * 100L)).allowsGameplay(0.5f))
        val s = sm.update(playing(300))
        assertEquals(GameState.PLAYING, s.state)
        assertTrue(s.allowsGameplay(0.5f))
    }

    @Test fun pauseTextStopsGameplayImmediately() {
        val sm = GameStateMachine()
        for (i in 0..5) sm.update(playing(i * 100L))
        val s = sm.update(FrameCues(700, true, true, false, 0f, false, false, setOf(HudText.Cue.PAUSED), 700))
        assertEquals(GameState.PAUSED, s.state)
        assertFalse(s.allowsGameplay(0.1f))
    }

    @Test fun singleBadFrameBlocksGameplayButKeepsState() {
        val sm = GameStateMachine()
        for (i in 0..5) sm.update(playing(i * 100L))
        val s = sm.update(FrameCues(700, true, true, false, 0f, true, false))
        assertFalse(s.allowsGameplay(0.5f))
    }

    @Test fun onlineCueBlocksGameplay() {
        val sm = GameStateMachine()
        sm.update(FrameCues(0, true, true, false, 0f, false, false, setOf(HudText.Cue.ONLINE), 0))
        var s = sm.update(playing(100))
        for (i in 2..8) s = sm.update(playing(i * 100L))
        assertEquals(GameState.PLAYING, s.state)
        assertTrue(s.onlineBlocked)
        assertFalse(s.allowsGameplay(0.1f))
    }

    @Test fun gameInBackground_isIdle() {
        val sm = GameStateMachine()
        assertEquals(GameState.IDLE, sm.update(FrameCues(0, false, true, true, 0.9f, true, false)).state)
    }

    @Test fun captureErrorThenRecovery() {
        val sm = GameStateMachine()
        assertEquals(GameState.ERROR, sm.update(FrameCues(0, true, false, false, 0f, false, false)).state)
        var s = sm.update(playing(100))
        assertEquals(GameState.ERROR, s.state)
        for (i in 2..10) s = sm.update(playing(i * 100L))
        assertEquals(GameState.PLAYING, s.state)
    }

    @Test fun uniformFrame_isLoading() {
        val sm = GameStateMachine()
        assertEquals(GameState.MATCH_LOADING, sm.update(FrameCues(0, true, true, false, 0f, false, true)).state)
    }
}
