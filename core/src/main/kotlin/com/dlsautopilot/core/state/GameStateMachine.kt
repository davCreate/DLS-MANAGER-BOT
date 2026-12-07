package com.dlsautopilot.core.state

import com.dlsautopilot.core.vision.HudText

enum class GameState { IDLE, APP_DETECTED, MAIN_MENU, MATCH_LOADING, PLAYING, HALF_TIME, MATCH_FINISHED, PAUSED, UNKNOWN, ERROR }

/** Evidence gathered for one processed frame. */
data class FrameCues(
    val timestampMs: Long,
    /** null = unknown (accessibility not reporting), true/false = DLS window in foreground. */
    val gameForeground: Boolean?,
    val captureOk: Boolean,
    val minimapValid: Boolean,
    val minimapConfidence: Float,
    /** The B button label patch has texture (button drawn on screen). */
    val bButtonVisible: Boolean,
    /** Frame is almost uniform (black/white transition, loading screen). */
    val frameUniform: Boolean,
    /** OCR cues; may come from an older frame, see [ocrTimestampMs]. */
    val ocrCues: Set<HudText.Cue> = emptySet(),
    val ocrTimestampMs: Long = 0,
)

data class StateSnapshot(
    val state: GameState,
    val confidence: Float,
    val reason: String,
    val sinceMs: Long,
    /** Online play was detected recently: the agent must not act. */
    val onlineBlocked: Boolean,
) {
    /** The only condition under which gameplay input is allowed. */
    fun allowsGameplay(minConfidence: Float) = state == GameState.PLAYING && confidence >= minConfidence && !onlineBlocked
}

/**
 * Hysteretic game-state machine. Entering PLAYING needs several consistent frames; leaving it needs
 * only [exitFrames] so the agent stops quickly when the screen stops looking like gameplay.
 * OCR cues are trusted for [ocrTtlMs]. Online cues block the agent for [onlineBlockMs].
 */
class GameStateMachine(
    private val enterFrames: Int = 4,
    private val exitFrames: Int = 2,
    private val ocrTtlMs: Long = 2500,
    private val onlineBlockMs: Long = 60_000,
    private val errorRecoveryFrames: Int = 3,
) {
    private var state = GameState.IDLE
    private var since = 0L
    private var playingVotes = 0
    private var nonPlayingVotes = 0
    private var okFrames = 0
    private var onlineUntil = 0L
    private var lastReason = "start"
    private var confidence = 0f

    val current get() = snapshot(lastTsSeen)
    private var lastTsSeen = 0L

    fun reset() {
        state = GameState.IDLE
        playingVotes = 0
        nonPlayingVotes = 0
        okFrames = 0
        confidence = 0f
        lastReason = "reset"
    }

    fun onCaptureError(ts: Long, reason: String): StateSnapshot {
        set(GameState.ERROR, ts, 1f, reason)
        okFrames = 0
        playingVotes = 0
        return snapshot(ts)
    }

    fun update(c: FrameCues): StateSnapshot {
        lastTsSeen = c.timestampMs
        val ts = c.timestampMs
        if (!c.captureOk) return onCaptureError(ts, "capture unavailable")
        if (state == GameState.ERROR) {
            if (++okFrames < errorRecoveryFrames) return snapshot(ts)
            set(GameState.UNKNOWN, ts, 0.3f, "recovered from error")
        }
        val cues = if (ts - c.ocrTimestampMs <= ocrTtlMs) c.ocrCues else emptySet()
        if (HudText.Cue.ONLINE in cues) onlineUntil = ts + onlineBlockMs

        if (c.gameForeground == false) {
            playingVotes = 0
            set(GameState.IDLE, ts, 1f, "game not in foreground")
            return snapshot(ts)
        }

        val gameplayLook = c.minimapValid && c.bButtonVisible && c.minimapConfidence > 0.15f
        val (target, conf, reason) = when {
            HudText.Cue.PAUSED in cues && !c.bButtonVisible -> Triple(GameState.PAUSED, 0.9f, "pause menu text")
            HudText.Cue.FULL_TIME in cues -> Triple(GameState.MATCH_FINISHED, 0.9f, "full-time text")
            HudText.Cue.HALF_TIME in cues -> Triple(GameState.HALF_TIME, 0.9f, "half-time text")
            HudText.Cue.AD in cues -> Triple(GameState.UNKNOWN, 0.8f, "advert")
            gameplayLook -> Triple(GameState.PLAYING, (0.5f + 0.5f * c.minimapConfidence).coerceAtMost(1f), "minimap + B button")
            HudText.Cue.LOADING in cues || c.frameUniform -> Triple(GameState.MATCH_LOADING, 0.7f, if (c.frameUniform) "uniform frame" else "loading text")
            HudText.Cue.MENU in cues -> Triple(GameState.MAIN_MENU, 0.8f, "menu text")
            HudText.Cue.REPLAY in cues -> Triple(GameState.UNKNOWN, 0.6f, "replay")
            c.gameForeground == true && state == GameState.IDLE -> Triple(GameState.APP_DETECTED, 0.8f, "game in foreground")
            else -> Triple(GameState.UNKNOWN, 0.4f, "no gameplay evidence")
        }

        if (target == GameState.PLAYING) {
            playingVotes++
            nonPlayingVotes = 0
            if (state == GameState.PLAYING || playingVotes >= enterFrames) set(GameState.PLAYING, ts, conf, reason)
            else confidence = conf * playingVotes / enterFrames
        } else {
            nonPlayingVotes++
            playingVotes = 0
            if (state != GameState.PLAYING || nonPlayingVotes >= exitFrames || conf >= 0.85f) set(target, ts, conf, reason)
            else confidence *= 0.5f // still nominally PLAYING but no longer confident: blocks gameplay
        }
        return snapshot(ts)
    }

    private fun set(s: GameState, ts: Long, conf: Float, reason: String) {
        if (s != state) since = ts
        state = s
        confidence = conf
        lastReason = reason
    }

    private fun snapshot(ts: Long) = StateSnapshot(state, confidence, lastReason, since, ts < onlineUntil)
}
