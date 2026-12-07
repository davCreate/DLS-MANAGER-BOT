package com.dlsautopilot.overlay

import android.content.Context
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dlsautopilot.DlsAutopilotApp
import com.dlsautopilot.core.calibration.CalibrationProfile
import com.dlsautopilot.core.calibration.NPoint
import com.dlsautopilot.core.model.NormRect
import com.dlsautopilot.data.EventEntity
import com.dlsautopilot.input.AutopilotAccessibilityService
import com.dlsautopilot.ui.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Real screen size in px (the coordinate space of injected gestures). */
@Suppress("DEPRECATION")
fun realScreenSize(context: Context): Pair<Int, Int> {
    val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    return if (Build.VERSION.SDK_INT >= 30) {
        val b = wm.currentWindowMetrics.bounds
        b.width() to b.height()
    } else {
        val m = DisplayMetrics(); wm.defaultDisplay.getRealMetrics(m); m.widthPixels to m.heightPixels
    }
}

fun profileNameFor(w: Int, h: Int) = "${maxOf(w, h)}x${minOf(w, h)}"

/** Offset of this window's origin on the screen, so window-local touches map to screen px. */
@Composable
private fun rememberWindowOrigin(): () -> Offset {
    val view = LocalView.current
    return remember(view) {
        {
            val loc = IntArray(2); view.getLocationOnScreen(loc); Offset(loc[0].toFloat(), loc[1].toFloat())
        }
    }
}

// ====================================================================== calibration

private enum class Handle(val label: String, val color: Color) {
    JOY("Joystick centre", Palette.Green), JOY_R("Joystick radius", Palette.Green),
    A("A (shoot / tackle)", Palette.Cyan), B("B (pass / press)", Palette.Amber), B_R("B radius", Palette.Amber),
    MM_TL("Minimap top-left", Color.White), MM_BR("Minimap bottom-right", Color.White),
    C("C (cross / switch)", Color(0xFFBB86FC)),
    CONTINUE("Continue (menus/HT/FT)", Color(0xFF4DD0E1)),
}

/**
 * Full-screen, semi-transparent calibration editor drawn over the game. The user drags each marker
 * onto the game's own controls. Positions are stored normalised to the current screen (x / width,
 * y / height; radii / height) under a per-resolution profile name.
 */
