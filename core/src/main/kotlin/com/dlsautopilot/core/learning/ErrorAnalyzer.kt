package com.dlsautopilot.core.learning

import com.dlsautopilot.core.model.GameObservation
import com.dlsautopilot.core.model.Possession
import com.dlsautopilot.core.policy.SemanticButton
import com.dlsautopilot.core.policy.TacticalMode
import kotlinx.serialization.Serializable
import kotlin.math.abs

@Serializable
enum class MistakeType {
    NONE,
    BAD_SHOT,
    TURNOVER_PASS,
    DISPOSSESSED_DRIBBLE,
    STUCK_IN_PLACE,
    MISSED_PRESS_OR_TACKLE,
    CONCEDED_GOAL,
    USER_FLAGGED,
}

@Serializable
enum class PitchZone { OWN_HALF, MIDFIELD, FINAL_THIRD }

@Serializable
enum class PressureLevel { OPEN, PRESSURED }

@Serializable
data class SituationKey(
    val zone: PitchZone,
    val possession: Possession,
    val pressure: PressureLevel,
) {
    fun wireKey(): String = "${zone.name}|${possession.name}|${pressure.name}"

    companion object {
        fun fromObservation(obs: GameObservation): SituationKey? {
            if (!obs.ball.valid) return null
            val y = obs.ball.position.y
            val zone = zoneForY(y)
            val nearestOpp = obs.nearestOpponentTo(obs.ball.position)
            val pressured = nearestOpp != null && nearestOpp.position.dist(obs.ball.position) < 0.18f
            return SituationKey(zone, obs.possession.possession, if (pressured) PressureLevel.PRESSURED else PressureLevel.OPEN)
        }

        fun zoneForY(y: Float): PitchZone = when {
            y < -0.15f -> PitchZone.OWN_HALF
            y > 0.30f -> PitchZone.FINAL_THIRD
            else -> PitchZone.MIDFIELD
        }
    }
}

data class ErrorDiagnosis(
    val mistake: MistakeType,
    val situation: SituationKey?,
    val severity: Float,
    val summary: String,
)

/**
 * Classifies evaluated decisions into concrete football mistakes so the learner can correct
 * specific error patterns rather than treating all failures identically.
 */
object ErrorAnalyzer {

    fun situationOf(d: EvaluatedDecision): SituationKey? {
        val y = d.ballY ?: return null
        val zone = SituationKey.zoneForY(y)
        val pressured = d.reason.contains("pressured", ignoreCase = true) ||
            d.reason.contains("tackle", ignoreCase = true) ||
            d.opponents >= 3
        return SituationKey(zone, d.possessionBefore, if (pressured) PressureLevel.PRESSURED else PressureLevel.OPEN)
    }

    fun classify(d: EvaluatedDecision): ErrorDiagnosis {
        val sit = situationOf(d)
        if (d.reason.startsWith("USER_FLAGGED", ignoreCase = true)) {
            return ErrorDiagnosis(MistakeType.USER_FLAGGED, sit, 2.5f, "user flagged ${d.mode.name.lowercase()} error")
        }
        if ((d.scoreDeltaTheirs ?: 0) > 0) {
            return ErrorDiagnosis(MistakeType.CONCEDED_GOAL, sit, 3.0f, "conceded goal after ${d.mode.name.lowercase()}")
        }
        if (d.outcome != OutcomeLabel.FAILURE) {
            // Even when outcome is NEUTRAL, detect stuck-in-place dribbling.
            val stuck = (d.mode == TacticalMode.ATTACK || d.mode == TacticalMode.APPROACH_GOAL) &&
                d.possessionAfter == Possession.OURS &&
                d.ballY != null && d.ballYAfter != null &&
                abs(d.ballYAfter - d.ballY) < 0.01f
            return if (stuck) {
                ErrorDiagnosis(MistakeType.STUCK_IN_PLACE, sit, 0.8f, "no forward progress while dribbling")
            } else {
                ErrorDiagnosis(MistakeType.NONE, sit, 0f, "ok")
            }
        }

        return when {
            d.mode == TacticalMode.SHOOT ->
                ErrorDiagnosis(MistakeType.BAD_SHOT, sit, 1.2f, "shot lost possession")
            d.mode == TacticalMode.PASS || d.button == SemanticButton.PASS || d.button == SemanticButton.CROSS ->
                ErrorDiagnosis(MistakeType.TURNOVER_PASS, sit, 1.3f, "pass/cross turned over possession")
            d.mode == TacticalMode.ATTACK || d.mode == TacticalMode.APPROACH_GOAL ->
                if (d.possessionAfter == Possession.THEIRS) {
                    ErrorDiagnosis(MistakeType.DISPOSSESSED_DRIBBLE, sit, 1.4f, "dispossessed while dribbling")
                } else {
                    ErrorDiagnosis(MistakeType.STUCK_IN_PLACE, sit, 0.8f, "ineffective dribble")
                }
            d.button == SemanticButton.TACKLE || d.button == SemanticButton.PRESSURE ||
                d.mode == TacticalMode.DEFEND || d.mode == TacticalMode.RECOVER_BALL ->
                ErrorDiagnosis(MistakeType.MISSED_PRESS_OR_TACKLE, sit, 1.0f, "failed defensive action")
            else ->
                ErrorDiagnosis(MistakeType.NONE, sit, 0f, "neutral failure")
        }
    }
}
