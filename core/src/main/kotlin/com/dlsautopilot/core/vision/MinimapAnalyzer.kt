package com.dlsautopilot.core.vision

import com.dlsautopilot.core.image.Color
import com.dlsautopilot.core.image.RgbImage
import com.dlsautopilot.core.model.BallCandidate
import com.dlsautopilot.core.model.DetectionBox
import com.dlsautopilot.core.model.MinimapObservation
import com.dlsautopilot.core.model.NormRect
import com.dlsautopilot.core.model.PlayerObservation
import com.dlsautopilot.core.model.Team
import com.dlsautopilot.core.model.Vec2
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Baseline (non-learned) interpreter of the DLS minimap.
 *
 * Input is the minimap ROI resampled to the canonical AutoDLS size ([CANON_W] x [CANON_H]).
 * Facts used (verified on AutoDLS fact1-raw sample frames, see docs/VISION.md):
 *  - the minimap is a translucent green pitch; our goal is always at the bottom;
 *  - players are shirt icons (~8-14 px) in team colours, goalkeepers share the team colour;
 *  - the ball is a compact bright (near-white, slightly tinted by the pitch) blob of ~6-9 px;
 *  - pitch lines are bright but thin/elongated; the 3D game view leaks through the minimap.
 *
 * Output is in pitch coordinates (x right, y towards the opponent goal, both in [-1,1]).
 * Nothing here is trusted blindly: every candidate gets a confidence and the frame gets a validity flag.
 */
class MinimapAnalyzer(private val cfg: Config = Config()) {

    data class Config(
        val pitchLeft: Float = 4f,
        val pitchRight: Float = 131f,
        val pitchTop: Float = 5f,
        val pitchBottom: Float = 192f,
        val minPitchFraction: Float = 0.30f,
        val ballMinSize: Int = 4,
        val ballMaxSize: Int = 11,
        val playerMinSize: Int = 5,
        val playerMaxSize: Int = 16,
        val playerMinArea: Int = 18,
        val playerMaxArea: Int = 190,
        val maxColorDistance: Float = 90f,
    )

    /** Online 2-cluster colour model + "which cluster is ours" voting. Reset for every match. */
    class TeamColorModel {
        var centers: Array<FloatArray>? = null
            private set
        /** Positive = cluster 0 is ours, negative = cluster 1 is ours. */
        var ownershipVotes = 0f
            private set
        var updates = 0
            private set

        fun reset() {
            centers = null
            ownershipVotes = 0f
            updates = 0
        }

        val stable get() = updates >= 5 && abs(ownershipVotes) >= 3f

        fun ourCluster(): Int? = when {
            !stable -> null
            ownershipVotes > 0 -> 0
            else -> 1
        }

        internal fun assign(rgb: FloatArray): Pair<Int, Float> {
            val c = centers ?: return -1 to Float.MAX_VALUE
            val d0 = dist(rgb, c[0])
            val d1 = dist(rgb, c[1])
            return if (d0 <= d1) 0 to d0 else 1 to d1
        }

        /** Runs a few k-means(k=2) iterations seeded from the previous centres, then blends (EMA). */
        internal fun update(colors: List<FloatArray>) {
            if (colors.size < 4) return
            val seed = centers ?: initialSeeds(colors) ?: return
            val c = arrayOf(seed[0].copyOf(), seed[1].copyOf())
            repeat(4) {
                val acc = Array(2) { FloatArray(4) }
                for (col in colors) {
                    val k = if (dist(col, c[0]) <= dist(col, c[1])) 0 else 1
                    acc[k][0] += col[0]; acc[k][1] += col[1]; acc[k][2] += col[2]; acc[k][3] += 1f
                }
                for (k in 0..1) if (acc[k][3] > 0f) for (j in 0..2) c[k][j] = acc[k][j] / acc[k][3]
            }
            if (dist(c[0], c[1]) < 25f) return // not two distinguishable kits in this frame
            val prev = centers
            centers = if (prev == null) {
                c
            } else {
                Array(2) { k -> FloatArray(3) { j -> prev[k][j] * 0.85f + c[k][j] * 0.15f } }
            }
            updates++
        }

        internal fun vote(cluster: Int, weight: Float) {
            ownershipVotes = (ownershipVotes + if (cluster == 0) weight else -weight).coerceIn(-50f, 50f)
        }

