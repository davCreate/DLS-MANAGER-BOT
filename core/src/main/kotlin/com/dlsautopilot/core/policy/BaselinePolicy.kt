package com.dlsautopilot.core.policy

import com.dlsautopilot.core.learning.ContextualModel
import com.dlsautopilot.core.learning.SituationKey
import com.dlsautopilot.core.model.GameObservation
import com.dlsautopilot.core.model.Possession
import com.dlsautopilot.core.model.Vec2
import kotlin.math.PI
import kotlin.math.abs

/**
 * Deterministic hierarchical football policy (v0.1 baseline).
 *
 * Layers: possession -> tactical mode -> football decision -> movement vector -> semantic button.
 * All geometry is in pitch coordinates (+y towards the opponent goal). The player under our control
 * is approximated as: the ball position when we have the ball (dribbling), otherwise our player
 * closest to the ball (DLS auto-switches control to that player).
 */
class BaselinePolicy(params: PolicyParams = PolicyParams()) : Policy {
    override val id: String = "baseline-heuristic"

    var params: PolicyParams = params.clamp()
        set(value) {
            field = value.clamp()
        }

    /** Learned situation-action error penalties; consulted live to avoid repeating mistakes. */
    var contextualModel: ContextualModel = ContextualModel()

    private var lastShotTs = -1_000_000L
    private var lastPassTs = -1_000_000L
    private var lastPressTs = -1_000_000L
    private var lastTackleTs = -1_000_000L
    private var lastSwitchTs = -1_000_000L
    private var progressRefTs = 0L
    private var progressRefY = Float.NaN
    private var stuckTurns = 0
    private var stuckUntilTs = 0L
    private var lastMove = Vec2.ZERO

    override fun reset() {
        lastShotTs = -1_000_000L
        lastPassTs = -1_000_000L
        lastPressTs = -1_000_000L
        lastTackleTs = -1_000_000L
        lastSwitchTs = -1_000_000L
        progressRefY = Float.NaN
        stuckTurns = 0
        stuckUntilTs = 0L
        lastMove = Vec2.ZERO
    }

    override fun decide(obs: GameObservation, tuning: UserTuning): AgentAction {
        val p = params
        val ts = obs.timestampMs
        val duration = (tuning.actionDurationMs * p.durationScale).toInt().coerceIn(80, 1000)
        val gain = tuning.movementSensitivity.coerceIn(0.3f, 1f)
        if (!obs.ball.valid || obs.ball.confidence < tuning.confidenceThreshold * 0.8f) {
            progressRefY = Float.NaN
            return AgentAction.release("ball not reliably tracked")
        }
        val ball = obs.ball.position
        val poss = obs.possession
        val possReliable = poss.possession != Possession.UNKNOWN && poss.confidence >= tuning.confidenceThreshold
        return when {
            possReliable && poss.possession == Possession.OURS -> attack(obs, ball, ts, duration, gain, tuning)
            possReliable && poss.possession == Possession.THEIRS -> defend(obs, ball, ts, duration, gain, tuning)
            else -> {
                // Possession unclear or loose ball: go to the ball, no buttons.
                progressRefY = Float.NaN
                val me = obs.nearestTeammateToBall()?.position
                if (me == null) {
                    AgentAction.release("possession unknown, own player not located")
                } else {
                    val dir = intercept(me, ball, obs.ball.velocity) - me
                    AgentAction(TacticalMode.RECOVER_BALL, (dir.normalized() * gain), SemanticButton.NONE, 0, duration, 0.5f,
                        "possession ${poss.possession.name.lowercase()}: chase ball")
                }
            }
        }
    }

    // ---------------------------------------------------------------- attack

