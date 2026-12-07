package com.dlsautopilot.overlay

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dlsautopilot.DlsAutopilotApp
import com.dlsautopilot.core.policy.ManagerMentality
import com.dlsautopilot.core.state.GameState
import com.dlsautopilot.engine.AgentState
import com.dlsautopilot.engine.EngineStatus
import com.dlsautopilot.ui.Palette

/** Compact floating control panel. Every value shown comes from [EngineStatus]; unknown values show "—". */
@Composable
fun OverlayPanel(
    onDrag: (Float, Float) -> Unit,
    onStart: () -> Unit,
    onClose: () -> Unit,
    onCalibrate: () -> Unit,
) {
    val app = DlsAutopilotApp.instance
    val st by app.engine.status.collectAsState()
    val settings by app.settings.settings.collectAsState()
    val msg by AutopilotService.message.collectAsState()
    var expanded by remember { mutableStateOf(false) }
    var settingsOpen by remember { mutableStateOf(false) }

    Column(
        Modifier
            .width(300.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Palette.Bg.copy(alpha = 0.92f))
            .border(1.dp, Palette.Green.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
            .padding(8.dp)
    ) {
        // Header: drag handle + state + collapse + close.
        Row(
            Modifier.fillMaxWidth().pointerInput(Unit) {
                detectDragGestures { change, drag -> change.consume(); onDrag(drag.x, drag.y) }
            },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.DragIndicator, null, tint = Palette.Muted, modifier = Modifier.size(18.dp))
            Box(Modifier.padding(horizontal = 6.dp).size(10.dp).clip(CircleShape).background(agentColor(st.agent)))
            Column(Modifier.weight(1f)) {
                Text("AI ${st.agent.label()}", color = Palette.Text, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Text(gameLine(st), color = Palette.Cyan, fontSize = 11.sp)
            }
            IconButton(onClick = { expanded = !expanded }, modifier = Modifier.size(32.dp)) {
                Icon(if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, "details", tint = Palette.Muted)
            }
            IconButton(onClick = onClose, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Filled.Close, "close overlay", tint = Palette.Muted)
            }
        }

        Spacer(Modifier.height(6.dp))
        // Controls.
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
            when (st.agent) {
                AgentState.RUNNING -> PanelButton("PAUSE", Palette.Amber, Modifier.weight(1f)) { app.engine.pause() }
                AgentState.PAUSED -> PanelButton("RESUME", Palette.Green, Modifier.weight(1f)) {
                    // Capture was lost while paused: ask for consent again; the service resumes afterwards.
                    if (!st.captureActive) onStart() else app.engine.resume()?.let { AutopilotService.postMessage(it) }
                }
                else -> PanelButton("START AI", Palette.Green, Modifier.weight(1f), onStart)
            }
            PanelButton("EMERGENCY STOP", Palette.Red, Modifier.weight(1.4f)) { app.engine.emergencyStop() }
        }
        if (st.agent == AgentState.RUNNING) {
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                PanelButton("✕ MISTAKE", Palette.Amber, Modifier.weight(1f)) { app.engine.flagUserFeedback(isError = true) }
                PanelButton("✓ GOOD", Palette.Green, Modifier.weight(1f)) { app.engine.flagUserFeedback(isError = false) }
                val nextMentality = ManagerMentality.entries[(settings.managerMentality.ordinal + 1) % ManagerMentality.entries.size]
                PanelButton("TAC: ${settings.managerMentality.shortLabel()}", Palette.Cyan, Modifier.weight(1f)) {
                    app.settings.update { it.copy(managerMentality = nextMentality) }
                }
            }
        }
        if (msg.isNotEmpty()) Text(msg, color = Palette.Muted, fontSize = 10.sp, modifier = Modifier.padding(top = 4.dp))

        AnimatedVisibility(expanded) {
            Column(Modifier.padding(top = 6.dp)) {
                StatRow("Manager tactic", st.effectiveMentality?.let { "${it.name} (${st.mentalityReason})" } ?: "—")
                StatRow("Mistakes logged", st.mistakesLogged.toString())
                StatRow("Tactical mode", st.mode?.name ?: "—")
                StatRow("Possession", st.possession?.let { "${it.name} (${pct(st.possessionConfidence)})" } ?: "—")
                StatRow("Detection conf.", pct(st.detectionConfidence))
                StatRow("Score", if (st.scoreOurs != null && st.scoreTheirs != null) "${st.scoreOurs} - ${st.scoreTheirs}" else "not detected")
                StatRow("Capture / proc FPS", if (st.captureActive) "%.1f / %.1f".format(st.captureFps, st.processingFps) else "capture off")
                StatRow("Frame time", if (st.captureActive) "${st.processingMs} ms" else "—")
                StatRow("Direction", if (st.directionConfident) "%.0f°".format(st.directionDeg) else "learning")
                StatRow("Inputs", buildString {
                    append(if (st.accessibilityConnected) "accessibility ok" else "accessibility OFF")
                    append(if (st.calibrationOk) ", calibrated" else ", NOT calibrated")
                })
                Text("Action: ${st.currentAction}", color = Palette.Text, fontFamily = FontFamily.Monospace, fontSize = 10.sp,
                    modifier = Modifier.padding(vertical = 4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PanelButton("CALIBRATE", Palette.Cyan, Modifier.weight(1f), onCalibrate)
                    Spacer(Modifier.width(4.dp))
                    IconButton(onClick = { settingsOpen = !settingsOpen }) { Icon(Icons.Filled.Tune, "settings", tint = Palette.Cyan) }
                }
                AnimatedVisibility(settingsOpen) { OverlaySettings() }
            }
        }
    }
}

