package com.dlsautopilot.core

import com.dlsautopilot.core.calibration.CalibrationProfile
import com.dlsautopilot.core.learning.AdaptiveLearner
import com.dlsautopilot.core.learning.EvaluatedDecision
import com.dlsautopilot.core.learning.OutcomeEvaluator
import com.dlsautopilot.core.learning.OutcomeLabel
import com.dlsautopilot.core.learning.PerformanceMetrics
import com.dlsautopilot.core.model.GameObservation
import com.dlsautopilot.core.model.PlayerObservation
import com.dlsautopilot.core.model.Possession
import com.dlsautopilot.core.model.PossessionEstimate
import com.dlsautopilot.core.model.Score
import com.dlsautopilot.core.model.Team
import com.dlsautopilot.core.model.TrackedPoint
import com.dlsautopilot.core.model.Vec2
import com.dlsautopilot.core.pipeline.PerceptionPipeline
import com.dlsautopilot.core.policy.AgentAction
import com.dlsautopilot.core.policy.BaselinePolicy
import com.dlsautopilot.core.policy.ButtonMapping
import com.dlsautopilot.core.policy.PhysicalButton
import com.dlsautopilot.core.policy.PolicyParams
import com.dlsautopilot.core.policy.SemanticButton
import com.dlsautopilot.core.policy.TacticalMode
import com.dlsautopilot.core.policy.UserTuning
import com.dlsautopilot.core.vision.PossessionClassifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

fun obs(
    ts: Long = 0,
    ball: Vec2? = Vec2(0f, 0f),
    vel: Vec2 = Vec2.ZERO,
    poss: Possession = Possession.OURS,
    mates: List<Vec2> = emptyList(),
    opps: List<Vec2> = emptyList(),
    score: Score? = null,
) = GameObservation(
    timestampMs = ts, frameIndex = ts / 100,
    ball = if (ball == null) TrackedPoint.invalid(ts) else TrackedPoint(ball, vel, ts, 0.9f, true),
    teammates = mates.map { PlayerObservation(it, Team.OURS, 0.8f) },
    opponents = opps.map { PlayerObservation(it, Team.THEIRS, 0.8f) },
    possession = PossessionEstimate(poss, 0.9f, "test", ts),
    score = score, minimapValid = true, hudVisible = true, detectionConfidence = 0.9f,
)

class BaselinePolicyTest {
    private val tuning = UserTuning()

    @Test fun invalidBall_releasesInputs() {
        val a = BaselinePolicy().decide(obs(ball = null), tuning)
        assertEquals(TacticalMode.UNCERTAIN, a.mode)
        assertTrue(a.isRelease)
    }

    @Test fun inShootingZone_shoots_withCooldown() {
        val p = BaselinePolicy()
        val a = p.decide(obs(ball = Vec2(0.05f, 0.75f)), tuning)
        assertEquals(TacticalMode.SHOOT, a.mode)
        assertEquals(SemanticButton.SHOOT, a.button)
        assertTrue(a.move.y > 0.5f)
        val b = p.decide(obs(ts = 500, ball = Vec2(0.05f, 0.76f)), tuning)
        assertNotEquals(TacticalMode.SHOOT, b.mode)
    }

    @Test fun wideInAttackingThird_doesNotShoot() {
        val a = BaselinePolicy().decide(obs(ball = Vec2(0.8f, 0.75f)), tuning)
        assertNotEquals(SemanticButton.SHOOT, a.button)
    }

    @Test fun ownHalf_advancesTowardsGoal() {
        val a = BaselinePolicy().decide(obs(ball = Vec2(0f, -0.4f)), tuning)
        assertEquals(TacticalMode.ATTACK, a.mode)
        assertEquals(SemanticButton.NONE, a.button)
        assertTrue(a.move.y > 0.8f)
    }

    @Test fun pressuredWithOpenTeammate_passes() {
        val a = BaselinePolicy().decide(
            obs(ball = Vec2(0f, -0.2f), opps = listOf(Vec2(0f, -0.12f)), mates = listOf(Vec2(0.4f, -0.1f))), tuning)
        assertEquals(TacticalMode.PASS, a.mode)
        assertEquals(SemanticButton.PASS, a.button)
        assertTrue(a.move.x > 0f)
    }

    @Test fun pressuredWithBlockedLane_doesNotPass() {
        val a = BaselinePolicy().decide(
            obs(ball = Vec2(0f, -0.2f), opps = listOf(Vec2(0f, -0.12f), Vec2(0.15f, -0.08f)), mates = listOf(Vec2(0.3f, 0.05f))), tuning)
        assertNotEquals(SemanticButton.PASS, a.button)
    }

