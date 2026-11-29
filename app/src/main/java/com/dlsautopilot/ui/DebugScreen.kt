package com.dlsautopilot.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dlsautopilot.DlsAutopilotApp
import com.dlsautopilot.core.model.Team
import com.dlsautopilot.engine.DebugSnapshot
import com.dlsautopilot.input.AutopilotAccessibilityService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

/** Debug panel: everything comes from the latest [DebugSnapshot] and live engine/input status. */
@Composable
fun DebugScreen() {
    val app = DlsAutopilotApp.instance
    DisposableEffect(Unit) {
        app.engine.debugViewers++
        onDispose { app.engine.debugViewers-- }
    }
    val d by app.engine.debug.collectAsState()
    val st by app.engine.status.collectAsState()
    val acc by AutopilotAccessibilityService.instance.collectAsState()
    val idleFlow = remember { kotlinx.coroutines.flow.MutableStateFlow(com.dlsautopilot.input.InputStatus()) }
    val input by (acc?.gestures?.status ?: idleFlow).collectAsState()
    val events by remember { app.db.events().observeLatest(30) }.collectAsState(emptyList())

    ScreenColumn {
        Text("Debug", color = Palette.Green, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        val snap = d
        if (snap == null) {
            Card { Text(if (st.captureActive) "Waiting for a processed frame…" else "Screen capture is off. Open the overlay and press START (or use setup step 4).",
                color = Palette.Muted, fontSize = 12.sp) }
        } else {
            Card("Captured frame · ${snap.frameW}x${snap.frameH} · ${timeFmt.format(Date(snap.ts))}") { FramePreview(snap) }
            Card("Minimap detections", Palette.Cyan) { MinimapPreview(snap) }
            Card("Detections") { DetectionSummary(snap) }
            Card("Decision", Palette.Cyan) {
                val a = snap.action
                KV("Game state", st.game?.let { "${it.state} ${(it.confidence * 100).toInt()}% · ${it.reason}" } ?: "—")
                if (a == null) Text("No decision on this frame (agent not running or game not PLAYING).", color = Palette.Muted, fontSize = 11.sp)
                else {
                    KV("Mode", a.mode.name)
                    KV("Move (pitch)", "%.2f, %.2f".format(a.move.x, a.move.y))
                    KV("Button", "${a.button} hold ${a.buttonHoldMs} ms")
                    KV("Duration", "${a.durationMs} ms")
                    KV("Confidence", "%.2f".format(a.confidence))
                    Text(a.reason, color = Palette.Text, fontSize = 11.sp)
                }
                KV("Joystick vector (screen)", snap.joystickVector?.let { "%.2f, %.2f".format(it.x, it.y) } ?: "—")
                KV("Attack direction", if (st.directionConfident) "%.0f°".format(st.directionDeg) else "not yet confident")
            }
        }
        Card("Input", Palette.Amber) {
            KV("Accessibility", if (acc != null) "connected" else "not connected")
            KV("Joystick held", if (input.joystickHeld) input.joystickPos?.let { "%.0f, %.0f".format(it.first, it.second) } ?: "yes" else "no")
            KV("Button held", input.buttonHeld ?: "none")
            KV("Segments ok / cancelled / failed", "${input.segmentsCompleted} / ${input.segmentsCancelled} / ${input.dispatchFailures}")
            KV("Last input event", "${input.lastEvent}${if (input.lastEventAt > 0) " @ " + timeFmt.format(Date(input.lastEventAt)) else ""}")
        }
        Card("Performance") {
            KV("Capture FPS", "%.1f".format(st.captureFps))
            KV("Processing FPS", "%.1f".format(st.processingFps))
            KV("Frame processing", "${st.processingMs} ms")
            KV("Heap used", "${(Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1_048_576} MB")
        }
        Card("Event log") {
            events.forEach { e ->
                Text("${timeFmt.format(Date(e.ts))} [${e.type}] ${e.message}", color = Palette.Text, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

/** Frame thumbnail with calibrated control positions and the minimap ROI drawn on top. */
@Composable
fun FramePreview(d: DebugSnapshot) {
    val thumb = d.frameThumb
    if (thumb == null) { Text("Frame thumbnail disabled.", color = Palette.Muted, fontSize = 11.sp); return }
    val img = remember(thumb) { thumb.asImageBitmap() }
    Box(Modifier.fillMaxWidth().aspectRatio(thumb.width.toFloat() / thumb.height)) {
        Image(img, "captured frame", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
        Canvas(Modifier.fillMaxSize()) {
            val c = d.calibration
            val w = size.width; val h = size.height
            val mm = c.minimap
            drawRect(Color.White, Offset(mm.left * w, mm.top * h), Size(mm.width * w, mm.height * h), style = Stroke(2f))
            drawCircle(Palette.Green, c.joystickRadius * h, Offset(c.joystickCenter.x * w, c.joystickCenter.y * h), style = Stroke(2f))
            drawCircle(Palette.Cyan, 0.04f * h, Offset(c.buttonA.x * w, c.buttonA.y * h), style = Stroke(2f))
            drawCircle(Palette.Amber, c.buttonBRadius * h, Offset(c.buttonB.x * w, c.buttonB.y * h), style = Stroke(2f))
            d.joystickVector?.let { v ->
                val o = Offset(c.joystickCenter.x * w, c.joystickCenter.y * h)
                drawLine(Palette.Red, o, Offset(o.x + v.x * c.joystickRadius * h, o.y + v.y * c.joystickRadius * h), strokeWidth = 4f)
            }
        }
    }
    Text("White: minimap ROI · green: joystick · cyan: A · amber: B · red: joystick command", color = Palette.Muted, fontSize = 10.sp,
        modifier = Modifier.padding(top = 4.dp))
}

/** Minimap crop with detection bounding boxes (normalised to the crop). */
@Composable
fun MinimapPreview(d: DebugSnapshot) {
    val bmp = d.minimapImage
    val img = remember(bmp) { bmp.asImageBitmap() }
    Box(Modifier.fillMaxWidth().aspectRatio(bmp.width.toFloat() / bmp.height.coerceAtLeast(1))) {
        Image(img, "minimap", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
        Canvas(Modifier.fillMaxSize()) {
            d.minimap.boxes.forEach { b ->
                val col = when (b.label) { "ball" -> Color.Yellow; "ours" -> Palette.Green; "theirs" -> Palette.Red; else -> Color.Gray }
                drawRect(col, Offset(b.rect.left * size.width, b.rect.top * size.height),
                    Size(b.rect.width * size.width, b.rect.height * size.height), style = Stroke(2f))
            }
        }
    }
    Text("yellow: ball · green: our team · red: opponents · grey: unassigned", color = Palette.Muted, fontSize = 10.sp,
        modifier = Modifier.padding(top = 4.dp))
}

@Composable
fun DetectionSummary(d: DebugSnapshot) {
    val o = d.observation
    val mm = d.minimap
    CheckRow("Minimap found", mm.valid, "not found")
    KV("Minimap confidence", "%.2f (pitch %.0f%%)".format(mm.confidence, mm.pitchFraction * 100))
    KV("Team colours stable", if (mm.teamColorsStable) "yes" else "no")
    CheckRow("Ball", o.ball.valid, "not detected")
    if (o.ball.valid) KV("Ball (pitch)", "%.2f, %.2f · conf %.2f".format(o.ball.position.x, o.ball.position.y, o.ball.confidence))
    KV("Teammates / opponents", "${o.teammates.size} / ${o.opponents.size}")
    o.teammates.take(11).joinToString("  ") { "%.2f,%.2f".format(it.position.x, it.position.y) }.takeIf { it.isNotEmpty() }?.let {
        Text("ours: $it", color = Palette.Green, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
    }
    o.opponents.take(11).joinToString("  ") { "%.2f,%.2f".format(it.position.x, it.position.y) }.takeIf { it.isNotEmpty() }?.let {
        Text("theirs: $it", color = Palette.Red, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
    }
    KV("Possession", "${o.possession.possession} %.2f (${o.possession.source})".format(o.possession.confidence))
    KV("Possession template hold / lost", "%.2f / %.2f".format(d.possessionScores.first, d.possessionScores.second))
    KV("Score", o.score?.let { "${it.ours}-${it.theirs} (%.2f)".format(it.confidence) } ?: "not read")
    KV("HUD visible", if (o.hudVisible) "yes" else "no")
    KV("Detection confidence", "%.2f".format(o.detectionConfidence))
    if (d.ocrText.isNotBlank()) Text("OCR: ${d.ocrText.take(120)}", color = Palette.Muted, fontSize = 10.sp)
    @Suppress("UNUSED_VARIABLE") val unused = Team.OURS
}
