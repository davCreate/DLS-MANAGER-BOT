package com.dlsautopilot.core

import com.dlsautopilot.core.calibration.CalibrationProfile
import com.dlsautopilot.core.learning.ContextualModel
import com.dlsautopilot.core.learning.ErrorAnalyzer
import com.dlsautopilot.core.learning.ErrorImprovementLearner
import com.dlsautopilot.core.learning.EvaluatedDecision
import com.dlsautopilot.core.learning.MistakeType
import com.dlsautopilot.core.learning.OutcomeLabel
import com.dlsautopilot.core.learning.PitchZone
import com.dlsautopilot.core.learning.PressureLevel
import com.dlsautopilot.core.learning.SituationKey
import com.dlsautopilot.core.model.Possession
import com.dlsautopilot.core.model.Vec2
import com.dlsautopilot.core.policy.BaselinePolicy
import com.dlsautopilot.core.policy.ButtonMapping
import com.dlsautopilot.core.policy.DlsGameKnowledge
import com.dlsautopilot.core.policy.ManagerDirector
import com.dlsautopilot.core.policy.ManagerMentality
import com.dlsautopilot.core.policy.ManagerScreenAction
import com.dlsautopilot.core.policy.MatchContext
import com.dlsautopilot.core.policy.PhysicalButton
import com.dlsautopilot.core.policy.PolicyParams
import com.dlsautopilot.core.policy.SemanticButton
import com.dlsautopilot.core.policy.TacticalMode
import com.dlsautopilot.core.policy.UserTuning
import com.dlsautopilot.core.state.GameState
import com.dlsautopilot.core.vision.HudText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ManagerAndErrorLearningTest {

    private fun eval(
        ts: Long = 1000L,
        mode: TacticalMode = TacticalMode.ATTACK,
        button: SemanticButton = SemanticButton.NONE,
        ballY: Float = 0.4f,
        ballYAfter: Float = 0.42f,
        possBefore: Possession = Possession.OURS,
        possAfter: Possession = Possession.OURS,
        outcome: OutcomeLabel = OutcomeLabel.NEUTRAL,
        reward: Float = 0f,
        reason: String = "test",
        opponents: Int = 1,
        scoreDeltaTheirs: Int? = null,
    ) = EvaluatedDecision(
        ts = ts, mode = mode, moveX = 0f, moveY = 1f, button = button, durationMs = 300, confidence = 0.8f,
        ballX = 0f, ballY = ballY, ballConf = 0.9f, possessionBefore = possBefore, possessionConf = 0.9f,
        ballXAfter = 0f, ballYAfter = ballYAfter, possessionAfter = possAfter,
        scoreDeltaOurs = null, scoreDeltaTheirs = scoreDeltaTheirs, outcome = outcome, reward = reward,
        reason = reason, teammates = 2, opponents = opponents,
    )

    @Test
    fun calibration_includesButtonCAndContinueDefaults() {
        val cal = CalibrationProfile.defaultFor(1280, 720)
        assertTrue(cal.validate().isEmpty())
        assertTrue(cal.buttonC != null)
        assertEquals(cal.buttonC, cal.effectiveButtonC())
        assertTrue(cal.effectiveContinuePoint().x > 0.5f)
        val m = ButtonMapping()
        assertEquals(PhysicalButton.C, m.map(SemanticButton.CROSS))
        assertEquals(PhysicalButton.C, m.map(SemanticButton.SWITCH_PLAYER))
    }

    @Test
    fun baselinePolicy_crossesFromWideAndSwitchesOnDefense() {
        val p = BaselinePolicy()
        val crossAct = p.decide(
            obs(ball = Vec2(0.70f, 0.45f), mates = listOf(Vec2(0.05f, 0.65f))),
            UserTuning(),
        )
        assertEquals(SemanticButton.CROSS, crossAct.button)

        val switchAct = p.decide(
            obs(ball = Vec2(0.4f, -0.3f), poss = Possession.THEIRS, mates = listOf(Vec2(-0.5f, -0.6f), Vec2(0.6f, 0.3f))),
            UserTuning(),
        )
        assertEquals(SemanticButton.SWITCH_PLAYER, switchAct.button)
    }

    @Test
    fun managerDirector_adaptsMentalityAndRespectsOnlineBlock() {
        val dir = ManagerDirector(advanceDelayMs = 1000L, advanceCooldownMs = 3000L)
        val base = PolicyParams()
        val tuning = UserTuning()

        val trailingLate = dir.direct(
            ManagerMentality.AUTO, tuning, base,
            MatchContext(scoreOurs = 0, scoreTheirs = 1, clockSec = 70 * 60, gameState = GameState.PLAYING),
        )
        assertEquals(ManagerMentality.ALL_OUT_ATTACK, trailingLate.effectiveMentality)
        assertTrue(trailingLate.adjustedTuning.aggressiveness > tuning.aggressiveness)
        assertTrue(trailingLate.adjustedParams.shootMinY < base.shootMinY)

        val leadingLate = dir.direct(
            ManagerMentality.AUTO, tuning, base,
            MatchContext(scoreOurs = 2, scoreTheirs = 1, clockSec = 80 * 60, gameState = GameState.PLAYING),
        )
        assertEquals(ManagerMentality.DEFENSIVE, leadingLate.effectiveMentality)
        assertTrue(leadingLate.adjustedTuning.aggressiveness < tuning.aggressiveness)

        // Online block must prevent auto-advance even at HALF_TIME.
        assertEquals(
            ManagerScreenAction.NONE,
            dir.screenAction(GameState.HALF_TIME, 0L, 5000L, emptySet(), onlineBlocked = true, autoAdvanceEnabled = true),
        )
        assertEquals(
            ManagerScreenAction.TAP_CONTINUE,
            dir.screenAction(GameState.HALF_TIME, 0L, 5000L, setOf(HudText.Cue.CONTINUE), onlineBlocked = false, autoAdvanceEnabled = true),
        )
    }

    @Test
    fun errorAnalyzerAndLearner_fixRepeatedMistakesAndPenalizeContext() {
        val badShot = eval(mode = TacticalMode.SHOOT, button = SemanticButton.SHOOT, ballY = 0.65f, possAfter = Possession.THEIRS, outcome = OutcomeLabel.FAILURE, reward = -1f)
        assertEquals(MistakeType.BAD_SHOT, ErrorAnalyzer.classify(badShot).mistake)

        val userFlag = eval(mode = TacticalMode.ATTACK, outcome = OutcomeLabel.FAILURE, reward = -2.5f, reason = "USER_FLAGGED: dribbled into defender", opponents = 3)
        assertEquals(MistakeType.USER_FLAGGED, ErrorAnalyzer.classify(userFlag).mistake)

        val exp = List(6) { badShot.copy(ts = 1000L + it * 100L) } + List(2) { userFlag.copy(ts = 2000L + it * 100L) }
        val res = ErrorImprovementLearner().learn(PolicyParams(), ContextualModel(), exp)

        assertTrue(res.params.shootMinY > PolicyParams().shootMinY)
        assertTrue(res.params.avoidWeight > PolicyParams().avoidWeight)
        assertEquals(6, res.mistakeCounts[MistakeType.BAD_SHOT])
        assertEquals(2, res.mistakeCounts[MistakeType.USER_FLAGGED])

        val sit = SituationKey(PitchZone.FINAL_THIRD, Possession.OURS, PressureLevel.OPEN)
        assertTrue(res.model.penaltyFor(sit, TacticalMode.SHOOT) > 0.3f)

        // Live policy should withhold a borderline shot when contextual penalty is high.
        val policy = BaselinePolicy(PolicyParams(shootMinY = 0.62f)).apply { contextualModel = res.model }
        val decision = policy.decide(obs(ball = Vec2(0f, 0.63f)), UserTuning())
        assertTrue(decision.mode != TacticalMode.SHOOT)
    }

    @Test
    fun dls27Knowledge_penaltyBoxDisciplineAndSwitchOfPlay() {
        val policy = BaselinePolicy()
        // Inside own penalty box: should contain with PRESSURE, not slide-tackle.
        val boxDefense = policy.decide(
            obs(ball = Vec2(0.05f, -0.70f), poss = Possession.THEIRS, mates = listOf(Vec2(0.06f, -0.71f))),
            UserTuning(aggressiveness = 0.5f),
        )
        assertEquals(SemanticButton.PRESSURE, boxDefense.button)

        // Congested right flank + open left winger -> switch of play (C button).
        val switchPlay = policy.decide(
            obs(
                ball = Vec2(0.55f, 0.10f),
                poss = Possession.OURS,
                mates = listOf(Vec2(-0.65f, 0.25f)),
                opps = listOf(Vec2(0.60f, 0.20f), Vec2(0.48f, 0.18f)),
            ),
            UserTuning(),
        )
        assertEquals(SemanticButton.CROSS, switchPlay.button)

        // Shot lane blocked -> lays off pass instead of shooting into defender.
        val blockedShot = policy.decide(
            obs(
                ts = 3000L,
                ball = Vec2(0f, 0.65f),
                poss = Possession.OURS,
                mates = listOf(Vec2(-0.25f, 0.72f)),
                opps = listOf(Vec2(0f, 0.75f)),
            ),
            UserTuning(),
        )
        assertEquals(SemanticButton.PASS, blockedShot.button)

        // DLS 27 set piece & online cues.
        assertTrue(HudText.Cue.CORNER in HudText.cues("CORNER KICK"))
        assertTrue(HudText.Cue.ONLINE in HudText.cues("DREAM LEAGUE LIVE"))
        assertTrue(DlsGameKnowledge.recommendedShotHoldMs(0.20f, 320) < DlsGameKnowledge.recommendedShotHoldMs(0.60f, 320))
    }
}
