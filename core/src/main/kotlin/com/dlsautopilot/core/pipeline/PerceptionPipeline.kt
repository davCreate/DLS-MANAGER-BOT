package com.dlsautopilot.core.pipeline

import com.dlsautopilot.core.calibration.CalibrationProfile
import com.dlsautopilot.core.image.RgbImage
import com.dlsautopilot.core.model.GameObservation
import com.dlsautopilot.core.model.MinimapObservation
import com.dlsautopilot.core.model.Possession
import com.dlsautopilot.core.model.PossessionEstimate
import com.dlsautopilot.core.model.Score
import com.dlsautopilot.core.model.Team
import com.dlsautopilot.core.state.FrameCues
import com.dlsautopilot.core.tracking.KalmanBallTracker
import com.dlsautopilot.core.tracking.PossessionFilter
import com.dlsautopilot.core.vision.HudText
import com.dlsautopilot.core.vision.MinimapAnalyzer
import com.dlsautopilot.core.vision.PossessionClassifier

/** Latest OCR result, produced asynchronously and at a lower rate than frames. */
data class OcrSnapshot(
    val timestampMs: Long,
    val cues: Set<HudText.Cue>,
    val score: HudText.ParsedScore?,
    val bLabelText: String?,
)

data class PerceptionResult(
    val observation: GameObservation,
    val cues: FrameCues,
    val minimap: MinimapObservation,
    val minimapImage: RgbImage,
    val possessionRaw: PossessionClassifier.Result,
    val processingMs: Long,
)

/**
 * Turns one captured frame (any resolution, landscape) into a [GameObservation] plus state-machine
 * cues. Pure Kotlin: the Android layer only converts the screen buffer into an [RgbImage].
 */
class PerceptionPipeline(
    private val possessionClassifier: PossessionClassifier,
    private val minimapAnalyzer: MinimapAnalyzer = MinimapAnalyzer(),
) {
    private val ballTracker = KalmanBallTracker()
    private val possessionFilter = PossessionFilter()
    private var frameIndex = 0L

    fun reset() {
        ballTracker.reset()
        possessionFilter.reset()
        minimapAnalyzer.reset()
        frameIndex = 0
    }

    val teamColorsStable get() = minimapAnalyzer.teamModel.stable

    fun process(
        frame: RgbImage,
        ts: Long,
        cal: CalibrationProfile,
        ocr: OcrSnapshot?,
        gameForeground: Boolean?,
        ocrTtlMs: Long = 2500,
    ): PerceptionResult {
        val t0 = System.nanoTime()
        val w = frame.width
        val h = frame.height
        frameIndex++

        // 1. Minimap.
        val mm = cal.minimap
        val mmImg = frame.resampleRect(mm.left * w, mm.top * h, mm.right * w, mm.bottom * h, MinimapAnalyzer.CANON_W, MinimapAnalyzer.CANON_H)
        val minimap = minimapAnalyzer.analyze(mmImg)

        // 2. Ball tracking (Kalman).
        val ball = ballTracker.update(ts, minimap.ball?.position, minimap.ball?.confidence ?: 0f)

        // 3. Teams (only trusted once the colour model is stable).
        val stable = minimap.teamColorsStable
        val mates = if (stable) minimap.players.filter { it.team == Team.OURS } else emptyList()
        val opps = if (stable) minimap.players.filter { it.team == Team.THEIRS } else emptyList()

        // 4. Possession: B-button label template, OCR label, then minimap proximity fallback.
        val b = cal.buttonB.toPx(w, h)
        val patch = possessionClassifier.extractPatch(frame, b.x, b.y, cal.buttonBRadius * h)
        val raw = possessionClassifier.classifyPatch(patch, ts)
        val ocrFresh = ocr != null && ts - ocr.timestampMs <= ocrTtlMs
        var est = raw.estimate
        if (est.possession == Possession.UNKNOWN && ocrFresh && ocr?.bLabelText != null) {
            val p = com.dlsautopilot.core.vision.ButtonLabelKeywords.classify(ocr.bLabelText)
            if (p != Possession.UNKNOWN) est = PossessionEstimate(p, 0.7f, "ocr-label", ts)
        }
        if (est.possession == Possession.UNKNOWN && ball.valid && stable) {
            val nm = mates.minByOrNull { it.position.dist(ball.position) }
            val no = opps.minByOrNull { it.position.dist(ball.position) }
            val dm = nm?.position?.dist(ball.position) ?: 9f
            val dn = no?.position?.dist(ball.position) ?: 9f
            est = when {
                dm < 0.05f && dn > 0.10f -> PossessionEstimate(Possession.OURS, 0.45f, "minimap", ts)
                dn < 0.05f && dm > 0.10f -> PossessionEstimate(Possession.THEIRS, 0.45f, "minimap", ts)
                dm > 0.15f && dn > 0.15f -> PossessionEstimate(Possession.LOOSE, 0.4f, "minimap", ts)
                else -> est
            }
        }
        val possession = possessionFilter.update(est)

        // 5. Score (only when OCR read exactly one "N - N" recently). Left score = home side; we
        // cannot know which side is ours from text alone, so the user team side is configurable in
        // the app; here the left number is reported as "ours" and the app swaps when configured.
        val score = if (ocrFresh && ocr?.score != null) Score(ocr.score.left, ocr.score.right, 0.8f, ocr.timestampMs) else null

        val (_, std) = frame.meanAndStdLuma(step = 7)
        val cues = FrameCues(
            timestampMs = ts,
            gameForeground = gameForeground,
            captureOk = true,
            minimapValid = minimap.valid,
            minimapConfidence = minimap.confidence,
            bButtonVisible = raw.patchContrast >= 4f,
            frameUniform = std < 6f,
            ocrCues = if (ocrFresh) ocr!!.cues else emptySet(),
            ocrTimestampMs = ocr?.timestampMs ?: 0,
        )
        val detConf = (minimap.confidence * 0.6f + possession.confidence * 0.2f + ball.confidence * 0.2f).coerceIn(0f, 1f)
        val obs = GameObservation(
            timestampMs = ts, frameIndex = frameIndex, ball = ball, teammates = mates, opponents = opps,
            possession = possession, score = score, minimapValid = minimap.valid,
            hudVisible = cues.bButtonVisible, detectionConfidence = detConf, boxes = minimap.boxes,
        )
        return PerceptionResult(obs, cues, minimap, mmImg, raw, (System.nanoTime() - t0) / 1_000_000)
    }
}
