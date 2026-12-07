package com.dlsautopilot.core.image

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Packed ARGB image (0xAARRGGBB), row-major. Platform independent so vision code is JVM-testable. */
class RgbImage(val width: Int, val height: Int, val pixels: IntArray = IntArray(width * height)) {
    init {
        require(width > 0 && height > 0 && pixels.size >= width * height) { "bad image ${width}x$height" }
    }

    operator fun get(x: Int, y: Int): Int = pixels[y * width + x]
    operator fun set(x: Int, y: Int, v: Int) {
        pixels[y * width + x] = v
    }

    /**
     * Resamples the source rectangle (x0,y0)-(x1,y1) (pixels, fractional allowed) to outW x outH
     * using box averaging (area interpolation), robust to the downscale factors seen on phones.
     */
    fun resampleRect(x0: Float, y0: Float, x1: Float, y1: Float, outW: Int, outH: Int): RgbImage {
        val out = RgbImage(outW, outH)
        val sx = (x1 - x0) / outW
        val sy = (y1 - y0) / outH
        for (oy in 0 until outH) {
            val fy0 = y0 + oy * sy
            val iy0 = clampI(fy0.toInt(), 0, height - 1)
            val iy1 = clampI(max((fy0 + sy).toInt(), iy0 + 1), iy0 + 1, height)
            for (ox in 0 until outW) {
                val fx0 = x0 + ox * sx
                val ix0 = clampI(fx0.toInt(), 0, width - 1)
                val ix1 = clampI(max((fx0 + sx).toInt(), ix0 + 1), ix0 + 1, width)
                var r = 0
                var g = 0
                var b = 0
                var n = 0
                // Cap the box at 4x4 samples: enough to anti-alias, bounded cost.
                val stepY = max(1, (iy1 - iy0) / 4)
                val stepX = max(1, (ix1 - ix0) / 4)
                var yy = iy0
                while (yy < iy1) {
                    var xx = ix0
                    val row = yy * width
                    while (xx < ix1) {
                        val p = pixels[row + xx]
                        r += (p shr 16) and 0xFF
                        g += (p shr 8) and 0xFF
                        b += p and 0xFF
                        n++
                        xx += stepX
                    }
                    yy += stepY
                }
                out.pixels[oy * outW + ox] = if (n == 0) {
                    0xFF000000.toInt()
                } else {
                    (0xFF shl 24) or ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
                }
            }
        }
        return out
    }

    /** Luma in [0,255]. */
    fun toGray(): FloatArray = FloatArray(width * height) { i -> Color.luma(pixels[i]) }

    fun meanAndStdLuma(step: Int = 4): Pair<Float, Float> {
        var s = 0.0
        var s2 = 0.0
        var n = 0
        var i = 0
        while (i < width * height) {
            val l = Color.luma(pixels[i]).toDouble()
            s += l
            s2 += l * l
            n++
            i += step
        }
        val m = s / n
        return m.toFloat() to sqrt(max(0.0, s2 / n - m * m)).toFloat()
    }

    companion object {
        fun clampI(v: Int, lo: Int, hi: Int) = min(hi, max(lo, v))
    }
}

/** Colour helpers. HSV with h in degrees [0,360), s and v in [0,1]. */
object Color {
    fun r(p: Int) = (p shr 16) and 0xFF
    fun g(p: Int) = (p shr 8) and 0xFF
    fun b(p: Int) = p and 0xFF
    fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    fun luma(p: Int): Float = 0.299f * r(p) + 0.587f * g(p) + 0.114f * b(p)

    fun hsv(p: Int, out: FloatArray) {
        val r = r(p) / 255f
        val g = g(p) / 255f
        val b = b(p) / 255f
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val d = mx - mn
        val h = when {
            d < 1e-6f -> 0f
            mx == r -> 60f * (((g - b) / d) % 6f)
            mx == g -> 60f * (((b - r) / d) + 2f)
            else -> 60f * (((r - g) / d) + 4f)
        }
        out[0] = if (h < 0) h + 360f else h
        out[1] = if (mx < 1e-6f) 0f else d / mx
        out[2] = mx
    }
}
