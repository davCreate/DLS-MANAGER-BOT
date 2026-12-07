package com.dlsautopilot.capture

import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import com.dlsautopilot.core.image.RgbImage
import org.opencv.android.OpenCVLoader
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.imgproc.Imgproc
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicLong

/**
 * A captured, downscaled frame. [image] pixels are ARGB ints. [screenW]/[screenH] are the real screen
 * size the frame represents (for normalised coordinates). The pixel buffer comes from a small pool:
 * call [recycle] exactly once when done.
 */
class Frame internal constructor(
    val image: RgbImage,
    val timestampMs: Long,
    val seq: Long,
    val screenW: Int,
    val screenH: Int,
    private val pool: ArrayBlockingQueue<IntArray>?,
) {
    fun recycle() {
        pool?.offer(image.pixels)
    }
}

/**
 * MediaProjection -> VirtualDisplay -> ImageReader, on its own HandlerThread (never the main thread).
 *
 * The virtual display is created directly at the processing resolution, so the compositor does the
 * downscale. Frames are taken at most [fps] times per second with acquireLatestImage (older buffers
 * are dropped), converted RGBA -> ARGB with OpenCV (fallback: plain loop), and the Image is closed
 * immediately. Pixel buffers come from a pool of [POOL] arrays: if the consumer is slow the frame is
 * dropped instead of allocating (bounded memory).
 */
