package com.dlsautopilot.core.calibration

import com.dlsautopilot.core.model.NormRect
import com.dlsautopilot.core.model.Vec2
import kotlinx.serialization.Serializable

/** A point in normalized screen coordinates (0..1 of width / height, landscape). */
@Serializable
data class NPoint(val x: Float, val y: Float) {
    fun toPx(w: Int, h: Int) = Vec2(x * w, y * h)
}

/**
 * Calibration profile. Positions are normalized to the landscape screen so a profile survives
 * resolution changes of the same aspect ratio; sizes (radii) are fractions of the screen height.
 * [aspect] records the aspect ratio the profile was made for, so mismatches can be reported.
 */
@Serializable
data class CalibrationProfile(
    val name: String,
    val aspect: Float,
    val joystickCenter: NPoint,
    val joystickRadius: Float,
    val buttonA: NPoint,
    val buttonB: NPoint,
    val buttonBRadius: Float,
    val minimap: NormRect,
    val buttonC: NPoint? = null,
    val extras: Map<String, NPoint> = emptyMap(),
    /** True only after the user confirmed every position in the calibration editor. */
    val userConfirmed: Boolean = false,
) {
    /** Returns calibrated C button or a sensible default above/left of A and B for older profiles. */
    fun effectiveButtonC(): NPoint = buttonC ?: NPoint(
        ((buttonA.x + buttonB.x) * 0.5f - 0.08f).coerceIn(0.5f, 0.98f),
        (buttonB.y - 0.14f).coerceIn(0.2f, 0.95f),
    )

    /** Returns calibrated manager continue/next button or default bottom-right tap target. */
    fun effectiveContinuePoint(): NPoint = extras[EXTRA_CONTINUE] ?: NPoint(0.86f, 0.88f)
    fun validate(): List<String> {
        val errs = ArrayList<String>()
        fun inScreen(p: NPoint, n: String) {
            if (p.x !in 0f..1f || p.y !in 0f..1f) errs += "$n outside screen"
        }
        inScreen(joystickCenter, "joystick")
        inScreen(buttonA, "A button")
        inScreen(buttonB, "B button")
        buttonC?.let { inScreen(it, "C button") }
        if (joystickRadius !in 0.03f..0.4f) errs += "joystick radius out of range"
        if (buttonBRadius !in 0.02f..0.2f) errs += "B radius out of range"
        if (!minimap.isValid()) errs += "minimap rectangle invalid"
        if (buttonA == buttonB) errs += "A and B at the same position"
        if (joystickCenter.x > 0.5f) errs += "joystick expected on the left half"
        return errs
    }

    /** Joystick target point in pixels for a pitch-frame move vector (|move| <= 1). */
    fun joystickPoint(move: Vec2, w: Int, h: Int): Vec2 {
        val c = joystickCenter.toPx(w, h)
        val r = joystickRadius * h
        val m = move.clampLength(1f)
        // Screen y grows downwards; joystick up (+y) = towards the opponent goal.
        return Vec2(c.x + m.x * r, c.y - m.y * r)
    }

    companion object {
        const val EXTRA_CONTINUE = "manager_continue"

        // AutoDLS 1280x720 reference layout (measured on the dataset atlas, see docs/VISION.md).
        private const val REF_W = 1280f
        private const val REF_H = 720f

        /**
         * Starting point for calibration, scaled from the 720p reference by screen height and centred
         * horizontally. Joystick and A are approximations and must be confirmed by the user.
         */
        fun defaultFor(widthPx: Int, heightPx: Int): CalibrationProfile {
            val w = widthPx.toFloat()
            val h = heightPx.toFloat()
            val s = h / REF_H
            fun nx(xRef: Float) = (((xRef - REF_W / 2) * s) + w / 2) / w
            fun ny(yRef: Float) = yRef * s / h
            // Right-hand buttons and the left joystick are anchored to the screen edges in DLS,
            // so they are placed relative to the right / left edge instead of the centre.
            fun nxRight(xRef: Float) = (w - (REF_W - xRef) * s) / w
            fun nxLeft(xRef: Float) = (xRef * s) / w
            return CalibrationProfile(
                name = "default ${widthPx}x$heightPx",
                aspect = w / h,
                joystickCenter = NPoint(nxLeft(190f), ny(560f)),
                joystickRadius = 95f / REF_H,
                buttonA = NPoint(nxRight(1180f), ny(560f)),
                buttonB = NPoint(nxRight(1050.5f), ny(639.5f)),
                buttonBRadius = 55f / REF_H,
                minimap = NormRect(nx(572f) , ny(475f), nx(572f + 135f), ny(475f + 197f)),
                buttonC = NPoint(nxRight(1040f), ny(485f)),
                extras = mapOf(EXTRA_CONTINUE to NPoint(0.86f, 0.88f)),
                userConfirmed = false,
            )
        }
    }
}