    @Test fun opponentAhead_sidesteps() {
        val a = BaselinePolicy().decide(obs(ball = Vec2(0f, -0.3f), opps = listOf(Vec2(0.03f, -0.2f))), tuning)
        assertTrue("move ${a.move}", a.move.x < -0.1f)
    }

    @Test fun noProgress_triggersAntiStuckTurn() {
        val p = BaselinePolicy()
        var last: AgentAction? = null
        for (i in 0..40) last = p.decide(obs(ts = i * 100L, ball = Vec2(0f, -0.3f)), tuning)
        // After > stuckWindowMs without y progress the direction must have been rotated at least once.
        var rotated = false
        for (i in 0..40) {
            val a = p.decide(obs(ts = 4100 + i * 100L, ball = Vec2(0f, -0.3f)), tuning)
            if (abs(a.move.x) > 0.3f) rotated = true
        }
        assertTrue(rotated)
        assertTrue(last != null)
    }

    @Test fun defending_closeToBall_pressesThenTacklesSparingly() {
        val p = BaselinePolicy()
        val a = p.decide(obs(poss = Possession.THEIRS, ball = Vec2(0f, 0f), mates = listOf(Vec2(0f, -0.1f))), tuning)
        assertEquals(TacticalMode.RECOVER_BALL, a.mode)
        assertEquals(SemanticButton.PRESSURE, a.button)
        var tackles = 0
        for (i in 0..50) {
            val b = p.decide(obs(ts = i * 100L, poss = Possession.THEIRS, ball = Vec2(0f, 0f), mates = listOf(Vec2(0f, -0.03f))), tuning)
            if (b.button == SemanticButton.TACKLE) tackles++
        }
        assertTrue("tackles in 5 s: $tackles", tackles in 1..2)
    }

    @Test fun defending_far_movesGoalSide() {
        val a = BaselinePolicy().decide(obs(poss = Possession.THEIRS, ball = Vec2(0f, 0f), mates = listOf(Vec2(0.5f, 0.3f))), tuning)
        assertTrue(a.mode == TacticalMode.DEFEND || a.mode == TacticalMode.REPOSITION)
        assertEquals(SemanticButton.NONE, a.button)
        assertTrue(a.move.y < 0f && a.move.x < 0f)
    }

    @Test fun lowPossessionConfidence_noButtons() {
        val o = obs(poss = Possession.OURS, mates = listOf(Vec2(0.1f, 0f))).let { it.copy(possession = it.possession.copy(confidence = 0.2f)) }
        val a = BaselinePolicy().decide(o, tuning)
        assertEquals(SemanticButton.NONE, a.button)
    }

    @Test fun deterministic() {
        val o = obs(ball = Vec2(0.1f, -0.2f), opps = listOf(Vec2(0.12f, -0.1f)), mates = listOf(Vec2(-0.3f, 0f)))
        assertEquals(BaselinePolicy().decide(o, tuning), BaselinePolicy().decide(o, tuning))
    }

    @Test fun buttonMapping_dependsOnPhase() {
        val m = ButtonMapping()
        assertEquals(PhysicalButton.B, m.map(SemanticButton.SHOOT))
        assertEquals(PhysicalButton.A, m.map(SemanticButton.PASS))
        assertEquals(PhysicalButton.NONE, m.map(SemanticButton.NONE))
    }
}

class LearningTest {
    @Test fun passEvaluatedAsSuccessWhenPossessionKept() {
        val ev = OutcomeEvaluator()
        val a = AgentAction(TacticalMode.PASS, Vec2(1f, 0f), SemanticButton.PASS, 90, 300, 0.8f, "t")
        ev.onDecision(a, obs(ts = 0))
        assertTrue(ev.onObservation(obs(ts = 1000)).isEmpty())
        val out = ev.onObservation(obs(ts = 1600, ball = Vec2(0.3f, 0.1f)))
        assertEquals(1, out.size)
        assertEquals(OutcomeLabel.SUCCESS, out[0].outcome)
    }

    @Test fun lostBallAfterDribble_isFailure() {
        val ev = OutcomeEvaluator()
        ev.onDecision(AgentAction(TacticalMode.ATTACK, Vec2(0f, 1f), SemanticButton.NONE, 0, 300, 0.8f, "t"), obs(ts = 0))
        val out = ev.onObservation(obs(ts = 1600, poss = Possession.THEIRS))
        assertEquals(OutcomeLabel.FAILURE, out.single().outcome)
        assertTrue(out.single().reward!! < 0f)
    }

    @Test fun missingFutureEvidence_isUnobserved() {
        val ev = OutcomeEvaluator()
        ev.onDecision(AgentAction(TacticalMode.ATTACK, Vec2(0f, 1f), SemanticButton.NONE, 0, 300, 0.8f, "t"), obs(ts = 0))
        val out = ev.flush()
        assertEquals(OutcomeLabel.UNOBSERVED, out.single().outcome)
        assertEquals(null, out.single().reward)
    }