class ScreenCapturer(
    private val projection: MediaProjection,
    private val onFrame: (Frame) -> Unit,
    private val onStopped: (String) -> Unit,
) {
    private val thread = HandlerThread("dls-capture").apply { start() }
    private val handler = Handler(thread.looper)
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var procW = 0
    private var procH = 0
    private var screenW = 0
    private var screenH = 0
    @Volatile private var intervalMs = 100L
    private var lastFrameAt = 0L
    private var pool = ArrayBlockingQueue<IntArray>(POOL)
    private var rowBuf: ByteArray? = null
    private val seq = AtomicLong()
    @Volatile var stopped = false
        private set

    val framesDropped = AtomicLong()
    val framesDelivered = AtomicLong()

    private val callback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.i(TAG, "projection stopped by system/user")
            release()
            onStopped("screen capture stopped (user or system ended sharing)")
        }

        override fun onCapturedContentResize(width: Int, height: Int) {
            Log.i(TAG, "captured content resized to ${width}x$height")
        }
    }

    fun start(screenWidth: Int, screenHeight: Int, densityDpi: Int, processingHeight: Int, fps: Int) {
        // Android 14+: the callback must be registered before createVirtualDisplay.
        projection.registerCallback(callback, handler)
        setFps(fps)
        handler.post { createDisplay(screenWidth, screenHeight, densityDpi, processingHeight) }
    }

    fun setFps(fps: Int) {
        intervalMs = (1000L / fps.coerceIn(1, 30)).coerceAtLeast(30)
    }

    /** Rotation or resolution change: resize the same virtual display (no new consent needed). */
    fun resize(screenWidth: Int, screenHeight: Int, densityDpi: Int, processingHeight: Int) {
        handler.post {
            if (stopped) return@post
            if (screenWidth == screenW && screenHeight == screenH) return@post
            val (w, h) = procSize(screenWidth, screenHeight, processingHeight)
            val newReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
            newReader.setOnImageAvailableListener({ onImage(it) }, handler)
            display?.resize(w, h, densityDpi)
            display?.surface = newReader.surface
            reader?.close()
            reader = newReader
            setSizes(screenWidth, screenHeight, w, h)
        }
    }

    private fun procSize(sw: Int, sh: Int, ph: Int): Pair<Int, Int> {
        val shortSide = minOf(sw, sh)
        val scale = minOf(1f, ph.toFloat() / shortSide)
        // Even sizes keep some encoders/compositors happy.
        val w = ((sw * scale).toInt() / 2) * 2
        val h = ((sh * scale).toInt() / 2) * 2
        return w to h
    }

    private fun setSizes(sw: Int, sh: Int, w: Int, h: Int) {
        screenW = sw; screenH = sh; procW = w; procH = h
        pool = ArrayBlockingQueue(POOL)
        repeat(POOL) { pool.offer(IntArray(w * h)) }
    }

    private fun createDisplay(sw: Int, sh: Int, dpi: Int, ph: Int) {
        if (stopped) return
        val (w, h) = procSize(sw, sh, ph)
        setSizes(sw, sh, w, h)
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        r.setOnImageAvailableListener({ onImage(it) }, handler)
        reader = r
        display = try {
            projection.createVirtualDisplay("dls-autopilot", w, h, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, handler)
        } catch (e: SecurityException) {
            Log.e(TAG, "createVirtualDisplay refused", e)
            release()
            onStopped("capture refused: ${e.message}")
            null
        }
    }

    private fun onImage(r: ImageReader) {
        val img = try { r.acquireLatestImage() } catch (e: IllegalStateException) { null } ?: return
        try {
            val now = SystemClock.elapsedRealtime()
            if (now - lastFrameAt < intervalMs) return
            val buf = pool.poll()
            if (buf == null) { framesDropped.incrementAndGet(); return }
            val w = img.width
            val h = img.height
            if (buf.size != w * h) { framesDropped.incrementAndGet(); return }
            lastFrameAt = now
            val plane = img.planes[0]
            convert(plane.buffer, plane.rowStride, plane.pixelStride, w, h, buf)
            val frame = Frame(RgbImage(w, h, buf), System.currentTimeMillis(), seq.incrementAndGet(), screenW, screenH, pool)
            framesDelivered.incrementAndGet()
            onFrame(frame)
        } catch (e: Exception) {
            Log.w(TAG, "frame conversion failed", e)
        } finally {
            img.close()
        }
    }

    private fun convert(src: ByteBuffer, rowStride: Int, pixelStride: Int, w: Int, h: Int, out: IntArray) {
        if (opencvReady && pixelStride == 4 && rowStride % 4 == 0) {
            // RGBA bytes -> BGRA bytes; read little-endian as ints = 0xAARRGGBB.
            val rgba = Mat(h, rowStride / 4, CvType.CV_8UC4, src)
            val roi = rgba.submat(Rect(0, 0, w, h))
            val bgra = Mat()
            Imgproc.cvtColor(roi, bgra, Imgproc.COLOR_RGBA2BGRA)
            val bytes = ByteArray(w * h * 4)
            bgra.get(0, 0, bytes)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(out)
            roi.release(); rgba.release(); bgra.release()
            return
        }
        val row = rowBuf?.takeIf { it.size >= rowStride } ?: ByteArray(rowStride).also { rowBuf = it }
        src.rewind()
        for (y in 0 until h) {
            src.position(y * rowStride)
            src.get(row, 0, minOf(rowStride, src.remaining()))
            var i = 0
            val base = y * w
            for (x in 0 until w) {
                val r = row[i].toInt() and 0xFF
                val g = row[i + 1].toInt() and 0xFF
                val b = row[i + 2].toInt() and 0xFF
                out[base + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                i += pixelStride
            }
        }
    }

    fun release() {
        if (stopped) return
        stopped = true
        handler.post {
            try { display?.release() } catch (_: Exception) {}
            try { reader?.close() } catch (_: Exception) {}
            display = null
            reader = null
            try { projection.unregisterCallback(callback) } catch (_: Exception) {}
            try { projection.stop() } catch (_: Exception) {}
            thread.quitSafely()
        }
    }

    val processingSize get() = procW to procH

    companion object {
        private const val TAG = "ScreenCapturer"
        private const val POOL = 3
        val opencvReady: Boolean by lazy {
            try { OpenCVLoader.initLocal() } catch (t: Throwable) { Log.w(TAG, "OpenCV unavailable", t); false }
        }
    }
}
