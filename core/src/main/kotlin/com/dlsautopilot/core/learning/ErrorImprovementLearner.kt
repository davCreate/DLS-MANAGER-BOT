package com.dlsautopilot.core.learning

import com.dlsautopilot.core.model.Possession
import com.dlsautopilot.core.policy.PolicyParams
import com.dlsautopilot.core.policy.SemanticButton
import com.dlsautopilot.core.policy.TacticalMode
import kotlinx.serialization.Serializable

@Serializable
data class ActionStat(
    val attempts: Int = 0,
    val errors: Int = 0,
    val emaReward: Float = 0f,
) {
    val errorRate: Float get() = if (attempts == 0) 0f else errors.toFloat() / attempts
}

/**
 * Lightweight contextual bandit table mapping (SituationKey, TacticalMode) -> ActionStat.
 * Updated via exponential moving average from observed outcomes and user error flags so the
 * policy avoids repeating mistakes in the same pitch situation.
 */
@Serializable
data class ContextualModel(
    val stats: Map<String, ActionStat> = emptyMap(),
) {
    fun record(situation: SituationKey, mode: TacticalMode, reward: Float, isError: Boolean, alpha: Float = 0.25f): ContextualModel {
        val k = key(situation, mode)
        val prev = stats[k]
        val next = if (prev == null) {
            ActionStat(attempts = 1, errors = if (isError) 1 else 0, emaReward = reward)
        } else {
            val ema = prev.emaReward * (1f - alpha) + reward * alpha
            ActionStat(
                attempts = prev.attempts + 1,
                errors = prev.errors + if (isError) 1 else 0,
                emaReward = ema,
            )
        }
        return copy(stats = stats + (k to next))
    }

    /**
     * Returns an avoidance penalty in [0f..1f] for taking [mode] in [situation].
     * Returns 0f until at least 3 samples exist for that situation-action pair.
     */
    fun penaltyFor(situation: SituationKey?, mode: TacticalMode): Float {
        if (situation == null) return 0f
        val st = stats[key(situation, mode)] ?: return 0f
        if (st.attempts < 3) return 0f
        val ratePenalty = ((st.errorRate - 0.35f) / 0.55f).coerceIn(0f, 1f)
        val rewardPenalty = ((-st.emaReward - 0.1f) / 1.2f).coerceIn(0f, 1f)
        return maxOf(ratePenalty, rewardPenalty)
    }

    fun statFor(situation: SituationKey, mode: TacticalMode): ActionStat? = stats[key(situation, mode)]

    fun worstEntries(limit: Int = 5): List<Pair<String, ActionStat>> =
        stats.entries
            .filter { it.value.attempts >= 3 && it.value.errors > 0 }
            .sortedByDescending { it.value.errorRate * 2f - it.value.emaReward }
            .take(limit)
            .map { it.key to it.value }

    companion object {
        fun key(situation: SituationKey, mode: TacticalMode): String = "${situation.wireKey()}|${mode.name}"
    }
}

@Serializable
data class ErrorImprovementResult(
    val params: PolicyParams,
    val model: ContextualModel,
    val changes: List<ParamChange>,
    val mistakeCounts: Map<MistakeType, Int>,
    val samplesUsed: Int,
    val note: String,
) {
    val improved: Boolean get() = changes.isNotEmpty() || mistakeCounts.values.sum() > 0
}

/**
 * Error-and-improvement learning engine:
 * 1. Diagnoses each observed decision into concrete [MistakeType]s via [ErrorAnalyzer].
 * 2. Updates the [ContextualModel] so repeated mistakes in a specific pitch/pressure situation
 *    are penalized immediately in live play.
 * 3. Applies bounded, evidence-backed [PolicyParams] adjustments whenever an error pattern
 *    exceeds [minErrorSamples] (or [minUserFlags] for explicit user "Mistake" feedback).
 */