    private fun attack(obs: GameObservation, ball: Vec2, ts: Long, duration: Int, gain: Float, tuning: UserTuning): AgentAction {
        val p = params
        val agg = tuning.aggressiveness.coerceIn(0f, 1f)
        val conf = (obs.possession.confidence * obs.ball.confidence).coerceIn(0f, 1f)

        // A ball travelling fast away from our nearest player after a pass: support the receiver.
        if (ts - lastPassTs < 1200 && obs.ball.velocity.length() > 0.6f) {
            val run = Vec2(0f, 1f).normalized() * (0.7f * gain)
            return AgentAction(TacticalMode.SUPPORT_ATTACK, run, SemanticButton.NONE, 0, duration, conf, "pass in flight: run forward")
        }

        val sit = SituationKey.fromObservation(obs)
        val shootPenalty = contextualModel.penaltyFor(sit, TacticalMode.SHOOT)
        val dribblePenalty = maxOf(
            contextualModel.penaltyFor(sit, TacticalMode.ATTACK),
            contextualModel.penaltyFor(sit, TacticalMode.APPROACH_GOAL),
        )
        val passPenalty = contextualModel.penaltyFor(sit, TacticalMode.PASS)

        val toGoal = (Vec2.OPPONENT_GOAL - ball)
        val shootMinY = (p.shootMinY - 0.08f * (agg - 0.5f) * 2f + 0.08f * shootPenalty).coerceIn(0.40f, 0.85f)
        val shotBlocked = DlsGameKnowledge.isShotLaneBlocked(obs, ball)
        // SHOOT: inside the shooting zone with a clear lane, conservative cooldown.
        if (ball.y >= shootMinY && abs(ball.x) <= p.shootMaxAbsX && !shotBlocked && ts - lastShotTs > 2500) {
            lastShotTs = ts
            val distance = toGoal.length()
            val hold = DlsGameKnowledge.recommendedShotHoldMs(distance, p.shotHoldMs)
            val aim = (toGoal.normalized() * gain).also { lastMove = it }
            return AgentAction(TacticalMode.SHOOT, aim, SemanticButton.SHOOT, hold, duration, conf,
                "clear shooting lane (y=%.2f, x=%.2f)".format(ball.y, ball.x))
        }

        // SWITCH OF PLAY (C button): when current flank is congested and opposite wing is wide open.
        if (ts - lastPassTs > 1500 && p.crossPreference >= 0.25f) {
            val switchTarget = DlsGameKnowledge.findSwitchOfPlayTarget(obs, ball)
            if (switchTarget != null) {
                lastPassTs = ts
                val aim = ((switchTarget - ball).normalized() * gain).also { lastMove = it }
                return AgentAction(TacticalMode.PASS, aim, SemanticButton.CROSS, 170, duration, conf,
                    "switch play to open opposite flank")
            }
        }

        // CROSS / LOFTED PASS (C button): from wide attacking positions into the box or across pitch.
        if (abs(ball.x) > 0.48f && ball.y > 0.35f && ts - lastPassTs > 1500 && p.crossPreference >= 0.25f) {
            val crossTarget = bestCrossTarget(obs, ball)
            if (crossTarget != null) {
                lastPassTs = ts
                val aim = ((crossTarget - ball).normalized() * gain).also { lastMove = it }
                return AgentAction(TacticalMode.PASS, aim, SemanticButton.CROSS, 160, duration, conf,
                    "wide zone cross towards teammate (x=%.2f, y=%.2f)".format(ball.x, ball.y))
            }
        }

        // PASS: under pressure (or shot lane blocked in final third) with an open teammate ahead.
        val presser = obs.nearestOpponentTo(ball)
        val effectivePressureRadius = p.passPressureRadius * (if (dribblePenalty > 0.35f && passPenalty < dribblePenalty) 1f + 0.6f * dribblePenalty else 1f)
        val pressured = (presser != null && presser.position.dist(ball) < effectivePressureRadius &&
            (presser.position - ball).dot(toGoal.normalized()) > -0.02f) || (shotBlocked && ball.y >= shootMinY)
        if (pressured && ts - lastPassTs > 1500 && p.passPreference >= 0.2f && passPenalty < 0.75f) {
            val target = bestPassTarget(obs, ball)
            if (target != null) {
                lastPassTs = ts
                val lead = DlsGameKnowledge.leadPassPoint(ball, target)
                val aim = ((lead - ball).normalized() * gain).also { lastMove = it }
                return AgentAction(TacticalMode.PASS, aim, SemanticButton.PASS, 90, duration, conf,
                    if (shotBlocked) "shot lane blocked: lay off pass" else "pressured by opponent, lead pass")
            }
        }

        // Dribble: towards goal with opponent avoidance; open half-space angle if shot blocked; anti-stuck turn.
        var dir = toGoal.normalized() + avoidance(obs, ball, toGoal.normalized())
        if (shotBlocked && ball.y >= 0.35f && abs(ball.x) < 0.35f) {
            val openSide = if (ball.x >= 0f) 1f else -1f
            dir += Vec2(openSide * 0.45f, 0f)
        }
        if (abs(ball.x) > 0.85f) dir += Vec2(-ball.x, 0f) * 0.6f // keep away from the touchline
        dir = applyAntiStuck(ts, ball, dir.normalized())
        val mode = if (ball.y > 0.35f) TacticalMode.APPROACH_GOAL else TacticalMode.ATTACK
        val why = if (ts < stuckUntilTs) "no progress: changing angle" else if (mode == TacticalMode.APPROACH_GOAL) "approach goal" else "advance with ball"
        val smoothed = smoothSteer(dir.normalized() * gain)
        return AgentAction(mode, smoothed, SemanticButton.NONE, 0, duration, conf, why)
    }

