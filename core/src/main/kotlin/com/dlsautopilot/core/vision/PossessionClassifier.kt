package com.dlsautopilot.core.vision

import com.dlsautopilot.core.image.Color
import com.dlsautopilot.core.image.RgbImage
import com.dlsautopilot.core.model.Possession
import com.dlsautopilot.core.model.PossessionEstimate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Possession from the label printed above the B button. DLS shows an attacking label
 * ("LOW KICK"/"SHOOT"/"PASS") while our player has the ball and "PRESSURE" while defending.
 *
 * Templates are normalized grayscale patches (zero mean, unit norm) built from the AutoDLS sample
 * episode using its `hud.hold` labels (detector output, not ground truth). Held-out agreement with
 * those labels on the sample: 96.8 %. Templates can be replaced on device by self-labelled ones
 * (labels from on-device OCR of the same patch), see [TemplateSet.fromExamples].
 */
class PossessionClassifier(private var templates: TemplateSet) {

    @Serializable
    data class Roi(val dx0: Float, val dx1: Float, val dy0: Float, val dy1: Float)

    @Serializable
    data class TemplateSet(
        val w: Int,
        val h: Int,
        val roi: Roi,
        val source: String,
        val heldoutAccuracy: Float? = null,
        val hold: List<Float>,
        val lost: List<Float>,
    ) {
        fun holdArray() = hold.toFloatArray()
        fun lostArray() = lost.toFloatArray()

        companion object {
            private val json = Json { ignoreUnknownKeys = true }
            fun parse(text: String): TemplateSet = json.decodeFromString(serializer(), text)
            fun fromResource(): TemplateSet {
                val stream = PossessionClassifier::class.java.getResourceAsStream("/possession_templates.json")
                    ?: error("possession_templates.json missing")
                return parse(stream.bufferedReader().readText())
            }

            /** Builds templates from patches with known labels (e.g. OCR-labelled on device). */
            fun fromExamples(base: TemplateSet, holdPatches: List<FloatArray>, lostPatches: List<FloatArray>, source: String): TemplateSet? {
                if (holdPatches.size < 10 || lostPatches.size < 10) return null
                fun mean(ps: List<FloatArray>): FloatArray {
                    val m = FloatArray(base.w * base.h)
                    ps.forEach { p -> for (i in m.indices) m[i] += p[i] / ps.size }
                    return zNorm(m)
                }
                return base.copy(source = source, heldoutAccuracy = null, hold = mean(holdPatches).toList(), lost = mean(lostPatches).toList())
            }
        }
    }

    data class Result(val estimate: PossessionEstimate, val scoreHold: Float, val scoreLost: Float, val patchContrast: Float)

    private var tHold = templates.holdArray()
    private var tLost = templates.lostArray()

    fun replaceTemplates(t: TemplateSet) {
        require(t.hold.size == t.w * t.h && t.lost.size == t.w * t.h)
        templates = t
        tHold = t.holdArray()
        tLost = t.lostArray()
    }

    val templateSource get() = templates.source

    /**
     * Extracts the label patch from [frame] given the B button centre and radius in frame pixels.
     * Returns raw (un-normalized) gray values; [classifyPatch] normalizes.
     */
    fun extractPatch(frame: RgbImage, cx: Float, cy: Float, r: Float): FloatArray {
        val roi = templates.roi
        val patch = frame.resampleRect(cx + roi.dx0 * r, cy + roi.dy0 * r, cx + roi.dx1 * r, cy + roi.dy1 * r, templates.w, templates.h)
        return FloatArray(templates.w * templates.h) { Color.luma(patch.pixels[it]) }
    }

    fun classifyPatch(raw: FloatArray, ts: Long, minMargin: Float = 0.12f): Result {
        val contrast = std(raw)
        if (contrast < 4f) {
            // Flat patch: button hidden (menu, replay, cut-scene) or calibration wrong.
            return Result(PossessionEstimate.unknown(ts), 0f, 0f, contrast)
        }
        val z = zNorm(raw.copyOf())
        val sH = dot(z, tHold)
        val sL = dot(z, tLost)
        val best = maxOf(sH, sL)
        val margin = abs(sH - sL)
        val estimate = if (best < 0.55f || margin < minMargin) {
            PossessionEstimate(Possession.UNKNOWN, 0f, "b-label", ts)
        } else {
            val conf = (((margin - minMargin) / 0.25f).coerceIn(0f, 1f) * 0.5f + 0.5f) * ((best - 0.55f) / 0.35f).coerceIn(0.3f, 1f)
            PossessionEstimate(if (sH > sL) Possession.OURS else Possession.THEIRS, conf.coerceIn(0f, 1f), "b-label", ts)
        }
        return Result(estimate, sH, sL, contrast)
    }

    companion object {
        fun fromResource() = PossessionClassifier(TemplateSet.fromResource())

        fun zNorm(a: FloatArray): FloatArray {
            val m = a.average().toFloat()
            var s = 0f
            for (i in a.indices) {
                a[i] -= m
                s += a[i] * a[i]
            }
            val n = sqrt(s) + 1e-6f
            for (i in a.indices) a[i] /= n
            return a
        }

        fun dot(a: FloatArray, b: FloatArray): Float {
            var s = 0f
            for (i in a.indices) s += a[i] * b[i]
            return s
        }

        fun std(a: FloatArray): Float {
            val m = a.average()
            var s = 0.0
            for (v in a) s += (v - m) * (v - m)
            return sqrt(s / a.size).toFloat()
        }
    }
}

/** Maps OCR text of the B-button label to possession. Used for self-labelling and as a direct cue. */
object ButtonLabelKeywords {
    private val defend = listOf("PRESSURE", "PRESS", "TACKLE", "SLIDE", "SWITCH")
    private val attack = listOf("SHOOT", "LOW KICK", "KICK", "PASS", "CROSS", "THROUGH", "LOB", "CHIP")

    fun classify(text: String): Possession {
        val t = text.uppercase().replace('\n', ' ')
        val d = defend.any { t.contains(it) }
        val a = attack.any { t.contains(it) }
        return when {
            d && !a -> Possession.THEIRS
            a && !d -> Possession.OURS
            else -> Possession.UNKNOWN
        }
    }
}
