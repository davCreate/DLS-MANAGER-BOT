package com.dlsautopilot.core

import com.dlsautopilot.core.image.Color
import com.dlsautopilot.core.image.RgbImage
import javax.imageio.ImageIO

object TestImages {
    /** Loads a PNG fixture from test resources as an ARGB [RgbImage]. */
    fun load(name: String): RgbImage {
        val stream = TestImages::class.java.getResourceAsStream("/fixtures/$name") ?: error("missing fixture $name")
        val img = stream.use { ImageIO.read(it) }
        val out = RgbImage(img.width, img.height)
        img.getRGB(0, 0, img.width, img.height, out.pixels, 0, img.width)
        return out
    }

    fun crop(src: RgbImage, x: Int, y: Int, w: Int, h: Int): RgbImage {
        val out = RgbImage(w, h)
        for (yy in 0 until h) for (xx in 0 until w) out[xx, yy] = src[(x + xx).coerceIn(0, src.width - 1), (y + yy).coerceIn(0, src.height - 1)]
        return out
    }

    fun paste(dst: RgbImage, src: RgbImage, x: Int, y: Int) {
        for (yy in 0 until src.height) for (xx in 0 until src.width) {
            val tx = x + xx
            val ty = y + yy
            if (tx in 0 until dst.width && ty in 0 until dst.height) dst[tx, ty] = src[xx, yy]
        }
    }

    fun filled(w: Int, h: Int, argb: Int) = RgbImage(w, h, IntArray(w * h) { argb })

    fun disc(img: RgbImage, cx: Int, cy: Int, r: Int, argb: Int) {
        for (y in cy - r..cy + r) for (x in cx - r..cx + r) {
            if (x in 0 until img.width && y in 0 until img.height && (x - cx) * (x - cx) + (y - cy) * (y - cy) <= r * r) img[x, y] = argb
        }
    }

    val PITCH = Color.rgb(60, 130, 60)

    /**
     * Rebuilds a 1280x720 "screen" from a dataset atlas: the minimap and B-button crops are pasted
     * back at their original 720p screen locations, everything else is dark grey.
     */
    fun screenFromAtlas(atlas: RgbImage): RgbImage {
        val screen = filled(1280, 720, Color.rgb(30, 30, 30))
        paste(screen, crop(atlas, 0, 0, 135, 197), 572, 475)
        paste(screen, crop(atlas, 135, 0, 160, 156), 996, 564)
        return screen
    }
}
