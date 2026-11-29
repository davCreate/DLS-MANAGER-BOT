package com.dlsautopilot.input

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Result of the latest gesture dispatch, shown in the debug panel. */
data class InputStatus(
    val joystickHeld: Boolean = false,
    val joystickPos: Pair<Float, Float>? = null,
    val buttonHeld: String? = null,
    val segmentsCompleted: Long = 0,
    val segmentsCancelled: Long = 0,
    val dispatchFailures: Long = 0,
    val lastEvent: String = "idle",
    val lastEventAt: Long = 0,
)

/** Seam over AccessibilityService.dispatchGesture (callbacks delivered on the main looper). */
fun interface GestureDispatcher {
    fun dispatch(g: GestureDescription, cb: AccessibilityService.GestureResultCallback): Boolean
}

/**
 * Drives the virtual joystick and buttons with AccessibilityService gestures.
 *
 * Android cancels an in-progress gesture whenever a new one is dispatched, so the joystick and a
 * button must be part of the SAME gesture. The engine therefore runs a self-clocked loop of short
 * segments ([segmentMs]): each segment is one GestureDescription containing the continued joystick
 * stroke (StrokeDescription.continueStroke, willContinue = true) plus, optionally, a button stroke.
 * The next segment is dispatched from the completion callback with the newest targets.
 *
 * Safety:
 *  - [releaseAll] stops new presses immediately and lifts every pointer in the next segment
 *    (at most one segment, ~[segmentMs] ms, later). A cancelled gesture lifts its pointers itself.
 *  - A joystick target expires after its deadline, so a stalled agent cannot leave the stick held.
 *  - Only one button stroke at a time; queued presses are bounded.
 * All methods are thread-safe; gesture work runs on the main looper.
 */