@Composable
fun CalibrationOverlay(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val app = DlsAutopilotApp.instance
    val scope = rememberCoroutineScope()
    val origin = rememberWindowOrigin()
    val (sw, sh) = remember { realScreenSize(ctx) }
    val name = remember { profileNameFor(sw, sh) }
    var errors by remember { mutableStateOf<List<String>>(emptyList()) }
    var status by remember { mutableStateOf("Drag every marker onto the matching game control, then SAVE.") }
    val pos = remember { mutableStateListOf<Offset>() }
    var loaded by remember { mutableStateOf(false) }
    var base by remember { mutableStateOf<CalibrationProfile?>(null) }

    LaunchedEffect(Unit) {
        val existing = withContext(Dispatchers.IO) { app.calibrations.load(name) }
        val p = existing ?: CalibrationProfile.defaultFor(sw, sh)
        base = p
        fun px(n: NPoint) = Offset(n.x * sw, n.y * sh)
        val jc = px(p.joystickCenter)
        val bb = px(p.buttonB)
        pos.clear()
        pos.addAll(listOf(
            jc, jc + Offset(p.joystickRadius * sh, 0f), px(p.buttonA), bb, bb + Offset(p.buttonBRadius * sh, 0f),
            Offset(p.minimap.left * sw, p.minimap.top * sh), Offset(p.minimap.right * sw, p.minimap.bottom * sh),
            px(p.effectiveButtonC()), px(p.effectiveContinuePoint()),
        ))
        status = if (existing != null) "Loaded saved profile $name${if (existing.userConfirmed) "" else " (not confirmed)"}"
        else "No saved profile for $name: showing estimated default positions. Adjust them."
        loaded = true
    }

    fun build(): CalibrationProfile? {
        val b = base ?: return null
        fun n(o: Offset) = NPoint(o.x / sw, o.y / sh)
        val joyR = (pos[1] - pos[0]).getDistance() / sh
        val bR = (pos[4] - pos[3]).getDistance() / sh
        val tl = pos[5]; val br = pos[6]
        val extras = b.extras.toMutableMap().apply {
            put(CalibrationProfile.EXTRA_CONTINUE, n(pos[8]))
        }
        return b.copy(
            name = name, aspect = sw.toFloat() / sh,
            joystickCenter = n(pos[0]), joystickRadius = joyR, buttonA = n(pos[2]), buttonB = n(pos[3]), buttonBRadius = bR,
            minimap = NormRect(minOf(tl.x, br.x) / sw, minOf(tl.y, br.y) / sh, maxOf(tl.x, br.x) / sw, maxOf(tl.y, br.y) / sh),
            buttonC = n(pos[7]),
            extras = extras,
            userConfirmed = true,
        )
    }

    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.25f))) {
        if (loaded && pos.size == Handle.entries.size) {
            val o = origin()
            Canvas(Modifier.fillMaxSize()) {
                val jc = pos[0] - o
                drawCircle(Palette.Green, (pos[1] - pos[0]).getDistance(), jc, style = Stroke(3f))
                drawCircle(Palette.Amber, (pos[4] - pos[3]).getDistance(), pos[3] - o, style = Stroke(3f))
                val tl = pos[5] - o; val br = pos[6] - o
                drawRect(Color.White, Offset(minOf(tl.x, br.x), minOf(tl.y, br.y)),
                    Size(kotlin.math.abs(br.x - tl.x), kotlin.math.abs(br.y - tl.y)), style = Stroke(3f))
            }
            Handle.entries.forEachIndexed { i, h ->
                Marker(h, pos[i] - o) { d ->
                    pos[i] = pos[i] + d
                    // Moving a centre carries its radius handle along.
                    if (h == Handle.JOY) pos[1] = pos[1] + d
                    if (h == Handle.B) pos[4] = pos[4] + d
                }
            }
        }
        Column(
            Modifier.align(Alignment.TopCenter).padding(top = 8.dp).width(420.dp)
                .background(Palette.Bg.copy(alpha = 0.9f), RoundedCornerShape(12.dp)).padding(10.dp)
        ) {
            Text("Calibration · $name", color = Palette.Green, fontSize = 13.sp)
            Text(status, color = Palette.Text, fontSize = 11.sp)
            errors.forEach { Text("• $it", color = Palette.Red, fontSize = 11.sp) }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                PanelButton("SAVE", Palette.Green, Modifier.weight(1f)) {
                    val p = build() ?: return@PanelButton
                    val errs = p.validate()
                    errors = errs
                    if (errs.isEmpty()) {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                app.calibrations.save(p)
                                app.db.events().insert(EventEntity(ts = System.currentTimeMillis(), sessionId = null, type = "calibration", message = "saved profile $name"))
                            }
                            app.settings.update { it.copy(activeCalibration = name) }
                            app.engine.reloadCalibration()
                            status = "Saved and activated $name"
                        }
                    }
                }
                PanelButton("RESET", Palette.Cyan, Modifier.weight(1f)) {
                    val d = CalibrationProfile.defaultFor(sw, sh)
                    base = d
                    val jc = Offset(d.joystickCenter.x * sw, d.joystickCenter.y * sh)
                    val bb = Offset(d.buttonB.x * sw, d.buttonB.y * sh)
                    pos[0] = jc; pos[1] = jc + Offset(d.joystickRadius * sh, 0f)
                    pos[2] = Offset(d.buttonA.x * sw, d.buttonA.y * sh); pos[3] = bb; pos[4] = bb + Offset(d.buttonBRadius * sh, 0f)
                    pos[5] = Offset(d.minimap.left * sw, d.minimap.top * sh); pos[6] = Offset(d.minimap.right * sw, d.minimap.bottom * sh)
                    status = "Reset to estimated defaults (not saved)"
                }
                PanelButton("CLOSE", Palette.Muted, Modifier.weight(1f), onClose)
            }
        }
    }
}

