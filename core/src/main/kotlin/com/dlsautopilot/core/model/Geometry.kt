package com.dlsautopilot.core.model

import kotlinx.serialization.Serializable
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * 2D vector. In pitch coordinates x is left(-1)..right(+1) and y is own goal(-1)..opponent goal(+1),
 * matching the DLS minimap (own goal always at the bottom) and the joystick (+y = up on screen).
 */
@Serializable
data class Vec2(val x: Float, val y: Float) {
    operator fun plus(o: Vec2) = Vec2(x + o.x, y + o.y)
    operator fun minus(o: Vec2) = Vec2(x - o.x, y - o.y)
    operator fun times(k: Float) = Vec2(x * k, y * k)
    operator fun div(k: Float) = Vec2(x / k, y / k)
    fun length(): Float = hypot(x, y)
    fun dist(o: Vec2): Float = hypot(x - o.x, y - o.y)
    fun dot(o: Vec2): Float = x * o.x + y * o.y
    fun normalized(): Vec2 {
        val l = length()
        return if (l < 1e-6f) ZERO else Vec2(x / l, y / l)
    }
    fun clampLength(max: Float): Vec2 {
        val l = length()
        return if (l <= max || l < 1e-6f) this else this * (max / l)
    }
    fun rotated(radians: Float): Vec2 {
        val c = cos(radians)
        val s = sin(radians)
        return Vec2(x * c - y * s, x * s + y * c)
    }
    fun angle(): Float = atan2(y, x)

    companion object {
        val ZERO = Vec2(0f, 0f)
        val OPPONENT_GOAL = Vec2(0f, 1f)
        val OWN_GOAL = Vec2(0f, -1f)
    }
}

/** Axis-aligned rectangle in normalized [0,1] screen coordinates. */
@Serializable
data class NormRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    fun isValid() = width > 0.005f && height > 0.005f &&
        left >= -0.01f && top >= -0.01f && right <= 1.01f && bottom <= 1.01f
}
