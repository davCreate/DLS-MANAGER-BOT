package com.dlsautopilot.core.policy

import com.dlsautopilot.core.model.GameObservation
import com.dlsautopilot.core.model.Vec2
import com.dlsautopilot.core.vision.HudText
import kotlin.math.abs

/**
 * Complete domain model of Dream League Soccer (DLS 2027) pitch geometry, rules, set pieces,
 * and button mechanics so the policy makes football-intelligent decisions.
 */
object DlsGameKnowledge {

    /** Normalized pitch landmarks (x in -1..1, y in -1..1 where +1 is opponent goal). */
    const val OWN_PENALTY_BOX_Y = -0.58f
    const val OPP_PENALTY_BOX_Y = 0.58f
    const val PENALTY_BOX_HALF_W = 0.42f
    const val WING_THRESHOLD_X = 0.46f
    const val FINAL_THIRD_Y = 0.32f

    enum class MatchSituation {
        OPEN_PLAY,
        OWN_PENALTY_AREA,
        ATTACKING_PENALTY_AREA,
        SET_PIECE_CORNER,
        SET_PIECE_FREE_KICK,
        SET_PIECE_PENALTY,
        SET_PIECE_THROW_IN,
        SET_PIECE_GOAL_KICK,
        KICK_OFF,
    }

    fun isInsideOwnPenaltyBox(p: Vec2): Boolean =
        p.y <= OWN_PENALTY_BOX_Y && abs(p.x) <= PENALTY_BOX_HALF_W

    fun isInsideOppPenaltyBox(p: Vec2): Boolean =
        p.y >= OPP_PENALTY_BOX_Y && abs(p.x) <= PENALTY_BOX_HALF_W

    fun classifySituation(obs: GameObservation, cues: Set<HudText.Cue>): MatchSituation = when {
        HudText.Cue.PENALTY in cues -> MatchSituation.SET_PIECE_PENALTY
        HudText.Cue.CORNER in cues -> MatchSituation.SET_PIECE_CORNER
        HudText.Cue.FREE_KICK in cues -> MatchSituation.SET_PIECE_FREE_KICK
        HudText.Cue.THROW_IN in cues -> MatchSituation.SET_PIECE_THROW_IN
        HudText.Cue.GOAL_KICK in cues -> MatchSituation.SET_PIECE_GOAL_KICK
        HudText.Cue.KICK_OFF in cues -> MatchSituation.KICK_OFF
        obs.ball.valid && isInsideOwnPenaltyBox(obs.ball.position) -> MatchSituation.OWN_PENALTY_AREA
        obs.ball.valid && isInsideOppPenaltyBox(obs.ball.position) -> MatchSituation.ATTACKING_PENALTY_AREA
        else -> MatchSituation.OPEN_PLAY
    }

    /**
     * Checks whether the shooting lane from [ball] to [Vec2.OPPONENT_GOAL] is blocked by an
     * opponent close to the shot line.
     */
    fun isShotLaneBlocked(obs: GameObservation, ball: Vec2, clearance: Float = 0.065f): Boolean {
        val goalTarget = Vec2(0f, Vec2.OPPONENT_GOAL.y)
        return obs.opponents.any { opp ->
            val d = opp.position - ball
            // Only defenders ahead of the ball (between ball and goal) can block the shot.
            d.y > -0.02f && BaselinePolicy.distToSegment(opp.position, ball, goalTarget) < clearance
        }
    }

    /**
     * Computes a human-like shot hold duration (ms) in DLS 2027:
     * close-range = quick placed finish (170-240ms), edge of box = medium (270-360ms),
     * long shot = driven power (380-480ms), avoiding skying shots over the bar.
     */
    fun recommendedShotHoldMs(distanceToGoal: Float, baseShotHoldMs: Int): Int {
        val factor = when {
            distanceToGoal < 0.25f -> 0.62f
            distanceToGoal < 0.45f -> 0.88f
            else -> 1.15f
        }
        return (baseShotHoldMs * factor).toInt().coerceIn(150, 500)
    }

    /**
     * Picks an open teammate on the opposite flank when the current flank is congested,
     * for a human-like C-button switch of play.
     */
    fun findSwitchOfPlayTarget(obs: GameObservation, ball: Vec2): Vec2? {
        val sameFlankOpponents = obs.opponents.count {
            it.position.dist(ball) < 0.35f && (it.position.x * ball.x >= 0f || abs(it.position.x - ball.x) < 0.25f)
        }
        if (sameFlankOpponents < 2) return null
        return obs.teammates
            .filter { mate ->
                mate.position.x * ball.x < -0.04f && // opposite side of pitch
                    mate.position.dist(ball) in 0.40f..1.35f &&
                    mate.position.y >= ball.y - 0.15f &&
                    obs.opponents.none { it.position.dist(mate.position) < 0.15f }
            }
            .maxByOrNull { it.position.y + 0.3f * abs(it.position.x) }
            ?.position
    }

    /**
     * Picks a forward-running teammate for a lead pass / through-ball, returning the
     * lead point ahead of the teammate rather than their static position.
     */
    fun leadPassPoint(ball: Vec2, mate: Vec2): Vec2 {
        val leadY = if (mate.y > ball.y && mate.y < 0.82f) 0.08f else 0.03f
        return Vec2((mate.x).coerceIn(-0.92f, 0.92f), (mate.y + leadY).coerceIn(-0.95f, 0.95f))
    }
}