@Composable
private fun OverlaySettings() {
    val repo = DlsAutopilotApp.instance.settings
    val s by repo.settings.collectAsState()
    Column {
        SettingSlider("Aggressiveness", s.aggressiveness, 0f..1f, pct(s.aggressiveness)) { v -> repo.update { it.copy(aggressiveness = v) } }
        SettingSlider("Decision frequency", s.decisionHz, 2f..12f, "%.0f Hz".format(s.decisionHz)) { v -> repo.update { it.copy(decisionHz = v) } }
        SettingSlider("Movement sensitivity", s.movementSensitivity, 0.3f..1.5f, "%.2f".format(s.movementSensitivity)) { v -> repo.update { it.copy(movementSensitivity = v) } }
        SettingSlider("Action duration", s.actionDurationMs.toFloat(), 100f..800f, "${s.actionDurationMs} ms") { v -> repo.update { it.copy(actionDurationMs = v.toInt()) } }
        SettingSlider("Detection threshold", s.confidenceThreshold, 0.3f..0.9f, pct(s.confidenceThreshold)) { v -> repo.update { it.copy(confidenceThreshold = v) } }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Manager auto-advance (HT/FT)", color = Palette.Text, fontSize = 11.sp, modifier = Modifier.weight(1f))
            Switch(checked = s.managerAutoAdvance, onCheckedChange = { v -> repo.update { it.copy(managerAutoAdvance = v) } })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Debug mode", color = Palette.Text, fontSize = 11.sp, modifier = Modifier.weight(1f))
            Switch(checked = s.debugMode, onCheckedChange = { v -> repo.update { it.copy(debugMode = v) } })
        }
    }
}

@Composable
private fun SettingSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, text: String, onChange: (Float) -> Unit) {
    Column {
        Row {
            Text(label, color = Palette.Text, fontSize = 11.sp, modifier = Modifier.weight(1f))
            Text(text, color = Palette.Cyan, fontSize = 11.sp)
        }
        Slider(
            value = value.coerceIn(range), onValueChange = onChange, valueRange = range,
            modifier = Modifier.height(28.dp),
            colors = SliderDefaults.colors(thumbColor = Palette.Green, activeTrackColor = Palette.Green),
        )
    }
}

@Composable
private fun StatRow(k: String, v: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
        Text(k, color = Palette.Muted, fontSize = 11.sp, modifier = Modifier.weight(1f))
        Text(v, color = Palette.Text, fontSize = 11.sp)
    }
}

@Composable
fun PanelButton(text: String, color: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .clip(RoundedCornerShape(10.dp))
            .background(color.copy(alpha = 0.18f))
            .border(1.dp, color.copy(alpha = 0.7f), RoundedCornerShape(10.dp))
            .pointerInput(onClick) { detectTapGestures(onTap = { onClick() }) }
            .padding(vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = color, fontWeight = FontWeight.Bold, fontSize = 12.sp)
    }
}

private fun AgentState.label() = when (this) {
    AgentState.STOPPED -> "STOPPED"
    AgentState.RUNNING -> "RUNNING"
    AgentState.PAUSED -> "PAUSED"
    AgentState.EMERGENCY_STOPPED -> "E-STOPPED"
}

private fun agentColor(a: AgentState) = when (a) {
    AgentState.RUNNING -> Palette.Green
    AgentState.PAUSED -> Palette.Amber
    AgentState.EMERGENCY_STOPPED -> Palette.Red
    AgentState.STOPPED -> Palette.Muted
}

private fun gameLine(st: EngineStatus): String {
    val g = st.game ?: return if (st.captureActive) "game: waiting for frames" else "game: capture off"
    val blocked = if (g.onlineBlocked) " · ONLINE BLOCKED" else ""
    val playing = if (g.state == GameState.PLAYING) "" else " · inputs off"
    return "game: ${g.state} ${pct(g.confidence)}$playing$blocked"
}

private fun ManagerMentality.shortLabel() = when (this) {
    ManagerMentality.AUTO -> "AUTO"
    ManagerMentality.DEFENSIVE -> "DEF"
    ManagerMentality.BALANCED -> "BAL"
    ManagerMentality.ATTACKING -> "ATT"
    ManagerMentality.ALL_OUT_ATTACK -> "ALL"
}

private fun pct(v: Float) = "${(v * 100).toInt()}%"