class GestureEngine(
    private val dispatcher: GestureDispatcher,
    private val segmentMs: Long = 100,
    private val clock: () -> Long = { SystemClock.uptimeMillis() },
) {
    constructor(service: AccessibilityService, segmentMs: Long = 100) : this(
        GestureDispatcher { g, cb -> service.dispatchGesture(g, cb, Handler(Looper.getMainLooper())) },
        segmentMs,
    )

    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()

    // Desired state (guarded by lock).
    private var joyCenter: Pair<Float, Float>? = null
    private var joyTarget: Pair<Float, Float>? = null
    private var joyDeadline = 0L
    private val pendingPresses = ArrayDeque<Press>()
    private var halted = true

    // Main-thread state of the strokes that are physically down.
    private var joyStroke: GestureDescription.StrokeDescription? = null
    private var joyPos: Pair<Float, Float>? = null
    private var btnStroke: GestureDescription.StrokeDescription? = null
    private var btnPos: Pair<Float, Float>? = null
    private var btnName: String? = null
    private var btnRemaining = 0L
    private var btnZig = false
    private var inFlight = false

    private val _status = MutableStateFlow(InputStatus())
    val status: StateFlow<InputStatus> = _status

    private data class Press(val name: String, val x: Float, val y: Float, val holdMs: Long)

    /** Allows input again after [releaseAll]. */
    fun arm() = synchronized(lock) { halted = false }

    val armed: Boolean get() = synchronized(lock) { !halted }

    /**
     * Joystick: press at [center] and move to [target] (screen px). Held until [validForMs] elapses
     * or a new target arrives. Pass target = null to release the stick.
     */
    fun setJoystick(center: Pair<Float, Float>, target: Pair<Float, Float>?, validForMs: Long) {
        synchronized(lock) {
            if (halted) return
            joyCenter = center
            joyTarget = target
            joyDeadline = clock() + validForMs
        }
        main.post { pump() }
    }

    fun pressButton(name: String, x: Float, y: Float, holdMs: Long) {
        synchronized(lock) {
            if (halted) return
            if (pendingPresses.size >= 2) pendingPresses.removeFirst()
            pendingPresses.addLast(Press(name, x, y, holdMs.coerceIn(30, 1500)))
        }
        main.post { pump() }
    }

    /** Emergency/pause: no further presses; every held pointer is lifted in the next segment. */
    fun releaseAll(reason: String) {
        synchronized(lock) {
            halted = true
            joyTarget = null
            pendingPresses.clear()
        }
        main.post {
            btnRemaining = 0
            update("released: $reason")
            pump()
        }
    }

    /**
     * Soft release while staying armed (e.g. the game left PLAYING): drop the joystick target and
     * queued presses and end a held button early. Pointers lift in the next segment.
     */
    fun idle(reason: String) {
        synchronized(lock) {
            joyTarget = null
            pendingPresses.clear()
        }
        main.post {
            btnRemaining = 0
            if (joyStroke != null || btnStroke != null) update("idle: $reason")
            pump()
        }
    }

    /** Single tap for the wizard's input test (not used during gameplay). */
    fun testTap(x: Float, y: Float, cb: (Boolean) -> Unit) {
        main.post {
            if (inFlight || joyStroke != null || btnStroke != null) { cb(false); return@post }
            val s = GestureDescription.StrokeDescription(Path().apply { moveTo(x, y) }, 0, 60)
            val ok = dispatcher.dispatch(GestureDescription.Builder().addStroke(s).build(), object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) = cb(true)
                override fun onCancelled(g: GestureDescription?) = cb(false)
            })
            if (!ok) cb(false)
        }
    }

    /** Single swipe for the wizard's joystick test. */
    fun testSwipe(x0: Float, y0: Float, x1: Float, y1: Float, durMs: Long, cb: (Boolean) -> Unit) {
        main.post {
            if (inFlight || joyStroke != null || btnStroke != null) { cb(false); return@post }
            val p = Path().apply { moveTo(x0, y0); lineTo(x1, y1) }
            val s = GestureDescription.StrokeDescription(p, 0, durMs)
            val ok = dispatcher.dispatch(GestureDescription.Builder().addStroke(s).build(), object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) = cb(true)
                override fun onCancelled(g: GestureDescription?) = cb(false)
            })
            if (!ok) cb(false)
        }
    }

    private fun pump() {
        if (inFlight) return
        val now = clock()
        val center: Pair<Float, Float>?
        var target: Pair<Float, Float>?
        var press: Press? = null
        synchronized(lock) {
            if (joyTarget != null && now > joyDeadline) joyTarget = null // stale command: release
            center = joyCenter
            target = joyTarget
            if (btnStroke == null && pendingPresses.isNotEmpty()) press = pendingPresses.removeFirst()
            if (halted) { target = null; press = null }
        }

        val builder = GestureDescription.Builder()
        var strokes = 0
        var nextJoy: GestureDescription.StrokeDescription? = null
        var nextJoyPos: Pair<Float, Float>? = null

        // Joystick stroke.
        val js = joyStroke
        val t = target
        if (js == null && t != null && center != null) {
            val path = Path().apply { moveTo(center.first, center.second); lineTo(t.first, t.second) }
            nextJoy = GestureDescription.StrokeDescription(path, 0, segmentMs, true)
            nextJoyPos = t
        } else if (js != null) {
            val from = joyPos!!
            if (t != null) {
                val path = Path().apply { moveTo(from.first, from.second); lineTo(t.first, t.second) }
                nextJoy = js.continueStroke(path, 0, segmentMs, true)
                nextJoyPos = t
            } else {
                // Lift: short final segment at the current position.
                val path = Path().apply { moveTo(from.first, from.second); lineTo(from.first + 0.5f, from.second) }
                nextJoy = js.continueStroke(path, 0, 10, false)
                nextJoyPos = null
            }
        }
        if (nextJoy != null) { builder.addStroke(nextJoy); strokes++ }

        // Button stroke.
        var nextBtn: GestureDescription.StrokeDescription? = null
        var nextBtnRemaining = 0L
        var nextBtnEnd: Pair<Float, Float>? = null
        val bs = btnStroke
        if (bs != null) {
            // A continued stroke must start where the previous segment ended: zig-zag by 0.5 px.
            val pos = btnPos!!
            val nx = if (btnZig) pos.first - 0.5f else pos.first + 0.5f
            val path = Path().apply { moveTo(pos.first, pos.second); lineTo(nx, pos.second) }
            nextBtnEnd = nx to pos.second
            if (btnRemaining > segmentMs) {
                nextBtn = bs.continueStroke(path, 0, segmentMs, true)
                nextBtnRemaining = btnRemaining - segmentMs
            } else {
                nextBtn = bs.continueStroke(path, 0, btnRemaining.coerceAtLeast(10), false)
                nextBtnRemaining = 0
            }
        } else if (press != null) {
            val p = press!!
            val path = Path().apply { moveTo(p.x, p.y) }
            val hold = p.holdMs
            if (hold > segmentMs) {
                // A held stroke must be a line to be continuable; use a 0.5 px line.
                val line = Path().apply { moveTo(p.x, p.y); lineTo(p.x + 0.5f, p.y) }
                nextBtn = GestureDescription.StrokeDescription(line, 0, segmentMs, true)
                nextBtnRemaining = hold - segmentMs
                nextBtnEnd = (p.x + 0.5f) to p.y
            } else {
                nextBtn = GestureDescription.StrokeDescription(path, 0, hold, false)
            }
            btnName = p.name
        }
        if (nextBtn != null) { builder.addStroke(nextBtn); strokes++ }

        if (strokes == 0) {
            joyStroke = null; joyPos = null; btnStroke = null; btnName = null
            update(if (synchronized(lock) { halted }) "all inputs released" else "idle")
            return
        }

        val gesture = builder.build()
        val joyContinues = nextJoyPos != null
        val btnContinues = nextBtnRemaining > 0
        inFlight = true
        val ok = try {
            dispatcher.dispatch(gesture, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) {
                    inFlight = false
                    joyStroke = if (joyContinues) nextJoy else null
                    joyPos = if (joyContinues) nextJoyPos else null
                    btnStroke = if (btnContinues) nextBtn else null
                    btnPos = if (btnContinues) nextBtnEnd else null
                    btnZig = !btnZig
                    btnRemaining = if (btnContinues && synchronized(lock) { !halted }) nextBtnRemaining else 0
                    if (!btnContinues) btnName = null
                    val s = _status.value
                    _status.value = s.copy(segmentsCompleted = s.segmentsCompleted + 1, joystickHeld = joyContinues,
                        joystickPos = joyPos, buttonHeld = if (btnContinues) btnName else null)
                    pump()
                }

                override fun onCancelled(g: GestureDescription?) {
                    // The system lifted all pointers of this gesture. Start fresh.
                    inFlight = false
                    joyStroke = null; joyPos = null; btnStroke = null; btnName = null; btnRemaining = 0
                    val s = _status.value
                    _status.value = s.copy(segmentsCancelled = s.segmentsCancelled + 1, joystickHeld = false,
                        joystickPos = null, buttonHeld = null, lastEvent = "gesture cancelled", lastEventAt = System.currentTimeMillis())
                    main.postDelayed({ pump() }, 50)
                }
            })
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "gesture rejected", e)
            false
        } catch (e: IllegalStateException) {
            Log.w(TAG, "gesture rejected", e)
            false
        }
        if (!ok) {
            inFlight = false
            joyStroke = null; joyPos = null; btnStroke = null; btnName = null; btnRemaining = 0
            val s = _status.value
            _status.value = s.copy(dispatchFailures = s.dispatchFailures + 1, joystickHeld = false, buttonHeld = null,
                lastEvent = "dispatchGesture failed", lastEventAt = System.currentTimeMillis())
            main.postDelayed({ pump() }, 200)
        } else if (press != null) {
            update("press ${press!!.name} ${press!!.holdMs}ms")
        }
    }

    private fun update(event: String) {
        _status.value = _status.value.copy(lastEvent = event, lastEventAt = System.currentTimeMillis(),
            joystickHeld = joyStroke != null, joystickPos = joyPos, buttonHeld = btnName)
    }

    companion object {
        private const val TAG = "GestureEngine"
    }
}
