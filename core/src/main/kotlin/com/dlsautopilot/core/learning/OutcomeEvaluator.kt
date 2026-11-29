package com.dlsautopilot.core.learning

import com.dlsautopilot.core.model.GameObservation
import com.dlsautopilot.core.model.Possession
import com.dlsautopilot.core.policy.AgentAction
import com.dlsautopilot.core.policy.SemanticButton
import com.dlsautopilot.core.policy.TacticalMode
import kotlinx.serialization.Serializable

enum class OutcomeLabel { SUCCESS, FAILURE, NEUTRAL, UNOBSERVED }

/** A decision plus the observable context before and after it (what gets persisted). */
@Serializable
data class EvaluatedDecision(
    val ts: Long,
    val mode: TacticalMode,
    val moveX: Float,
    val moveY: Float,
    val button: SemanticButton,
    val durationMs: Int,
    val confidence: Float,
    val ballX: Float?,
    val ballY: Float?,
    val ballConf: Float,
    val possessionBefore: Possession,
    val possessionConf: Float,
    val ballXAfter: Float?,
    val ballYAfter: Float?,
    val possessionAfter: Possession,
    val scoreDeltaOurs: Int?,
    val scoreDeltaTheirs: Int?,
    val outcome: OutcomeLabel,
    val reward: Float?,
    val reason: String,
    val teammates: Int,
    val opponents: Int,
)

/**
 * Labels each decision once [windowMs] of later observations are available. Only observable
 * quantities are used: ball movement on the minimap, possession label changes, score changes read by
 * OCR. If the relevant observations are missing, the label is UNOBSERVED and no reward is assigned.
 */
class OutcomeEvaluator(private val windowMs: Long = 1500, private val maxPending: Int = 64) {

    private class Pending(val action: AgentAction, val obs: GameObservation)

    private val pending = ArrayDeque<Pending>()

    fun onDecision(action: AgentAction, obs: GameObservation) {
        if (action.mode == TacticalMode.UNCERTAIN) return
        pending.addLast(Pending(action, obs))
        while (pending.size > maxPending) pending.removeFirst()
    }

    /** Returns the decisions whose evaluation window closed at this observation. */
    fun onObservation(now: GameObservation): List<EvaluatedDecision> {
        val out = ArrayList<EvaluatedDecision>()
        while (pending.isNotEmpty() && now.timestampMs - pending.first().obs.timestampMs >= windowMs) {
            val p = pending.removeFirst()
            out += evaluate(p.action, p.obs, now)
        }
        return out
    }

    /** Flushes pending decisions (e.g. on stop) as UNOBSERVED: not enough future evidence. */
    fun flush(): List<EvaluatedDecision> {
        val out = pending.map { evaluate(it.action, it.obs, null) }
        pending.clear()
        return out
    }

    fun evaluate(a: AgentAction, before: GameObservation, after: GameObservation?): EvaluatedDecision {
        val bb = before.ball.takeIf { it.valid }
        val ba = after?.ball?.takeIf { it.valid }
        val pb = before.possession.possession
        val pa = after?.possession?.takeIf { it.confidence > 0.3f }?.possession ?: Possession.UNKNOWN
        val sdo = if (before.score != null && after?.score != null) after.score.ours - before.score.ours else null
        val sdt = if (before.score != null && after?.score != null) after.score.theirs - before.score.theirs else null
        val dy = if (bb != null && ba != null) ba.position.y - bb.position.y else null

        var label = OutcomeLabel.UNOBSERVED
        var reward: Float? = null
        if (after != null && (pa != Possession.UNKNOWN || sdo != null)) {
            var r = 0f
            if (sdo != null && sdo > 0) r += 3f
            if (sdt != null && sdt > 0) r -= 3f
            when (a.mode) {
                TacticalMode.ATTACK, TacticalMode.APPROACH_GOAL, TacticalMode.SUPPORT_ATTACK, TacticalMode.PASS, TacticalMode.SHOOT -> {
                    if (pa == Possession.THEIRS) r -= 1f
                    if (dy != null && pa != Possession.THEIRS) r += dy.coerceIn(-0.5f, 0.5f) * 2f
                }
                TacticalMode.DEFEND, TacticalMode.RECOVER_BALL, TacticalMode.REPOSITION -> {
                    if (pb != Possession.OURS && pa == Possession.OURS) r += 1f
                    if (dy != null && pa != Possession.OURS) r += dy.coerceIn(-0.5f, 0.5f) * 0.5f
                }
                TacticalMode.UNCERTAIN -> Unit
            }
            reward = r
            label = when {
                a.mode == TacticalMode.SHOOT -> if (sdo != null && sdo > 0) OutcomeLabel.SUCCESS else if (pa == Possession.THEIRS) OutcomeLabel.FAILURE else OutcomeLabel.NEUTRAL
                a.mode == TacticalMode.PASS -> if (pa == Possession.OURS) OutcomeLabel.SUCCESS else if (pa == Possession.THEIRS) OutcomeLabel.FAILURE else OutcomeLabel.NEUTRAL
                r > 0.15f -> OutcomeLabel.SUCCESS
                r < -0.15f -> OutcomeLabel.FAILURE
                else -> OutcomeLabel.NEUTRAL
            }
        }
        return EvaluatedDecision(
            ts = before.timestampMs, mode = a.mode, moveX = a.move.x, moveY = a.move.y, button = a.button,
            durationMs = a.durationMs, confidence = a.confidence,
            ballX = bb?.position?.x, ballY = bb?.position?.y, ballConf = before.ball.confidence,
            possessionBefore = pb, possessionConf = before.possession.confidence,
            ballXAfter = ba?.position?.x, ballYAfter = ba?.position?.y, possessionAfter = pa,
            scoreDeltaOurs = sdo, scoreDeltaTheirs = sdt, outcome = label, reward = reward, reason = a.reason,
            teammates = before.teammates.size, opponents = before.opponents.size,
        )
    }

    fun reset() = pending.clear()
}