@Composable
private fun Marker(h: Handle, at: Offset, onDrag: (Offset) -> Unit) {
    val sizeDp = 44.dp
    val half = with(LocalDensity.current) { (sizeDp.toPx() / 2) }
    Box(
        Modifier
            .offset { IntOffset((at.x - half).roundToInt(), (at.y - half).roundToInt()) }
            .size(sizeDp)
            .border(2.dp, h.color, CircleShape)
            .background(h.color.copy(alpha = 0.25f), CircleShape)
            .pointerInput(h) { detectDragGestures { c, d -> c.consume(); onDrag(d) } },
        contentAlignment = Alignment.Center,
    ) {
        Text(h.name.replace("_", " "), color = Color.White, fontSize = 8.sp)
    }
}

// ====================================================================== input test

data class InputTestResult(val name: String, val passed: Boolean, val detail: String)

object InputTestResults {
    private val _results = MutableStateFlow<List<InputTestResult>>(emptyList())
    val results: StateFlow<List<InputTestResult>> = _results
    internal fun set(r: List<InputTestResult>) { _results.value = r }
}

private data class Touch(val id: Long, val type: String, val x: Float, val y: Float, val t: Long)

/**
 * Safe input test: a full-screen touch pad is placed OVER the game, so injected gestures land on
 * the pad and never reach the game. Each step injects a gesture through the accessibility service
 * and checks that the pad received touches at the expected screen positions.
 */
