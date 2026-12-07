package com.dlsautopilot.core.policy

import com.dlsautopilot.core.state.GameState
import com.dlsautopilot.core.vision.HudText
import kotlinx.serialization.Serializable

/**
 * Manager-mode tactical mentality.
 * AUTO dynamically adapts between DEFENSIVE, BALANCED, ATTACKING, and ALL_OUT_ATTACK based on
 * the live match scoreline and clock.
 */
@Serializable
enum class ManagerMentality {
    AUTO,
    DEFENSIVE,
    BALANCED,
    ATTACKING,
    ALL_OUT_ATTACK,
}

data class MatchContext(
    val scoreOurs: Int? = null,
    val scoreTheirs: Int? = null,
    val clockSec: Int? = null,
    val gameState: GameState = GameState.IDLE,
    val ocrCues: Set<HudText.Cue> = emptySet(),
)

data class TacticalDirective(
    val effectiveMentality: ManagerMentality,
    val adjustedTuning: UserTuning,
    val adjustedParams: PolicyParams,
    val staminaFactor: Float,
    val reason: String,
)

enum class ManagerScreenAction { NONE, TAP_CONTINUE }

/**
 * Sideline manager brain for DLS 27 offline mode:
 * - Translates scoreline + match clock into a live tactical mentality (when AUTO).
 * - Scales PolicyParams & UserTuning for attacking/defensive posture and late-game stamina.
 * - Decides when to auto-advance non-gameplay screens (HALF_TIME, MATCH_FINISHED) offline.
 */
class ManagerDirector(
    private val advanceDelayMs: Long = 2500L,
    private val advanceCooldownMs: Long = 4000L,
) {
    private var lastAdvanceTapAt = -1_000_000L

    fun reset() {
        lastAdvanceTapAt = -1_000_000L
    }

    fun direct(
        configured: ManagerMentality,
        baseTuning: UserTuning,
        baseParams: PolicyParams,
        ctx: MatchContext,
    ): TacticalDirective {
        val (mentality, reason) = resolveMentality(configured, ctx)
        val stamina = computeStaminaFactor(ctx.clockSec)

        val aggDelta: Float
        val shootYDelta: Float
        val passPrefDelta: Float
        val pressRadiusScale: Float
        val tackleCooldownScale: Float
        val goalSideDelta: Float

        when (mentality) {
            ManagerMentality.DEFENSIVE -> {
                aggDelta = -0.18f * stamina
                shootYDelta = 0.05f
                passPrefDelta = 0.10f
                pressRadiusScale = 0.85f
                tackleCooldownScale = 1.30f
                goalSideDelta = 0.03f
            }
            ManagerMentality.BALANCED, ManagerMentality.AUTO -> {
                aggDelta = 0f
                shootYDelta = 0f
                passPrefDelta = 0f
                pressRadiusScale = 1f * stamina
                tackleCooldownScale = 1f
                goalSideDelta = 0f
            }
            ManagerMentality.ATTACKING -> {
                aggDelta = 0.16f
                shootYDelta = -0.05f
                passPrefDelta = -0.05f
                pressRadiusScale = 1.15f
                tackleCooldownScale = 0.90f
                goalSideDelta = -0.02f
            }
            ManagerMentality.ALL_OUT_ATTACK -> {
                aggDelta = 0.30f
                shootYDelta = -0.10f
                passPrefDelta = -0.10f
                pressRadiusScale = 1.30f
                tackleCooldownScale = 0.80f
                goalSideDelta = -0.04f
            }
        }

        val tuned = baseTuning.copy(
            aggressiveness = (baseTuning.aggressiveness + aggDelta).coerceIn(0.1f, 1f),
        )
        val params = baseParams.copy(
            shootMinY = baseParams.shootMinY + shootYDelta,
            passPreference = baseParams.passPreference + passPrefDelta,
            pressRadius = baseParams.pressRadius * pressRadiusScale,
            tackleCooldownMs = (baseParams.tackleCooldownMs * tackleCooldownScale).toInt(),
            goalSideOffset = baseParams.goalSideOffset + goalSideDelta,
        ).clamp()

        return TacticalDirective(
            effectiveMentality = mentality,
            adjustedTuning = tuned,
            adjustedParams = params,
            staminaFactor = stamina,
            reason = reason,
        )
    }

    /**
     * Decides whether the manager should tap "Continue" on a non-playing screen (e.g. HALF_TIME,
     * MATCH_FINISHED, or KICK_OFF). Strictly refuses to act if [onlineBlocked] is true.
     */
    fun screenAction(
        state: GameState,
        sinceMs: Long,
        nowMs: Long,
        cues: Set<HudText.Cue>,
        onlineBlocked: Boolean,
        autoAdvanceEnabled: Boolean,
    ): ManagerScreenAction {
        if (!autoAdvanceEnabled || onlineBlocked) return ManagerScreenAction.NONE
        if (nowMs - sinceMs < advanceDelayMs) return ManagerScreenAction.NONE
        if (nowMs - lastAdvanceTapAt < advanceCooldownMs) return ManagerScreenAction.NONE

        val shouldTap = when (state) {
            GameState.HALF_TIME, GameState.MATCH_FINISHED -> true
            GameState.MAIN_MENU -> HudText.Cue.KICK_OFF in cues
            else -> false
        }
        if (!shouldTap) return ManagerScreenAction.NONE
        lastAdvanceTapAt = nowMs
        return ManagerScreenAction.TAP_CONTINUE
    }

    private fun resolveMentality(configured: ManagerMentality, ctx: MatchContext): Pair<ManagerMentality, String> {
        if (configured != ManagerMentality.AUTO) {
            return configured to "manual ${configured.name.lowercase()}"
        }
        val ours = ctx.scoreOurs
        val theirs = ctx.scoreTheirs
        val clock = ctx.clockSec
        if (ours == null || theirs == null) {
            return ManagerMentality.BALANCED to "auto: score unknown -> balanced"
        }
        val diff = ours - theirs
        val late = clock != null && clock >= 65 * 60
        val veryLate = clock != null && clock >= 75 * 60
        return when {
            diff <= -2 || (diff < 0 && late) -> ManagerMentality.ALL_OUT_ATTACK to "auto: trailing ($ours-$theirs) -> all-out attack"
            diff < 0 -> ManagerMentality.ATTACKING to "auto: trailing ($ours-$theirs) -> attacking"
            diff >= 1 && veryLate -> ManagerMentality.DEFENSIVE to "auto: protecting lead ($ours-$theirs late) -> defensive"
            diff >= 2 -> ManagerMentality.DEFENSIVE to "auto: comfortable lead ($ours-$theirs) -> defensive"
            else -> ManagerMentality.BALANCED to "auto: level/close ($ours-$theirs) -> balanced"
        }
    }

    private fun computeStaminaFactor(clockSec: Int?): Float {
        if (clockSec == null || clockSec < 60 * 60) return 1f
        val progress = ((clockSec - 60 * 60).toFloat() / (30 * 60)).coerceIn(0f, 1f)
        return 1f - 0.20f * progress
    }
}
