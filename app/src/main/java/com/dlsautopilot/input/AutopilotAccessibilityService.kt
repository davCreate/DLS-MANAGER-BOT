package com.dlsautopilot.input

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * User-enabled accessibility service. Two jobs only:
 *  1. dispatch gestures (via [GestureEngine]);
 *  2. report the foreground app package (TYPE_WINDOW_STATE_CHANGED), so the agent only acts inside DLS.
 * It does not read window content.
 */
class AutopilotAccessibilityService : AccessibilityService() {

    lateinit var gestures: GestureEngine
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        gestures = GestureEngine(this)
        instance.value = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        // Our own overlay windows and the system UI (notification shade, volume) do not change which
        // app is underneath; ignore them.
        if (pkg == packageName || pkg == "com.android.systemui") return
        foregroundPackage.value = pkg
    }

    override fun onInterrupt() {
        if (this::gestures.isInitialized) gestures.releaseAll("accessibility interrupted")
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (this::gestures.isInitialized) gestures.releaseAll("accessibility service unbound")
        instance.value = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance.value = null
        super.onDestroy()
    }

    companion object {
        val instance = MutableStateFlow<AutopilotAccessibilityService?>(null)
        private val foregroundPackage = MutableStateFlow<String?>(null)
        val foreground: StateFlow<String?> = foregroundPackage

        fun isEnabled(context: Context): Boolean {
            val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            val me = ComponentName(context, AutopilotAccessibilityService::class.java)
            return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
        }
    }
}
