package com.dlsautopilot.core.learning

import com.dlsautopilot.core.model.Possession
import com.dlsautopilot.core.policy.PolicyParams
import com.dlsautopilot.core.policy.SemanticButton
import com.dlsautopilot.core.policy.TacticalMode
import kotlinx.serialization.Serializable

/** Observable-only metrics over a set of evaluated decisions. Null = not observable in this data. */
@Serializable
data class PerformanceMetrics(
    val decisions: Int,
    val observedDecisions: Int,
    val possessionRetention: Float?,
    val passesAttempted: Int,
    val passesSuccessful: Int,
    val shots: Int,
    val goalsScored: Int?,
    val goalsConceded: Int?,
    val ballRecoveries: Int,
    val unproductiveMoves: Int,
    val repeatedIneffective: Int,
    val meanReward: Float?,
    val detectionReliability: Float?,
) {
    companion object {
        fun compute(d: List<EvaluatedDecision>, framesTotal: Int = 0, framesBallValid: Int = 0): PerformanceMetrics {
            val observed = d.filter { it.outcome != OutcomeLabel.UNOBSERVED }
            val attacking = observed.filter { it.possessionBefore == Possession.OURS }
            val retention = if (attacking.size >= 5) attacking.count { it.possessionAfter == Possession.OURS }.toFloat() / attacking.size else null
            val passes = observed.filter { it.mode == TacticalMode.PASS }
            val shots = d.count { it.mode == TacticalMode.SHOOT }
            val scoreKnown = d.filter { it.scoreDeltaOurs != null }
            val goalsFor = if (scoreKnown.isEmpty()) null else goalsFromDeltas(d) { it.scoreDeltaOurs }
            val goalsAgainst = if (scoreKnown.isEmpty()) null else goalsFromDeltas(d) { it.scoreDeltaTheirs }
            val recoveries = observed.count { it.possessionBefore == Possession.THEIRS && it.possessionAfter == Possession.OURS }
            val unproductive = observed.count {
                (it.mode == TacticalMode.ATTACK || it.mode == TacticalMode.APPROACH_GOAL) &&
                    it.possessionAfter == Possession.OURS && it.ballY != null && it.ballYAfter != null &&
                    kotlin.math.abs(it.ballYAfter - it.ballY) < 0.01f
            }
            var repeated = 0
            var run = 0
            var lastMode: TacticalMode? = null
            for (e in observed) {
                if (e.outcome == OutcomeLabel.FAILURE && e.mode == lastMode) run++ else run = if (e.outcome == OutcomeLabel.FAILURE) 1 else 0
                if (run == 3) repeated++
                lastMode = e.mode
            }
            val rewards = observed.mapNotNull { it.reward }
            return PerformanceMetrics(
                decisions = d.size,
                observedDecisions = observed.size,
                possessionRetention = retention,
                passesAttempted = passes.size,
                passesSuccessful = passes.count { it.outcome == OutcomeLabel.SUCCESS },
                shots = shots,
                goalsScored = goalsFor,
                goalsConceded = goalsAgainst,
                ballRecoveries = recoveries,
                unproductiveMoves = unproductive,
                repeatedIneffective = repeated,
                meanReward = if (rewards.isEmpty()) null else rewards.average().toFloat(),
                detectionReliability = if (framesTotal > 0) framesBallValid.toFloat() / framesTotal else null,
            )
        }

        // Windows overlap (each decision looks 1.5 s ahead), so count goal events by de-duplicating in time.
        private fun goalsFromDeltas(d: List<EvaluatedDecision>, f: (EvaluatedDecision) -> Int?): Int {
            var goals = 0
            var lastGoalTs = Long.MIN_VALUE / 2
            for (e in d.sortedBy { it.ts }) {
                val delta = f(e) ?: continue
                if (delta > 0 && e.ts - lastGoalTs > 5000) {
                    goals += delta
                    lastGoalTs = e.ts
                }
            }
            return goals
        }
    }
}

@Serializable
data class ParamChange(val name: String, val from: String, val to: String, val evidence: String)

@Serializable
data class LearningUpdate(
    val params: PolicyParams,
    val changes: List<ParamChange>,
    val samplesUsed: Int,
    val note: String,
) {
    val changed get() = changes.isNotEmpty()
}

/**
 * Interpretable, bounded adaptation of [PolicyParams] from evaluated experience. This is statistics
 * plus rule-based parameter updates, not neural-network training. Each rule needs a minimum number
 * of observed samples, moves a parameter by a small step and records the evidence.
 */
class AdaptiveLearner(private val minSamples: Int = 12) {