    private fun bestPassTarget(obs: GameObservation, ball: Vec2): Vec2? {
        val p = params
        return obs.teammates
            .filter { it.position.dist(ball) in 0.12f..0.6f && it.position.y > ball.y - 0.05f }
            .filter { mate ->
                // The lane starts slightly ahead of the ball: the presser standing next to the ball
                // must not block every lane by itself.
                val d = mate.position - ball
                val start = ball + d.normalized() * minOf(0.1f, d.length() * 0.3f)
                obs.opponents.none { distToSegment(it.position, start, mate.position) < p.passLaneClearance }
            }
            .maxByOrNull { it.position.y - 0.3f * it.position.dist(ball) }
            ?.position
    }

    private fun bestCrossTarget(obs: GameObservation, ball: Vec2): Vec2? {
        return obs.teammates
            .filter { it.position.dist(ball) in 0.25f..0.95f && it.position.y >= ball.y - 0.05f && abs(it.position.x) < abs(ball.x) }
            .maxByOrNull { it.position.y - 0.2f * abs(it.position.x) }
            ?.position
    }

    private fun avoidance(obs: GameObservation, ball: Vec2, forward: Vec2): Vec2 {
        val p = params
        var push = Vec2.ZERO
        for (o in obs.opponents) {
            val d = o.position - ball
            val dist = d.length()
            if (dist < 1e-4f || dist > p.avoidRadius) continue
            if (d.dot(forward) < -0.03f) continue // behind us: ignore
            val strength = (1f - dist / p.avoidRadius) * p.avoidWeight
            // Sidestep perpendicular to the opponent direction, on the side away from it.
            val perp = Vec2(-forward.y, forward.x)
            val side = if (perp.dot(d) > 0f) -1f else 1f
            push += perp * (side * strength)
        }
        return push
    }

    private fun applyAntiStuck(ts: Long, ball: Vec2, dir: Vec2): Vec2 {
        val p = params
        if (progressRefY.isNaN()) {
            progressRefY = ball.y
            progressRefTs = ts
        } else if (ball.y - progressRefY > p.stuckMinProgress) {
            progressRefY = ball.y
            progressRefTs = ts
            stuckTurns = 0
        } else if (ts - progressRefTs > p.stuckWindowMs && ts >= stuckUntilTs) {
            stuckTurns++
            stuckUntilTs = ts + 900
            progressRefTs = ts
            progressRefY = ball.y
        }
        if (ts < stuckUntilTs) {
            // Deterministic alternation left/right, widening with consecutive failures.
            val sign = if (stuckTurns % 2 == 1) 1f else -1f
            val deg = p.stuckTurnDeg * (1 + (stuckTurns - 1) / 2).coerceAtMost(2)
            return dir.rotated(sign * deg * (PI.toFloat() / 180f))
        }
        return dir
    }

    // ---------------------------------------------------------------- defend

