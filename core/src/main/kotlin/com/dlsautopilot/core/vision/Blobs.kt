package com.dlsautopilot.core.vision

/** Connected component of a binary mask (8-connectivity). Coordinates are in mask pixels. */
data class Blob(
    val minX: Int,
    val minY: Int,
    val maxX: Int,
    val maxY: Int,
    val area: Int,
    val sumX: Long,
    val sumY: Long,
    val sumR: Long,
    val sumG: Long,
    val sumB: Long,
) {
    val w get() = maxX - minX + 1
    val h get() = maxY - minY + 1
    val cx get() = sumX.toFloat() / area
    val cy get() = sumY.toFloat() / area
    val fill get() = area.toFloat() / (w * h)
    val aspect get() = maxOf(w, h).toFloat() / minOf(w, h)
    val meanR get() = (sumR / area).toInt()
    val meanG get() = (sumG / area).toInt()
    val meanB get() = (sumB / area).toInt()
}

object Blobs {
    /**
     * Labels connected components of [mask] (w*h, true = foreground). Colour sums are taken from
     * [argb] so callers get the mean colour of every blob for free. Uses an explicit stack, no recursion.
     */
    fun find(mask: BooleanArray, argb: IntArray, w: Int, h: Int, minArea: Int = 1, maxArea: Int = Int.MAX_VALUE): List<Blob> {
        val seen = BooleanArray(w * h)
        val stack = IntArray(w * h)
        val out = ArrayList<Blob>()
        for (start in 0 until w * h) {
            if (!mask[start] || seen[start]) continue
            var sp = 0
            stack[sp++] = start
            seen[start] = true
            var minX = Int.MAX_VALUE
            var minY = Int.MAX_VALUE
            var maxX = -1
            var maxY = -1
            var area = 0
            var sx = 0L
            var sy = 0L
            var sr = 0L
            var sg = 0L
            var sb = 0L
            while (sp > 0) {
                val i = stack[--sp]
                val x = i % w
                val y = i / w
                area++
                sx += x
                sy += y
                val p = argb[i]
                sr += (p shr 16) and 0xFF
                sg += (p shr 8) and 0xFF
                sb += p and 0xFF
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
                for (dy in -1..1) {
                    val ny = y + dy
                    if (ny < 0 || ny >= h) continue
                    for (dx in -1..1) {
                        val nx = x + dx
                        if (nx < 0 || nx >= w) continue
                        val j = ny * w + nx
                        if (mask[j] && !seen[j]) {
                            seen[j] = true
                            stack[sp++] = j
                        }
                    }
                }
            }
            if (area in minArea..maxArea) out += Blob(minX, minY, maxX, maxY, area, sx, sy, sr, sg, sb)
        }
        return out
    }
}
