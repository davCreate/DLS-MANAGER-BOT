package com.dlsautopilot.core.tracking

import com.dlsautopilot.core.model.PossessionEstimate
import com.dlsautopilot.core.model.Possession
import com.dlsautopilot.core.model.TrackedPoint
import com.dlsautopilot.core.model.Vec2

/**
 * Constant-velocity Kalman filter for the ball in pitch coordinates. Axes are independent, so two
 * 2-state filters (position, velocity) are used. Measurements are gated by Mahalanobis distance and
 * weighted by detector confidence. Without measurements the confidence decays and the track expires.
 */
class KalmanBallTracker(
    private val processNoise: Float = 4f,
    private val baseMeasNoise: Float = 0.0015f,
    private val gateSigma: Float = 4f,
    private val maxCoastMs: Long = 700,
    private val minConfidence: Float = 0.25f,
) {
    private class Axis {
        var x = 0f
        var v = 0f
        var p00 = 1f
        var p01 = 0f
        var p10 = 0f
        var p11 = 1f

        fun predict(dt: Float, q: Float) {
            x += v * dt
            val n00 = p00 + dt * (p10 + p01) + dt * dt * p11
            val n01 = p01 + dt * p11
            val n10 = p10 + dt * p11
            p00 = n00 + q * dt * dt * dt / 3f
            p01 = n01 + q * dt * dt / 2f
            p10 = n10 + q * dt * dt / 2f
            p11 += q * dt
        }

        fun innovationVar(r: Float) = p00 + r

        fun update(z: Float, r: Float) {
            val s = p00 + r
            val k0 = p00 / s
            val k1 = p10 / s
            val y = z - x
            x += k0 * y
            v += k1 * y
            val n00 = (1 - k0) * p00
            val n01 = (1 - k0) * p01
            val n10 = p10 - k1 * p00
            val n11 = p11 - k1 * p01
            p00 = n00; p01 = n01; p10 = n10; p11 = n11
        }

        fun reset(z: Float, r: Float) {
            x = z; v = 0f; p00 = r; p01 = 0f; p10 = 0f; p11 = 1f
        }
    }

    private val ax = Axis()
    private val ay = Axis()
    private var initialized = false
    private var lastTs = 0L
    private var lastMeasTs = 0L
    private var confidence = 0f
    private var consecutiveRejects = 0

    fun reset() {
        initialized = false
        confidence = 0f
        consecutiveRejects = 0
    }

    /** [measurement] may be null (no detection this frame). */
    fun update(ts: Long, measurement: Vec2?, measConfidence: Float): TrackedPoint {
        val dt = if (initialized) ((ts - lastTs).coerceIn(1, 1000)) / 1000f else 0f
        lastTs = ts
        if (initialized) {
            ax.predict(dt, processNoise)
            ay.predict(dt, processNoise)
            confidence *= decay(dt)
        }
        if (measurement != null && measConfidence >= minConfidence) {
            val r = baseMeasNoise / measConfidence.coerceAtLeast(0.05f)
            if (!initialized) {
                ax.reset(measurement.x, r); ay.reset(measurement.y, r)
                initialized = true
                lastMeasTs = ts
                confidence = measConfidence * 0.6f
            } else {
                val dx = measurement.x - ax.x
                val dy = measurement.y - ay.x
                val m2 = dx * dx / ax.innovationVar(r) + dy * dy / ay.innovationVar(r)
                if (m2 <= gateSigma * gateSigma) {
                    ax.update(measurement.x, r); ay.update(measurement.y, r)
                    lastMeasTs = ts
                    confidence = (confidence * 0.6f + measConfidence * 0.4f).coerceAtMost(1f)
                    consecutiveRejects = 0
                } else if (++consecutiveRejects >= 3) {
                    // Persistent disagreement: the track was wrong (or the ball was kicked far). Re-acquire.
                    ax.reset(measurement.x, r); ay.reset(measurement.y, r)
                    lastMeasTs = ts
                    confidence = measConfidence * 0.5f
                    consecutiveRejects = 0
                }
            }
        }
        if (!initialized) return TrackedPoint.invalid(ts)
        val coasting = ts - lastMeasTs
        if (coasting > maxCoastMs) {
            initialized = false
            return TrackedPoint.invalid(ts)
        }
        val pos = Vec2(ax.x.coerceIn(-1.1f, 1.1f), ay.x.coerceIn(-1.1f, 1.1f))
        return TrackedPoint(pos, Vec2(ax.v, ay.v), ts, confidence, confidence >= minConfidence)
    }

    private fun decay(dt: Float) = (1f - dt * 1.2f).coerceIn(0f, 1f)
}

/** Exponential moving average for positions with validity and staleness tracking. */
class EmaPoint(private val alpha: Float = 0.4f, private val maxAgeMs: Long = 600) {
    private var value: Vec2? = null
    private var conf = 0f
    private var lastTs = 0L

    fun update(ts: Long, m: Vec2?, c: Float): TrackedPoint {
        if (m != null && c > 0f) {
            val v = value
            value = if (v == null) m else v * (1 - alpha) + m * alpha
            conf = if (v == null) c else conf * (1 - alpha) + c * alpha
            lastTs = ts
        }
        val v = value ?: return TrackedPoint.invalid(ts)
        if (ts - lastTs > maxAgeMs) {
            value = null
            return TrackedPoint.invalid(ts)
        }
        return TrackedPoint(v, Vec2.ZERO, ts, conf, true)
    }

    fun reset() {
        value = null
        conf = 0f
    }
}

/**
 * Temporal voting for possession. A flip requires several consistent frames so one bad template
 * match cannot toggle attack/defence behaviour.
 */
class PossessionFilter(private val switchFrames: Int = 3, private val maxUnknownMs: Long = 900) {
    private var current: PossessionEstimate? = null
    private var candidate: Possession? = null
    private var candidateCount = 0
    private var lastKnownTs = 0L

    fun update(e: PossessionEstimate): PossessionEstimate {
        val cur = current
        if (e.possession == Possession.UNKNOWN) {
            if (cur != null && e.timestampMs - lastKnownTs <= maxUnknownMs) {
                return cur.copy(confidence = cur.confidence * 0.85f, timestampMs = e.timestampMs).also { current = it }
            }
            current = null
            return e
        }
        lastKnownTs = e.timestampMs
        if (cur == null || cur.possession == e.possession) {
            candidate = null
            candidateCount = 0
            val merged = if (cur == null) e else e.copy(confidence = (cur.confidence * 0.5f + e.confidence * 0.5f))
            current = merged
            return merged
        }
        if (candidate == e.possession) candidateCount++ else {
            candidate = e.possession
            candidateCount = 1
        }
        if (candidateCount >= switchFrames) {
            current = e
            candidate = null
            candidateCount = 0
            return e
        }
        return cur.copy(confidence = cur.confidence * 0.8f, timestampMs = e.timestampMs).also { current = it }
    }

    fun reset() {
        current = null
        candidate = null
        candidateCount = 0
    }
}