        private fun initialSeeds(colors: List<FloatArray>): Array<FloatArray>? {
            // Farthest pair in a cheap two-pass way: the most distant point from the mean, then from it.
            val mean = FloatArray(3)
            colors.forEach { for (j in 0..2) mean[j] += it[j] / colors.size }
            val a = colors.maxByOrNull { dist(it, mean) } ?: return null
            val b = colors.maxByOrNull { dist(it, a) } ?: return null
            return arrayOf(a.copyOf(3), b.copyOf(3))
        }

        companion object {
            fun dist(a: FloatArray, b: FloatArray): Float {
                val dr = a[0] - b[0]
                val dg = a[1] - b[1]
                val db = a[2] - b[2]
                return sqrt(dr * dr + dg * dg + db * db)
            }
        }
    }

    val teamModel = TeamColorModel()

    fun reset() = teamModel.reset()

    fun analyze(img: RgbImage): MinimapObservation {
        val w = img.width
        val h = img.height
        val n = w * h
        val px = img.pixels
        val pitch = BooleanArray(n)
        val bright = BooleanArray(n)
        val other = BooleanArray(n)
        var pitchCount = 0
        for (i in 0 until n) {
            val p = px[i]
            val r = Color.r(p)
            val g = Color.g(p)
            val b = Color.b(p)
            val l = Color.luma(p)
            when {
                // Ball / lines: bright, low red-green difference, not yellow (blue channel present).
                r > 160 && g > 160 && abs(r - g) < 40 && b > 70 -> bright[i] = true
                // Pitch: green dominant, mid luminance.
                g >= r + 4 && g > b + 25 && l in 55f..200f -> { pitch[i] = true; pitchCount++ }
                else -> other[i] = true
            }
        }
        val pitchFraction = pitchCount.toFloat() / n
        val boxes = ArrayList<DetectionBox>()
        if (pitchFraction < cfg.minPitchFraction) {
            return MinimapObservation(false, pitchFraction, null, emptyList(), teamModel.stable, 0f, emptyList())
        }

        // ---- Ball ----
        val ballBlobs = Blobs.find(bright, px, w, h, minArea = 8, maxArea = 140)
        val scored = ballBlobs.mapNotNull { b ->
            if (b.w !in cfg.ballMinSize..cfg.ballMaxSize || b.h !in cfg.ballMinSize..cfg.ballMaxSize) return@mapNotNull null
            if (b.aspect > 1.7f || b.fill < 0.40f) return@mapNotNull null
            // Prefer ~7 px round, well filled blobs surrounded by pitch (not a 3D leak region).
            val size = (b.w + b.h) / 2f
            val sizeScore = exp(-((size - 7.5f) * (size - 7.5f)) / 18f)
            val shapeScore = min(1f, b.fill / 0.65f) * (1f / b.aspect)
            val ctx = surroundPitchRatio(pitch, w, h, b)
            Triple(b, sizeScore * shapeScore * ctx, ctx)
        }.sortedByDescending { it.second }
        var ball: BallCandidate? = null
        if (scored.isNotEmpty()) {
            val best = scored[0]
            val second = scored.getOrNull(1)?.second ?: 0f
            // Ambiguity penalty: two equally good candidates means we do not really know.
            val margin = if (best.second <= 0f) 0f else (best.second - second) / best.second
            val conf = (best.second * (0.5f + 0.5f * margin)).coerceIn(0f, 1f)
            ball = BallCandidate(toPitch(best.first.cx, best.first.cy), conf, (best.first.w + best.first.h) / 4f)
            boxes += DetectionBox("ball", rectOf(best.first, w, h), conf)
        }

        // ---- Players ----
        val playerBlobs = Blobs.find(other, px, w, h, minArea = cfg.playerMinArea, maxArea = cfg.playerMaxArea).filter { b ->
            b.w in cfg.playerMinSize..cfg.playerMaxSize && b.h in cfg.playerMinSize..cfg.playerMaxSize &&
                b.fill >= 0.35f && b.aspect <= 2.2f &&
                b.cx in cfg.pitchLeft - 3..cfg.pitchRight + 3 && b.cy in cfg.pitchTop - 3..cfg.pitchBottom + 3
        }
        val colors = playerBlobs.map { floatArrayOf(it.meanR.toFloat(), it.meanG.toFloat(), it.meanB.toFloat()) }
        teamModel.update(colors)
        val players = ArrayList<PlayerObservation>()
        val clusterOf = IntArray(playerBlobs.size) { -1 }
        playerBlobs.forEachIndexed { idx, b ->
            val (k, d) = teamModel.assign(colors[idx])
            if (k < 0 || d > cfg.maxColorDistance) return@forEachIndexed
            clusterOf[idx] = k
        }
        voteOwnership(playerBlobs, clusterOf)
        val ours = teamModel.ourCluster()
        playerBlobs.forEachIndexed { idx, b ->
            val k = clusterOf[idx]
            if (k < 0) return@forEachIndexed
            val (_, d) = teamModel.assign(colors[idx])
            val colorConf = (1f - d / cfg.maxColorDistance).coerceIn(0f, 1f)
            val shapeConf = min(1f, b.fill / 0.6f)
            val conf = colorConf * shapeConf * if (ours == null) 0.5f else 1f
            val team = if (ours == null || k == ours) Team.OURS else Team.THEIRS
            // Until ownership is stable both teams are reported as OURS with half confidence; callers
            // must check teamColorsStable before relying on the team field.
            players += PlayerObservation(toPitch(b.cx, b.cy), team, conf)
            boxes += DetectionBox(if (ours == null) "player?" else if (team == Team.OURS) "ours" else "theirs", rectOf(b, w, h), conf)
        }

        val conf = (min(1f, pitchFraction / 0.6f) * (0.5f + 0.5f * (ball?.confidence ?: 0f)) *
            if (teamModel.stable) 1f else 0.6f).coerceIn(0f, 1f)
        return MinimapObservation(true, pitchFraction, ball, players, teamModel.stable, conf, boxes)
    }