class ErrorImprovementLearner(
    private val minErrorSamples: Int = 5,
    private val minUserFlags: Int = 2,
) {
    fun learn(
        currentParams: PolicyParams,
        currentModel: ContextualModel,
        experience: List<EvaluatedDecision>,
    ): ErrorImprovementResult {
        val observed = experience.filter { it.outcome != OutcomeLabel.UNOBSERVED || it.reason.startsWith("USER_FLAGGED", true) }
        var model = currentModel
        val counts = LinkedHashMap<MistakeType, Int>()
        val flaggedByMode = LinkedHashMap<TacticalMode, Int>()

        for (d in observed) {
            val diag = ErrorAnalyzer.classify(d)
            if (diag.mistake != MistakeType.NONE) {
                counts[diag.mistake] = (counts[diag.mistake] ?: 0) + 1
            }
            if (diag.mistake == MistakeType.USER_FLAGGED) {
                flaggedByMode[d.mode] = (flaggedByMode[d.mode] ?: 0) + 1
            }
            val sit = diag.situation
            if (sit != null && d.mode != TacticalMode.UNCERTAIN) {
                val r = if (diag.mistake == MistakeType.USER_FLAGGED) -2.5f else (d.reward ?: 0f)
                val isErr = diag.mistake != MistakeType.NONE
                model = model.record(sit, d.mode, r, isErr)
            }
        }

        var p = currentParams
        val changes = ArrayList<ParamChange>()
        fun change(name: String, from: Any, to: Any, evidence: String) {
            if (from.toString() != to.toString()) changes += ParamChange(name, from.toString(), to.toString(), evidence)
        }

        // 1. Bad shots -> tighten shooting zone, or if user flagged shots.
        val shots = observed.filter { it.mode == TacticalMode.SHOOT }
        val badShots = counts[MistakeType.BAD_SHOT] ?: 0
        val flaggedShots = flaggedByMode[TacticalMode.SHOOT] ?: 0
        if (shots.size >= minErrorSamples && badShots.toFloat() / shots.size > 0.55f || flaggedShots >= minUserFlags) {
            val ev = "error-fix: $badShots bad shots / ${shots.size}, $flaggedShots user-flagged"
            val ny = (p.shootMinY + 0.04f).coerceAtMost(0.85f); change("shootMinY", p.shootMinY, ny, ev); p = p.copy(shootMinY = ny)
            val nx = (p.shootMaxAbsX - 0.03f).coerceAtLeast(0.20f); change("shootMaxAbsX", p.shootMaxAbsX, nx, ev); p = p.copy(shootMaxAbsX = nx)
        } else if (shots.size >= minErrorSamples * 2) {
            val goals = shots.count { it.outcome == OutcomeLabel.SUCCESS }
            if (goals.toFloat() / shots.size > 0.25f) {
                val ev = "reward-boost: $goals/${shots.size} shots succeeded"
                val ny = (p.shootMinY - 0.02f).coerceAtLeast(0.40f); change("shootMinY", p.shootMinY, ny, ev); p = p.copy(shootMinY = ny)
            }
        }

        // 2. Turnover passes -> require clearer lanes, adjust pass vs cross balance.
        val passes = observed.filter { it.mode == TacticalMode.PASS }
        val turnovers = counts[MistakeType.TURNOVER_PASS] ?: 0
        val flaggedPasses = flaggedByMode[TacticalMode.PASS] ?: 0
        if (passes.size >= minErrorSamples && turnovers.toFloat() / passes.size > 0.50f || flaggedPasses >= minUserFlags) {
            val ev = "error-fix: $turnovers pass turnovers / ${passes.size}, $flaggedPasses user-flagged"
            val c = (p.passLaneClearance + 0.015f).coerceAtMost(0.15f); change("passLaneClearance", p.passLaneClearance, c, ev); p = p.copy(passLaneClearance = c)
            val pref = (p.passPreference - 0.08f).coerceAtLeast(0.1f); change("passPreference", p.passPreference, pref, ev); p = p.copy(passPreference = pref)
            val crosses = passes.filter { it.button == SemanticButton.CROSS }
            if (crosses.size >= 3 && crosses.count { it.outcome == OutcomeLabel.SUCCESS }.toFloat() / crosses.size > 0.5f) {
                val cp = (p.crossPreference + 0.08f).coerceAtMost(1f); change("crossPreference", p.crossPreference, cp, ev); p = p.copy(crossPreference = cp)
            }
        }

        // 3. Dispossessed dribbles -> increase opponent avoidance, encourage passing under pressure, shorten commands.
        val dribbles = observed.filter { it.mode == TacticalMode.ATTACK || it.mode == TacticalMode.APPROACH_GOAL }
        val dispossessed = counts[MistakeType.DISPOSSESSED_DRIBBLE] ?: 0
        val flaggedDribbles = (flaggedByMode[TacticalMode.ATTACK] ?: 0) + (flaggedByMode[TacticalMode.APPROACH_GOAL] ?: 0)
        if (dribbles.size >= minErrorSamples && dispossessed.toFloat() / dribbles.size > 0.40f || flaggedDribbles >= minUserFlags) {
            val ev = "error-fix: $dispossessed dispossessed / ${dribbles.size} dribbles, $flaggedDribbles user-flagged"
            val aw = (p.avoidWeight + 0.12f).coerceAtMost(1.5f); change("avoidWeight", p.avoidWeight, aw, ev); p = p.copy(avoidWeight = aw)
            val ar = (p.avoidRadius + 0.02f).coerceAtMost(0.35f); change("avoidRadius", p.avoidRadius, ar, ev); p = p.copy(avoidRadius = ar)
            val pp = (p.passPreference + 0.08f).coerceAtMost(1f); change("passPreference", p.passPreference, pp, ev); p = p.copy(passPreference = pp)
            val ds = (p.durationScale - 0.06f).coerceAtLeast(0.5f); change("durationScale", p.durationScale, ds, ev); p = p.copy(durationScale = ds)
        }

        // 4. Stuck in place -> sharpen anti-stuck turn angle and shorten detection window.
        val stuck = counts[MistakeType.STUCK_IN_PLACE] ?: 0
        if (dribbles.size >= minErrorSamples && stuck.toFloat() / dribbles.size > 0.25f) {
            val ev = "error-fix: stuck $stuck / ${dribbles.size} dribbles"
            val deg = (p.stuckTurnDeg + 6f).coerceAtMost(70f); change("stuckTurnDeg", p.stuckTurnDeg, deg, ev); p = p.copy(stuckTurnDeg = deg)
            val win = (p.stuckWindowMs - 250).coerceAtLeast(1200); change("stuckWindowMs", p.stuckWindowMs, win, ev); p = p.copy(stuckWindowMs = win)
        }

        // 5. Missed tackles / press -> slow down reckless tackles, encourage player switching (C).
        val defActions = observed.filter { it.button == SemanticButton.TACKLE || it.button == SemanticButton.PRESSURE }
        val missedDef = counts[MistakeType.MISSED_PRESS_OR_TACKLE] ?: 0
        val flaggedDef = (flaggedByMode[TacticalMode.RECOVER_BALL] ?: 0) + (flaggedByMode[TacticalMode.DEFEND] ?: 0)
        if (defActions.size >= minErrorSamples && missedDef.toFloat() / defActions.size > 0.65f || flaggedDef >= minUserFlags) {
            val ev = "error-fix: $missedDef missed defensive actions / ${defActions.size}, $flaggedDef user-flagged"
            val tc = (p.tackleCooldownMs + 500).coerceAtMost(6000); change("tackleCooldownMs", p.tackleCooldownMs, tc, ev); p = p.copy(tackleCooldownMs = tc)
            val sc = (p.switchCooldownMs - 200).coerceAtLeast(600); change("switchCooldownMs", p.switchCooldownMs, sc, ev); p = p.copy(switchCooldownMs = sc)
        }

        val totalMistakes = counts.values.sum()
        val note = when {
            changes.isNotEmpty() -> "error-improvement: ${changes.size} adjustments from $totalMistakes mistakes (${observed.size} samples)"
            observed.size < minErrorSamples -> "collecting samples (${observed.size} < $minErrorSamples); $totalMistakes mistakes logged"
            else -> "no error threshold crossed ($totalMistakes mistakes in ${observed.size} samples)"
        }
        return ErrorImprovementResult(p.clamp(), model, changes, counts, observed.size, note)
    }
}