    @Test fun goalIsDetectedFromScoreDelta() {
        val ev = OutcomeEvaluator()
        ev.onDecision(AgentAction(TacticalMode.SHOOT, Vec2(0f, 1f), SemanticButton.SHOOT, 300, 300, 0.8f, "t"),
            obs(ts = 0, score = Score(0, 0, 0.8f, 0)))
        val out = ev.onObservation(obs(ts = 1600, poss = Possession.UNKNOWN, score = Score(1, 0, 0.8f, 1600)))
        assertEquals(OutcomeLabel.SUCCESS, out.single().outcome)
        assertEquals(1, PerformanceMetrics.compute(out).goalsScored)
    }

    private fun decision(mode: TacticalMode, before: Possession, after: Possession, outcome: OutcomeLabel, y0: Float = 0f, y1: Float = 0f, button: SemanticButton = SemanticButton.NONE) =
        EvaluatedDecision(0, mode, 0f, 1f, button, 300, 0.8f, 0f, y0, 0.9f, before, 0.9f, 0f, y1, after, null, null, outcome, 0f, "t", 3, 3)

    @Test fun learnerNeedsMinimumSamples() {
        val u = AdaptiveLearner().update(PolicyParams(), List(5) { decision(TacticalMode.PASS, Possession.OURS, Possession.THEIRS, OutcomeLabel.FAILURE) })
        assertTrue(!u.changed)
    }

    @Test fun failedPasses_reducePassPreference_bounded() {
        val bad = List(20) { decision(TacticalMode.PASS, Possession.OURS, Possession.THEIRS, OutcomeLabel.FAILURE) }
        var params = PolicyParams()
        val start = params.passPreference
        repeat(30) { params = AdaptiveLearner().update(params, bad).params }
        assertTrue(params.passPreference < start)
        assertTrue(params.passPreference >= 0f)
        assertTrue(params.passLaneClearance <= 0.15f)
    }

    @Test fun losingDribbles_increaseAvoidance() {
        val bad = List(20) { decision(TacticalMode.ATTACK, Possession.OURS, Possession.THEIRS, OutcomeLabel.FAILURE) }
        val u = AdaptiveLearner().update(PolicyParams(), bad)
        assertTrue(u.changes.any { it.name == "avoidWeight" })
        assertTrue(u.params.avoidWeight > PolicyParams().avoidWeight)
    }

    @Test fun metricsOnlyFromObservedData() {
        val m = PerformanceMetrics.compute(emptyList())
        assertEquals(null, m.possessionRetention)
        assertEquals(null, m.goalsScored)
        assertEquals(null, m.meanReward)
    }
}

class CalibrationAndPipelineTest {
    @Test fun defaultProfileIsValid() {
        for ((w, h) in listOf(1280 to 720, 2340 to 1080, 2400 to 1080, 1920 to 1080)) {
            val c = CalibrationProfile.defaultFor(w, h)
            assertTrue("$w x $h: ${c.validate()}", c.validate().isEmpty())
        }
    }

    @Test fun joystickPointMapsPitchUpToScreenUp() {
        val c = CalibrationProfile.defaultFor(1280, 720)
        val centre = c.joystickPoint(Vec2.ZERO, 1280, 720)
        val up = c.joystickPoint(Vec2(0f, 1f), 1280, 720)
        assertTrue(up.y < centre.y)
        assertEquals(centre.x, up.x, 0.01f)
        val far = c.joystickPoint(Vec2(5f, 0f), 1280, 720)
        assertEquals(c.joystickRadius * 720, far.x - centre.x, 0.5f)
    }

    /** Integration: dataset frame placed on a 720p screen, full pipeline with the default calibration. */
    @Test fun pipelineOnDatasetFrames() {
        val pipe = PerceptionPipeline(PossessionClassifier.fromResource())
        val cal = CalibrationProfile.defaultFor(1280, 720)
        val expected = mapOf("atlas_800.png" to Possession.OURS, "atlas_100.png" to Possession.THEIRS)
        for ((name, poss) in expected) {
            pipe.reset()
            val screen = TestImages.screenFromAtlas(TestImages.load(name))
            var r = pipe.process(screen, 0, cal, null, true)
            for (i in 1..3) r = pipe.process(screen, i * 100L, cal, null, true)
            assertTrue("$name minimap valid", r.cues.minimapValid)
            assertTrue("$name B visible", r.cues.bButtonVisible)
            assertEquals(name, poss, r.observation.possession.possession)
        }
    }
}