    private fun defend(obs: GameObservation, ball: Vec2, ts: Long, duration: Int, gain: Float, tuning: UserTuning): AgentAction {
        val p = params
        progressRefY = Float.NaN
        val agg = tuning.aggressiveness.coerceIn(0f, 1f)
        val conf = (obs.possession.confidence * obs.ball.confidence).coerceIn(0f, 1f)
        val me = obs.nearestTeammateToBall()?.position
            ?: return AgentAction(TacticalMode.UNCERTAIN, Vec2.ZERO, SemanticButton.NONE, 0, 0, 0f, "defending: own player not located")
        val d = me.dist(ball)
        val pressRadius = p.pressRadius * (0.8f + 0.4f * agg)

        if (d <= pressRadius) {
            val sit = SituationKey.fromObservation(obs)
            val defPenalty = contextualModel.penaltyFor(sit, TacticalMode.RECOVER_BALL)
            val inOwnBox = DlsGameKnowledge.isInsideOwnPenaltyBox(ball)
            val toBall = (intercept(me, ball, obs.ball.velocity) - me).normalized()
            val tackleRadius = p.tackleRadius * (0.8f + 0.4f * agg)
            val tackleCooldown = (p.tackleCooldownMs * (1f + 0.5f * defPenalty)).toLong()
            // Penalty-box discipline: avoid reckless slide tackles inside our own box.
            if (d <= tackleRadius && ts - lastTackleTs > tackleCooldown && agg >= 0.25f && defPenalty < 0.7f && (!inOwnBox || agg > 0.85f)) {
                lastTackleTs = ts
                return AgentAction(TacticalMode.RECOVER_BALL, toBall * gain, SemanticButton.TACKLE, 80, duration, conf, "tackle at %.3f".format(d))
            }
            if (ts - lastPressTs > p.pressCooldownMs) {
                lastPressTs = ts
                return AgentAction(TacticalMode.RECOVER_BALL, toBall * gain, SemanticButton.PRESSURE, (duration * 0.9f).toInt(), duration, conf, "press ball carrier")
            }
            return AgentAction(TacticalMode.RECOVER_BALL, toBall * gain, SemanticButton.NONE, 0, duration, conf, "close down")
        }

        // Switch player (C button) when multiple teammates are tracked, nearest is far from the ball, and cooldown elapsed.
        if (obs.teammates.size >= 2 && d > 0.40f && ts - lastSwitchTs > p.switchCooldownMs) {
            lastSwitchTs = ts
            val toBall = (intercept(me, ball, obs.ball.velocity) - me).normalized()
            return AgentAction(TacticalMode.REPOSITION, toBall * gain, SemanticButton.SWITCH_PLAYER, 70, duration, conf,
                "switch player closer to ball (d=%.2f)".format(d))
        }

        // Goal-side position between ball and our goal.
        val goalSide = ball + (Vec2.OWN_GOAL - ball).normalized() * p.goalSideOffset
        val toTarget = goalSide - me
        val mode = if (d > 0.45f) TacticalMode.REPOSITION else TacticalMode.DEFEND
        val mag = if (toTarget.length() < 0.03f) 0.3f else 1f
        return AgentAction(mode, toTarget.normalized() * (mag * gain), SemanticButton.NONE, 0, duration, conf,
            if (mode == TacticalMode.REPOSITION) "recover shape goal-side" else "goal-side of ball")
    }

    private fun smoothSteer(raw: Vec2): Vec2 {
        val blended = if (lastMove.length() < 1e-3f) raw else (lastMove * 0.25f + raw * 0.75f).normalized() * raw.length()
        lastMove = blended
        return blended
    }

    private fun intercept(me: Vec2, ball: Vec2, v: Vec2): Vec2 {
        val t = (me.dist(ball) / 0.9f).coerceAtMost(0.6f) // seconds to reach, rough player speed
        return ball + v * t
    }

    companion object {
        fun distToSegment(p: Vec2, a: Vec2, b: Vec2): Float {
            val ab = b - a
            val l2 = ab.dot(ab)
            if (l2 < 1e-8f) return p.dist(a)
            val t = ((p - a).dot(ab) / l2).coerceIn(0f, 1f)
            return p.dist(a + ab * t)
        }
    }
}