    fun update(current: PolicyParams, experience: List<EvaluatedDecision>): LearningUpdate {
        val obs = experience.filter { it.outcome != OutcomeLabel.UNOBSERVED }
        var p = current
        val changes = ArrayList<ParamChange>()
        fun change(name: String, from: Any, to: Any, evidence: String) {
            if (from.toString() != to.toString()) changes += ParamChange(name, from.toString(), to.toString(), evidence)
        }

        // Shooting: shots that only give the ball away -> require a better position.
        val shots = obs.filter { it.mode == TacticalMode.SHOOT }
        if (shots.size >= minSamples) {
            val goals = shots.count { it.outcome == OutcomeLabel.SUCCESS }
            val lost = shots.count { it.possessionAfter == Possession.THEIRS }
            val goalRate = goals.toFloat() / shots.size
            val ev = "$goals goals, $lost lost of ${shots.size} shots"
            if (goalRate < 0.05f && lost > shots.size / 2) {
                val n = (p.shootMinY + 0.03f).coerceAtMost(0.85f); change("shootMinY", p.shootMinY, n, ev); p = p.copy(shootMinY = n)
                val x = (p.shootMaxAbsX - 0.02f).coerceAtLeast(0.2f); change("shootMaxAbsX", p.shootMaxAbsX, x, ev); p = p.copy(shootMaxAbsX = x)
            } else if (goalRate > 0.2f) {
                val n = (p.shootMinY - 0.02f).coerceAtLeast(0.4f); change("shootMinY", p.shootMinY, n, ev); p = p.copy(shootMinY = n)
            }
        }

        // Passing.
        val passes = obs.filter { it.mode == TacticalMode.PASS && it.outcome != OutcomeLabel.NEUTRAL }
        if (passes.size >= minSamples) {
            val rate = passes.count { it.outcome == OutcomeLabel.SUCCESS }.toFloat() / passes.size
            val ev = "pass success %.0f%% of %d".format(rate * 100, passes.size)
            if (rate < 0.4f) {
                val n = (p.passPreference - 0.1f).coerceAtLeast(0f); change("passPreference", p.passPreference, n, ev); p = p.copy(passPreference = n)
                val c = (p.passLaneClearance + 0.01f).coerceAtMost(0.15f); change("passLaneClearance", p.passLaneClearance, c, ev); p = p.copy(passLaneClearance = c)
            } else if (rate > 0.7f) {
                val n = (p.passPreference + 0.05f).coerceAtMost(1f); change("passPreference", p.passPreference, n, ev); p = p.copy(passPreference = n)
            }
        }

        // Dribbling: losing the ball often -> avoid opponents harder; keeping it -> longer commands.
        val dribbles = obs.filter { (it.mode == TacticalMode.ATTACK || it.mode == TacticalMode.APPROACH_GOAL) && it.possessionAfter != Possession.UNKNOWN }
        if (dribbles.size >= minSamples) {
            val lossRate = dribbles.count { it.possessionAfter == Possession.THEIRS }.toFloat() / dribbles.size
            val progress = dribbles.mapNotNull { e -> if (e.ballY != null && e.ballYAfter != null) e.ballYAfter - e.ballY else null }
            val meanProgress = if (progress.isEmpty()) 0f else progress.average().toFloat()
            val ev = "dribble loss %.0f%%, mean dy %.3f, n=%d".format(lossRate * 100, meanProgress, dribbles.size)
            if (lossRate > 0.45f) {
                val w = (p.avoidWeight + 0.1f).coerceAtMost(1.5f); change("avoidWeight", p.avoidWeight, w, ev); p = p.copy(avoidWeight = w)
                val r = (p.avoidRadius + 0.02f).coerceAtMost(0.35f); change("avoidRadius", p.avoidRadius, r, ev); p = p.copy(avoidRadius = r)
                val d = (p.durationScale - 0.05f).coerceAtLeast(0.5f); change("durationScale", p.durationScale, d, ev); p = p.copy(durationScale = d)
            } else if (lossRate < 0.2f && meanProgress > 0.02f) {
                val d = (p.durationScale + 0.05f).coerceAtMost(2f); change("durationScale", p.durationScale, d, ev); p = p.copy(durationScale = d)
            }
            val stuck = dribbles.count { e -> e.ballY != null && e.ballYAfter != null && kotlin.math.abs(e.ballYAfter - e.ballY) < 0.01f && e.possessionAfter == Possession.OURS }
            if (stuck.toFloat() / dribbles.size > 0.25f) {
                val ev2 = "$stuck of ${dribbles.size} dribbles made no progress"
                val t = (p.stuckTurnDeg + 5f).coerceAtMost(70f); change("stuckTurnDeg", p.stuckTurnDeg, t, ev2); p = p.copy(stuckTurnDeg = t)
                val win = (p.stuckWindowMs - 200).coerceAtLeast(1200); change("stuckWindowMs", p.stuckWindowMs, win, ev2); p = p.copy(stuckWindowMs = win)
            }
        }

        // Pressing and tackling: recovery rate.
        fun recoveryRate(b: SemanticButton): Pair<Float, Int>? {
            val xs = obs.filter { it.button == b && it.possessionBefore == Possession.THEIRS && it.possessionAfter != Possession.UNKNOWN }
            if (xs.size < minSamples) return null
            return xs.count { it.possessionAfter == Possession.OURS }.toFloat() / xs.size to xs.size
        }
        recoveryRate(SemanticButton.PRESSURE)?.let { (rate, n) ->
            val ev = "pressure recovery %.0f%% of %d".format(rate * 100, n)
            if (rate < 0.15f) {
                val c = (p.pressCooldownMs + 200).coerceAtMost(3000); change("pressCooldownMs", p.pressCooldownMs, c, ev); p = p.copy(pressCooldownMs = c)
            } else if (rate > 0.35f) {
                val c = (p.pressCooldownMs - 100).coerceAtLeast(300); change("pressCooldownMs", p.pressCooldownMs, c, ev); p = p.copy(pressCooldownMs = c)
            }
        }
        recoveryRate(SemanticButton.TACKLE)?.let { (rate, n) ->
            val ev = "tackle recovery %.0f%% of %d".format(rate * 100, n)
            if (rate < 0.2f) {
                val c = (p.tackleCooldownMs + 500).coerceAtMost(6000); change("tackleCooldownMs", p.tackleCooldownMs, c, ev); p = p.copy(tackleCooldownMs = c)
                val r = (p.tackleRadius - 0.005f).coerceAtLeast(0.02f); change("tackleRadius", p.tackleRadius, r, ev); p = p.copy(tackleRadius = r)
            }
        }

        val note = if (changes.isEmpty()) {
            if (obs.size < minSamples) "not enough observed decisions (${obs.size} < $minSamples)" else "no rule triggered"
        } else "${changes.size} bounded parameter adjustments"
        return LearningUpdate(p.clamp(), changes, obs.size, note)
    }
}
