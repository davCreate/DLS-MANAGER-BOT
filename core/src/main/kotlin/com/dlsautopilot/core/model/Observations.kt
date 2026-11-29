package com.dlsautopilot.core.model

import kotlinx.serialization.Serializable

/** Every perceived quantity carries position, timestamp, confidence and validity. */
@Serializable
data class TrackedPoint(
    val position: Vec2,
    val velocity: Vec2 = Vec2.ZERO,
    val timestampMs: Long,
    val confidence: Float,
    val valid: Boolean,
) {
    companion object {
        fun invalid(ts: Long) = TrackedPoint(Vec2.ZERO, Vec2.ZERO, ts, 0f, false)
    }
}

enum class Team { OURS, THEIRS }

@Serializable
data class PlayerObservation(
    val position: Vec2,
    val team: Team,
    val confidence: Float,
)

enum class Possession { OURS, THEIRS, LOOSE, UNKNOWN }

@Serializable
data class PossessionEstimate(
    val possession: Possession,
    val confidence: Float,
    val source: String,
    val timestampMs: Long,
) {
    companion object {
        fun unknown(ts: Long) = PossessionEstimate(Possession.UNKNOWN, 0f, "none", ts)
    }
}

@Serializable
data class Score(val ours: Int, val theirs: Int, val confidence: Float, val timestampMs: Long)

/** Raw detection box in normalized frame coordinates, for the debug panel. */
@Serializable
data class DetectionBox(val label: String, val rect: NormRect, val confidence: Float)

@Serializable
data class BallCandidate(val position: Vec2, val confidence: Float, val radiusPx: Float)

/** Per-frame minimap interpretation in pitch coordinates. */
@Serializable
data class MinimapObservation(
    val valid: Boolean,
    val pitchFraction: Float,
    val ball: BallCandidate?,
    val players: List<PlayerObservation>,
    val teamColorsStable: Boolean,
    val confidence: Float,
    val boxes: List<DetectionBox>,
)

/** Fused, tracked view of the game used by the state machine and the policy. */
@Serializable
data class GameObservation(
    val timestampMs: Long,
    val frameIndex: Long,
    val ball: TrackedPoint,
    val teammates: List<PlayerObservation>,
    val opponents: List<PlayerObservation>,
    val possession: PossessionEstimate,
    val score: Score?,
    val minimapValid: Boolean,
    val hudVisible: Boolean,
    val detectionConfidence: Float,
    val boxes: List<DetectionBox> = emptyList(),
) {
    /** Teammate closest to the ball: proxy for the player the game auto-selects for us. */
    fun nearestTeammateToBall(): PlayerObservation? =
        if (!ball.valid) null else teammates.minByOrNull { it.position.dist(ball.position) }

    fun nearestOpponentTo(p: Vec2): PlayerObservation? = opponents.minByOrNull { it.position.dist(p) }
}