    /** Our goalkeeper is the kit closest to the bottom goal; the opponent keeper is closest to the top. */
    private fun voteOwnership(blobs: List<Blob>, cluster: IntArray) {
        if (teamModel.centers == null) return
        val bottom = Vec2(0f, -1f)
        val top = Vec2(0f, 1f)
        var bestBottom = -1
        var bestTop = -1
        var dB = Float.MAX_VALUE
        var dT = Float.MAX_VALUE
        blobs.forEachIndexed { i, b ->
            if (cluster[i] < 0) return@forEachIndexed
            val p = toPitch(b.cx, b.cy)
            val db = p.dist(bottom)
            val dt = p.dist(top)
            if (db < dB) { dB = db; bestBottom = i }
            if (dt < dT) { dT = dt; bestTop = i }
        }
        // Only vote when the keeper is clearly inside its own penalty area.
        if (bestBottom >= 0 && dB < 0.30f) teamModel.vote(cluster[bestBottom], 1f)
        if (bestTop >= 0 && dT < 0.30f) teamModel.vote(1 - cluster[bestTop], 1f)
    }

    private fun surroundPitchRatio(pitch: BooleanArray, w: Int, h: Int, b: Blob): Float {
        var tot = 0
        var green = 0
        val x0 = max(0, b.minX - 3)
        val x1 = min(w - 1, b.maxX + 3)
        val y0 = max(0, b.minY - 3)
        val y1 = min(h - 1, b.maxY + 3)
        for (y in y0..y1) for (x in x0..x1) {
            if (x in b.minX..b.maxX && y in b.minY..b.maxY) continue
            tot++
            if (pitch[y * w + x]) green++
        }
        return if (tot == 0) 0f else green.toFloat() / tot
    }

    fun toPitch(px: Float, py: Float): Vec2 {
        val x = (px - cfg.pitchLeft) / (cfg.pitchRight - cfg.pitchLeft) * 2f - 1f
        val y = 1f - (py - cfg.pitchTop) / (cfg.pitchBottom - cfg.pitchTop) * 2f
        return Vec2(x.coerceIn(-1.1f, 1.1f), y.coerceIn(-1.1f, 1.1f))
    }

    private fun rectOf(b: Blob, w: Int, h: Int) =
        NormRect(b.minX.toFloat() / w, b.minY.toFloat() / h, (b.maxX + 1f) / w, (b.maxY + 1f) / h)

    companion object {
        const val CANON_W = 135
        const val CANON_H = 197
    }
}
