package com.dlsautopilot.core.policy

import com.dlsautopilot.core.model.GameObservation
import com.dlsautopilot.core.model.Vec2
import kotlinx.serialization.Serializable

enum class TacticalMode { ATTACK, DEFEND, RECOVER_BALL, SUPPORT_ATTACK, APPROACH_GOAL, SHOOT, PASS, REPOSITION, UNCERTAIN }

/** Football meaning of a button press; mapped to a physical button by [ButtonMapping]. */
enum class SemanticButton { NONE, PASS, SHOOT, THROUGH_BALL, CROSS, PRESSURE, TACKLE, SWITCH_PLAYER }

enum class PhysicalButton { NONE, A, B, C }

/**
 * One decision. [move] is a joystick vector in pitch coordinates (length <= 1, +y = towards the
 * opponent goal = up on the joystick). [buttonHoldMs] is how long the button is held (shot power).
 */
@Serializable
data class AgentAction(
    val mode: TacticalMode,
    val move: Vec2,
    val button: SemanticButton,
    val buttonHoldMs: Int,
    val durationMs: Int,
    val confidence: Float,
    val reason: String,
) {
    val isRelease get() = move.length() < 1e-3f && button == SemanticButton.NONE

    companion object {
        fun release(reason: String) = AgentAction(TacticalMode.UNCERTAIN, Vec2.ZERO, SemanticButton.NONE, 0, 0, 0f, reason)
    }
}

/** User-facing settings that influence the policy (from the overlay). */
@Serializable
data class UserTuning(
    /** 0..1: how readily the agent presses, tackles and shoots. */
    val aggressiveness: Float = 0.5f,
    /** 0.3..1: joystick magnitude multiplier. */
    val movementSensitivity: Float = 1f,
    /** Base duration of a movement command. */
    val actionDurationMs: Int = 250,
    /** Below this possession / detection confidence the agent does not commit to a tactical mode. */
    val confidenceThreshold: Float = 0.45f,
)

/**
 * Interpretable parameters adapted by the learning engine. Every field is bounded by [clamp]; the
 * baseline values are the defaults and are never modified in place (see policy versioning).
 */
@Serializable
data class PolicyParams(
    val shootMinY: Float = 0.62f,
    val shootMaxAbsX: Float = 0.42f,
    val shotHoldMs: Int = 320,
    val passPressureRadius: Float = 0.14f,
    val passLaneClearance: Float = 0.08f,
    val avoidRadius: Float = 0.22f,
    val avoidWeight: Float = 0.6f,
    val pressRadius: Float = 0.16f,
    val pressCooldownMs: Int = 900,
    val tackleRadius: Float = 0.05f,
    val tackleCooldownMs: Int = 2500,
    val goalSideOffset: Float = 0.10f,
    val stuckWindowMs: Int = 2500,
    val stuckMinProgress: Float = 0.05f,
    val stuckTurnDeg: Float = 35f,
    /** Relative preference of PASS vs keep dribbling under pressure (0..1). */
    val passPreference: Float = 0.5f,
    /** Relative preference of lofted CROSS / switch of play (C button) from wide/deep zones (0..1). */
    val crossPreference: Float = 0.4f,
    /** Cooldown between defensive player switches (C button) in ms. */
    val switchCooldownMs: Int = 1400,
    /** Multiplier on the user action duration (adapted). */
    val durationScale: Float = 1f,
) {
    fun clamp() = copy(
        shootMinY = shootMinY.coerceIn(0.40f, 0.85f),
        shootMaxAbsX = shootMaxAbsX.coerceIn(0.20f, 0.60f),
        shotHoldMs = shotHoldMs.coerceIn(150, 600),
        passPressureRadius = passPressureRadius.coerceIn(0.06f, 0.25f),
        passLaneClearance = passLaneClearance.coerceIn(0.04f, 0.15f),
        avoidRadius = avoidRadius.coerceIn(0.10f, 0.35f),
        avoidWeight = avoidWeight.coerceIn(0f, 1.5f),
        pressRadius = pressRadius.coerceIn(0.08f, 0.30f),
        pressCooldownMs = pressCooldownMs.coerceIn(300, 3000),
        tackleRadius = tackleRadius.coerceIn(0.02f, 0.10f),
        tackleCooldownMs = tackleCooldownMs.coerceIn(1000, 6000),
        goalSideOffset = goalSideOffset.coerceIn(0.03f, 0.25f),
        stuckWindowMs = stuckWindowMs.coerceIn(1200, 5000),
        stuckMinProgress = stuckMinProgress.coerceIn(0.02f, 0.15f),
        stuckTurnDeg = stuckTurnDeg.coerceIn(15f, 70f),
        passPreference = passPreference.coerceIn(0f, 1f),
        crossPreference = crossPreference.coerceIn(0f, 1f),
        switchCooldownMs = switchCooldownMs.coerceIn(600, 4000),
        durationScale = durationScale.coerceIn(0.5f, 2f),
    )
}

/**
 * Policy interface. Implementations must be pure functions of the observation history they are fed
 * (no randomness, no I/O) so that they can be replayed and unit tested. Input execution is someone
 * else's job: a policy never touches Android APIs.
 */
interface Policy {
    val id: String
    fun decide(obs: GameObservation, tuning: UserTuning): AgentAction
    fun reset()
}

/** Maps semantic buttons to physical buttons. DLS default controls (configurable in settings). */
@Serializable
data class ButtonMapping(
    val pass: PhysicalButton = PhysicalButton.A,
    val shoot: PhysicalButton = PhysicalButton.B,
    val throughBall: PhysicalButton = PhysicalButton.A,
    val cross: PhysicalButton = PhysicalButton.C,
    val pressure: PhysicalButton = PhysicalButton.B,
    val tackle: PhysicalButton = PhysicalButton.A,
    val switchPlayer: PhysicalButton = PhysicalButton.C,
) {
    fun map(b: SemanticButton): PhysicalButton = when (b) {
        SemanticButton.NONE -> PhysicalButton.NONE
        SemanticButton.PASS -> pass
        SemanticButton.SHOOT -> shoot
        SemanticButton.THROUGH_BALL -> throughBall
        SemanticButton.CROSS -> cross
        SemanticButton.PRESSURE -> pressure
        SemanticButton.TACKLE -> tackle
        SemanticButton.SWITCH_PLAYER -> switchPlayer
    }
}
