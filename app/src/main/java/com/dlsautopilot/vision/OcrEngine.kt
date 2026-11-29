package com.dlsautopilot.vision

import android.graphics.Bitmap
import android.util.Log
import com.dlsautopilot.core.calibration.CalibrationProfile
import com.dlsautopilot.core.image.RgbImage
import com.dlsautopilot.core.pipeline.OcrSnapshot
import com.dlsautopilot.core.vision.HudText
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.hypot

/**
 * Bundled ML Kit text recognition (fully on-device, no network). At most one request in flight;
 * new frames are skipped while busy, so OCR never backs up the perception loop.
 * The result is a cache read by the pipeline with a time-to-live.
 */
class OcrEngine {
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val busy = AtomicBoolean(false)

    @Volatile var latest: OcrSnapshot? = null
        private set
    @Volatile var lastText: String = ""
        private set
    @Volatile var lastLatencyMs: Long = 0
        private set
    @Volatile var failures = 0
        private set

    /** Copies [img] (the caller may recycle it right after) and recognises asynchronously. */
    fun submit(img: RgbImage, ts: Long, cal: CalibrationProfile, ourScoreOnRight: Boolean) {
        if (!busy.compareAndSet(false, true)) return
        val bmp = try {
            Bitmap.createBitmap(img.pixels, img.width, img.height, Bitmap.Config.ARGB_8888)
        } catch (t: Throwable) {
            busy.set(false); return
        }
        val w = img.width
        val h = img.height
        val t0 = System.currentTimeMillis()
        recognizer.process(InputImage.fromBitmap(bmp, 0))
            .addOnSuccessListener { text ->
                val full = text.text
                val top = StringBuilder()
                val bx = cal.buttonB.x * w
                val by = cal.buttonB.y * h
                val br = cal.buttonBRadius * h
                val near = StringBuilder()
                for (block in text.textBlocks) {
                    val r = block.boundingBox ?: continue
                    if (r.centerY() < h * 0.12f) top.append(block.text).append(' ')
                    if (hypot(r.exactCenterX() - bx, r.exactCenterY() - by) < br * 1.6f) near.append(block.text).append(' ')
                }
                var score = HudText.parseScore(top.toString())
                if (score != null && ourScoreOnRight) score = HudText.ParsedScore(score.right, score.left)
                latest = OcrSnapshot(ts, HudText.cues(full), score, near.toString().trim().ifEmpty { null })
                lastText = full.take(400)
                lastLatencyMs = System.currentTimeMillis() - t0
            }
            .addOnFailureListener { e ->
                failures++
                Log.w("OcrEngine", "recognition failed", e)
            }
            .addOnCompleteListener {
                bmp.recycle()
                busy.set(false)
            }
    }

    fun clear() {
        latest = null
    }

    fun close() = recognizer.close()
}