@Composable
fun InputTestOverlay(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val app = DlsAutopilotApp.instance
    val scope = rememberCoroutineScope()
    val origin = rememberWindowOrigin()
    val touches = remember { ArrayList<Touch>() }
    val log = remember { mutableStateListOf<String>() }
    var running by remember { mutableStateOf(false) }
    val drawn = remember { mutableStateListOf<Offset>() }

    suspend fun runTests() {
        running = true
        log.clear()
        val results = ArrayList<InputTestResult>()
        val acc = AutopilotAccessibilityService.instance.value
        if (acc == null) {
            results += InputTestResult("accessibility", false, "service not connected")
            log += "FAILED: accessibility service not connected"
            InputTestResults.set(results); running = false; return
        }
        val (sw, sh) = realScreenSize(ctx)
        val cal = withContext(Dispatchers.IO) { app.calibrations.load(app.settings.settings.value.activeCalibration) }
            ?: CalibrationProfile.defaultFor(sw, sh)
        val g = acc.gestures
        val tol = 0.03f * sh + 6f

        fun near(x: Float, y: Float, from: Long, type: String? = null) = synchronized(touches) {
            touches.any { it.t >= from && (type == null || it.type == type) && hypot(it.x - x, it.y - y) < tol }
        }

        suspend fun cb(block: ((Boolean) -> Unit) -> Unit): Boolean = suspendCancellableCoroutine { c ->
            block { ok -> if (c.isActive) c.resume(ok) }
        }

        // 1. Tap at A.
        for ((label, pt) in listOf("tap A" to cal.buttonA, "tap B" to cal.buttonB)) {
            val p = pt.toPx(sw, sh)
            val t0 = System.currentTimeMillis()
            val ok = cb { g.testTap(p.x, p.y, it) }
            delay(150)
            val seen = near(p.x, p.y, t0, "down")
            results += InputTestResult(label, ok && seen, "dispatched=$ok received=$seen at (${p.x.toInt()},${p.y.toInt()})")
            log += "${if (ok && seen) "PASSED" else "FAILED"}: $label"
        }

        // 2. Joystick swipe.
        run {
            val c = cal.joystickCenter.toPx(sw, sh)
            val end = cal.joystickPoint(com.dlsautopilot.core.model.Vec2(1f, 0f), sw, sh)
            val t0 = System.currentTimeMillis()
            val ok = cb { g.testSwipe(c.x, c.y, end.x, end.y, 300, it) }
            delay(150)
            val down = near(c.x, c.y, t0, "down")
            val reached = near(end.x, end.y, t0)
            results += InputTestResult("joystick swipe", ok && down && reached, "dispatched=$ok down=$down reachedEnd=$reached")
            log += "${if (ok && down && reached) "PASSED" else "FAILED"}: joystick swipe"
        }

        // 3. Real gesture engine: hold stick + button together, then emergency release.
        run {
            val c = cal.joystickCenter.toPx(sw, sh)
            val up = cal.joystickPoint(com.dlsautopilot.core.model.Vec2(0f, 1f), sw, sh)
            val a = cal.buttonA.toPx(sw, sh)
            val t0 = System.currentTimeMillis()
            g.arm()
            g.setJoystick(c.x to c.y, up.x to up.y, 1500)
            g.pressButton("A", a.x, a.y, 300)
            delay(700)
            val stickHeld = near(up.x, up.y, t0)
            val aSeen = near(a.x, a.y, t0, "down")
            val tRel = System.currentTimeMillis()
            g.releaseAll("input test")
            delay(400)
            val activeAfter = synchronized(touches) {
                // Pointers that went down before release and have no later "up".
                val ids = touches.filter { it.type == "down" && it.t >= t0 }.map { it.id }.toSet()
                ids.count { id -> touches.none { it.id == id && it.type == "up" } }
            }
            val engineHeld = g.status.value.joystickHeld || g.status.value.buttonHeld != null
            val ok = stickHeld && aSeen && activeAfter == 0 && !engineHeld
            results += InputTestResult("hold + release", ok,
                "stickHeld=$stickHeld buttonA=$aSeen pointersStillDown=$activeAfter engineHeld=$engineHeld (release ${System.currentTimeMillis() - tRel - 400}ms+)")
            log += "${if (ok) "PASSED" else "FAILED"}: simultaneous hold + emergency release"
        }

        InputTestResults.set(results)
        val passed = results.count { it.passed }
        withContext(Dispatchers.IO) {
            app.db.events().insert(EventEntity(ts = System.currentTimeMillis(), sessionId = null, type = "input_test",
                message = "$passed/${results.size} passed: " + results.joinToString("; ") { "${it.name}=${it.passed} (${it.detail})" }))
        }
        log += "$passed/${results.size} steps passed"
        running = false
    }

    Box(
        Modifier.fillMaxSize().background(Color(0xCC05080B)).pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val e = awaitPointerEvent()
                    val o = origin()
                    val now = System.currentTimeMillis()
                    for (ch in e.changes) {
                        val type = when {
                            ch.changedToDownIgnoreConsumed() -> "down"
                            ch.changedToUpIgnoreConsumed() -> "up"
                            else -> "move"
                        }
                        val sp = ch.position + o
                        synchronized(touches) { touches += Touch(ch.id.value, type, sp.x, sp.y, now); if (touches.size > 2000) touches.subList(0, 500).clear() }
                        if (drawn.size > 400) drawn.removeRange(0, 100)
                        drawn += ch.position
                    }
                }
            }
        }
    ) {
        Canvas(Modifier.fillMaxSize()) { drawn.forEach { drawCircle(Palette.Cyan, 6f, it) } }
        Column(
            Modifier.align(Alignment.TopCenter).padding(top = 8.dp).width(420.dp)
                .background(Palette.Bg, RoundedCornerShape(12.dp)).padding(10.dp)
        ) {
            Text("Safe input test", color = Palette.Green, fontSize = 13.sp)
            Text("Gestures land on this pad, not on the game. Do not touch the screen during the test.", color = Palette.Text, fontSize = 11.sp)
            log.forEach { Text(it, color = if (it.startsWith("PASSED")) Palette.Green else if (it.startsWith("FAILED")) Palette.Red else Palette.Text, fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                PanelButton(if (running) "RUNNING…" else "RUN TEST", Palette.Green, Modifier.weight(1f)) {
                    if (!running) scope.launch { delay(300); runTests() }
                }
                PanelButton("CLOSE", Palette.Muted, Modifier.weight(1f)) {
                    AutopilotAccessibilityService.instance.value?.gestures?.releaseAll("input test closed")
                    onClose()
                }
            }
        }
    }
}
