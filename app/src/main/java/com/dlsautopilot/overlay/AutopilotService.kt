package com.dlsautopilot.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.dlsautopilot.DlsAutopilotApp
import com.dlsautopilot.R
import com.dlsautopilot.capture.ProjectionRequestActivity
import com.dlsautopilot.engine.AgentState
import com.dlsautopilot.capture.ScreenCapturer
import com.dlsautopilot.ui.DlsTheme
import com.dlsautopilot.ui.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Foreground service that owns the floating overlay, the MediaProjection capture session and the
 * calibration / input-test windows.
 *
 * Foreground-service types (Android 14+ rules): the service starts as SPECIAL_USE (floating
 * control panel) and only adds MEDIA_PROJECTION after the user granted capture consent, right
 * before getMediaProjection() is called. A consent token is used exactly once.
 */
class AutopilotService : LifecycleService(), SavedStateRegistryOwner {
    private val savedState = SavedStateRegistryController.create(this)
    override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry

    private val app get() = application as DlsAutopilotApp
    private val main = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager

    private var panel: ComposeView? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var fullscreen: ComposeView? = null
    private var capturer: ScreenCapturer? = null
    private var fgTypes = 0
    private var lastOrientation = Configuration.ORIENTATION_UNDEFINED

    override fun onCreate() {
        savedState.performAttach()
        savedState.performRestore(null)
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        createChannel()
        goForeground(baseType())
        _running.value = true
        lastOrientation = resources.configuration.orientation
        // Capture FPS follows the settings live.
        lifecycleScope.launch {
            app.settings.settings.map { it.captureFps }.distinctUntilChanged().collect { capturer?.setFps(it) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_SHOW_OVERLAY, null -> showPanel()
            ACTION_PROJECTION_RESULT -> onProjectionResult(intent)
            ACTION_CALIBRATE -> showFullscreen { CalibrationOverlay(onClose = ::closeFullscreen) }
            ACTION_INPUT_TEST -> showFullscreen { InputTestOverlay(onClose = ::closeFullscreen) }
            ACTION_STOP_CAPTURE -> stopCapture("capture stopped by user")
            ACTION_CLOSE -> closeAll()
        }
        return START_NOT_STICKY
    }

    // ------------------------------------------------------------------ foreground handling

    private fun baseType(): Int =
        if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0

    private fun goForeground(types: Int) {
        fgTypes = types
        ServiceCompat.startForeground(this, NOTIF_ID, notification(), types)
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "DLS Autopilot", NotificationManager.IMPORTANCE_LOW))
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val close = PendingIntent.getService(this, 1, Intent(this, AutopilotService::class.java).setAction(ACTION_CLOSE), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("DLS Autopilot")
            .setContentText(if (capturer != null) "Screen capture active" else "Overlay active")
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "Stop & close", close)
            .build()
    }

    // ------------------------------------------------------------------ capture

    private fun onProjectionResult(intent: Intent) {
        val code = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        @Suppress("DEPRECATION")
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        else intent.getParcelableExtra(EXTRA_RESULT_DATA)
        val autoStart = intent.getBooleanExtra(EXTRA_AUTO_START, false)
        showPanel()
        if (code != android.app.Activity.RESULT_OK || data == null) {
            _message.value = "Screen capture permission was denied"
            return
        }
        stopCapture(null)
        try {
            goForeground(baseType() or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = mpm.getMediaProjection(code, data) ?: run {
                _message.value = "MediaProjection unavailable"; goForeground(baseType()); return
            }
            val m = screenMetrics()
            val c = ScreenCapturer(projection, onFrame = app.engine::onFrame, onStopped = { reason -> main.post { onCapturerStopped(reason) } })
            capturer = c
            val s = app.settings.settings.value
            c.start(m.widthPixels, m.heightPixels, m.densityDpi, s.processingHeight, s.captureFps)
            app.engine.onCaptureStarted { c.framesDelivered.get() }
            _captureActive.value = true
            _message.value = "Screen capture running"
            goForeground(fgTypes) // refresh notification text
            if (autoStart) {
                // Explicit user START triggered this consent; give the pipeline a moment to see frames.
                // A capture loss leaves the agent PAUSED: continue that session instead of starting a new one.
                main.postDelayed({
                    _message.value = if (app.engine.status.value.agent == AgentState.PAUSED) app.engine.resume() ?: "AI resumed"
                    else app.engine.start() ?: "AI started"
                }, 600)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "capture start failed", t)
            _message.value = "Capture failed: ${t.message}"
            stopCapture(null)
        }
    }

    private fun onCapturerStopped(reason: String) {
        if (capturer == null) return
        capturer = null
        _captureActive.value = false
        app.engine.onCaptureStopped(reason)
        _message.value = reason
        if (fgTypes != baseType()) goForeground(baseType())
    }

    private fun stopCapture(reason: String?) {
        val c = capturer ?: return
        capturer = null
        c.release()
        _captureActive.value = false
        if (reason != null) {
            app.engine.onCaptureStopped(reason)
            _message.value = reason
        }
        if (fgTypes != baseType()) goForeground(baseType())
    }

    @Suppress("DEPRECATION")
    private fun screenMetrics(): DisplayMetrics {
        val m = DisplayMetrics()
        if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.currentWindowMetrics.bounds
            m.widthPixels = b.width(); m.heightPixels = b.height()
            m.densityDpi = resources.displayMetrics.densityDpi
        } else {
            wm.defaultDisplay.getRealMetrics(m)
        }
        return m
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (newConfig.orientation != lastOrientation) {
            lastOrientation = newConfig.orientation
            val c = capturer ?: return
            // Let the window manager settle before reading the new size.
            main.postDelayed({
                val m = screenMetrics()
                c.resize(m.widthPixels, m.heightPixels, m.densityDpi, app.settings.settings.value.processingHeight)
                app.engine.reloadCalibration()
            }, 300)
        }
    }

    // ------------------------------------------------------------------ windows

    private fun newCompose(content: @Composable () -> Unit) = ComposeView(this).apply {
        setViewTreeLifecycleOwner(this@AutopilotService)
        setViewTreeSavedStateRegistryOwner(this@AutopilotService)
        setContent { DlsTheme(content) }
    }

    private fun showPanel() {
        if (panel != null) return
        if (!Settings.canDrawOverlays(this)) {
            _message.value = "Overlay permission missing"
            return
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            // Top centre by default: away from the joystick (bottom-left) and buttons (bottom-right).
            gravity = Gravity.TOP or Gravity.START
            val m = screenMetrics()
            x = (m.widthPixels / 2 - (150 * resources.displayMetrics.density)).toInt().coerceAtLeast(0)
            y = (8 * resources.displayMetrics.density).toInt()
        }
        val v = newCompose {
            OverlayPanel(
                onDrag = { dx, dy -> movePanel(dx, dy) },
                onStart = ::startPressed,
                onClose = ::closeAll,
                onCalibrate = { showFullscreen { CalibrationOverlay(onClose = ::closeFullscreen) } },
            )
        }
        wm.addView(v, lp)
        panel = v; panelParams = lp
    }

    private fun movePanel(dx: Float, dy: Float) {
        val v = panel ?: return
        val lp = panelParams ?: return
        val m = screenMetrics()
        lp.x = (lp.x + dx.toInt()).coerceIn(0, (m.widthPixels - v.width).coerceAtLeast(0))
        lp.y = (lp.y + dy.toInt()).coerceIn(0, (m.heightPixels - v.height).coerceAtLeast(0))
        wm.updateViewLayout(v, lp)
    }

    private fun startPressed() {
        if (capturer == null) {
            _message.value = "Grant screen capture to start"
            ProjectionRequestActivity.launch(this, startAgentAfter = true)
        } else {
            _message.value = app.engine.start() ?: "AI started"
        }
    }

    private fun showFullscreen(content: @Composable () -> Unit) {
        closeFullscreen()
        if (!Settings.canDrawOverlays(this)) { _message.value = "Overlay permission missing"; return }
        // Agent must not act while a full-screen tool window is open.
        app.engine.pause()
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        val v = newCompose(content)
        wm.addView(v, lp)
        fullscreen = v
        panel?.visibility = View.GONE
    }

    private fun closeFullscreen() {
        fullscreen?.let { runCatching { wm.removeView(it) } }
        fullscreen = null
        panel?.visibility = View.VISIBLE
    }

    private fun closeAll() {
        app.engine.stop("overlay closed")
        stopCapture(null)
        closeFullscreen()
        panel?.let { runCatching { wm.removeView(it) } }
        panel = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        app.engine.stop("service destroyed")
        stopCapture(null)
        closeFullscreen()
        panel?.let { runCatching { wm.removeView(it) } }
        panel = null
        _running.value = false
        _captureActive.value = false
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AutopilotService"
        private const val CHANNEL = "autopilot"
        private const val NOTIF_ID = 42

        const val ACTION_SHOW_OVERLAY = "com.dlsautopilot.SHOW_OVERLAY"
        const val ACTION_PROJECTION_RESULT = "com.dlsautopilot.PROJECTION_RESULT"
        const val ACTION_CALIBRATE = "com.dlsautopilot.CALIBRATE"
        const val ACTION_INPUT_TEST = "com.dlsautopilot.INPUT_TEST"
        const val ACTION_STOP_CAPTURE = "com.dlsautopilot.STOP_CAPTURE"
        const val ACTION_CLOSE = "com.dlsautopilot.CLOSE"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_AUTO_START = "auto_start"

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running
        private val _captureActive = MutableStateFlow(false)
        val captureActive: StateFlow<Boolean> = _captureActive
        private val _message = MutableStateFlow("")
        /** Latest user-facing message from the service (permission denied, start refused, ...). */
        val message: StateFlow<String> = _message

        fun postMessage(m: String) { _message.value = m }

        fun send(context: Context, action: String) {
            val i = Intent(context, AutopilotService::class.java).setAction(action)
            context.startForegroundService(i)
        }
    }
}
