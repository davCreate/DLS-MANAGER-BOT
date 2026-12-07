package com.dlsautopilot.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dlsautopilot.DlsAutopilotApp
import com.dlsautopilot.core.learning.ParamChange
import com.dlsautopilot.core.learning.PerformanceMetrics
import com.dlsautopilot.data.AppJson
import com.dlsautopilot.data.MatchSessionEntity
import com.dlsautopilot.data.PolicyVersionEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val fmt = SimpleDateFormat("MMM d HH:mm", Locale.US)

private fun metricsOf(s: MatchSessionEntity): PerformanceMetrics? =
    s.metricsJson?.let { runCatching { AppJson.decodeFromString<PerformanceMetrics>(it) }.getOrNull() }

private fun changesOf(p: PolicyVersionEntity): List<ParamChange> =
    p.changesJson?.let { runCatching { AppJson.decodeFromString<List<ParamChange>>(it) }.getOrNull() } ?: emptyList()

/**
 * Learning dashboard. Three clearly separated layers:
 *  1. data collection (decisions and sessions stored in Room),
 *  2. adaptive parameter updates (bounded, rule-based, versioned),
 *  3. neural-network training (offline Python pipeline only; nothing on the device).
 */
@Composable
fun LearningScreen() {
    val app = DlsAutopilotApp.instance
    val db = app.db
    val decisions by remember { db.decisions().observeCount() }.collectAsState(0)
    val sessionCount by remember { db.sessions().observeCount() }.collectAsState(0)
    val sessions by remember { db.sessions().observeAll() }.collectAsState(emptyList())
    val policies by remember { db.policies().observeAll() }.collectAsState(emptyList())
    val events by remember { db.events().observeLatest(40) }.collectAsState(emptyList())
    val settings by app.settings.settings.collectAsState()
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var dbBytes by remember { mutableLongStateOf(0L) }
    var msg by remember { mutableStateOf("") }
    LaunchedEffect(decisions) {
        dbBytes = withContext(Dispatchers.IO) {
            listOf("dls_autopilot.db", "dls_autopilot.db-wal").sumOf { ctx.getDatabasePath(it).takeIf { f -> f.exists() }?.length() ?: 0L }
        }
    }
    val active = policies.firstOrNull { it.active }
    val activeCtx = remember(active) { active?.let { app.policies.contextualModelOf(it) } }
    val learningEvents = events.filter { it.type.startsWith("learning") || it.type.startsWith("policy") || it.type.startsWith("feedback") }

    ScreenColumn {
        Text("Learning", color = Palette.Green, fontSize = 22.sp, fontWeight = FontWeight.Bold)

        Card("1 · Data collection") {
            KV("Recorded decisions", decisions.toString())
            KV("Recorded sessions", sessionCount.toString())
            KV("Experience database size", "%.1f MB".format(dbBytes / 1_048_576.0))
            Text("Each decision stores the observation summary (ball, players, possession), the chosen mode, movement, button and duration, " +
                "and the outcome observed afterwards. No full-resolution screenshots are stored.", color = Palette.Muted, fontSize = 11.sp)
        }

        Card("2 · Error-and-Improvement learning", Palette.Cyan) {
            KV("Active policy", active?.let { "${it.modelId} ${it.version} (${it.kind})" } ?: "—")
            KV("Auto-activate new versions", if (settings.autoApplyAdaptiveUpdates) "on" else "off (kept as candidates)")
            KV("Versions stored", policies.size.toString())
            Text("At half-time, match end, or on live 'Mistake' feedback, the bot diagnoses errors (bad shots, turnovers, " +
                "dispossessions, missed tackles) into a contextual situation-action table and refines policy parameters.", color = Palette.Muted, fontSize = 11.sp)
            val worst = activeCtx?.worstEntries(4).orEmpty()
            if (worst.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text("Top avoided mistake patterns:", color = Palette.Amber, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                worst.forEach { (k, st) ->
                    Text("• $k: ${st.errors}/${st.attempts} errors (avg reward %.2f)".format(st.emaReward), color = Palette.Text, fontSize = 10.sp)
                }
            }
            val latest = learningEvents.firstOrNull()
            KV("Latest learning update", latest?.let { fmt.format(Date(it.ts)) } ?: "none yet")
            if (latest != null) Text(latest.message, color = Palette.Text, fontSize = 11.sp)
        }

        Card("3 · Neural-network training", Palette.Amber) {
            Text("No neural network is trained on-device. The optional offline Python pipeline (training/) can train " +
                "an imitation-learning / AWR model from exported data on a PC.", color = Palette.Text, fontSize = 12.sp)
        }

        Card("Performance trend (last sessions)") {
            val finished = sessions.filter { it.endedAt != null }.take(20).reversed()
            val metrics = finished.mapNotNull { s -> metricsOf(s)?.let { s to it } }
            if (metrics.isEmpty()) Text("No finished session with metrics yet.", color = Palette.Muted, fontSize = 12.sp)
            else {
                TrendLine("Mean reward per decision", metrics.map { it.second.meanReward }, Palette.Green)
                TrendLine("Possession retention", metrics.map { it.second.possessionRetention }, Palette.Cyan)
                TrendLine("Detection reliability", metrics.map { it.second.detectionReliability }, Palette.Amber)
                Text("Only values that were observable are plotted; gaps mean 'not observed'.", color = Palette.Muted, fontSize = 10.sp)
            }
            finished.reversed().take(6).forEach { s ->
                val m = metricsOf(s)
                Column(Modifier.padding(top = 6.dp)) {
                    Text("Session #${s.id} · ${fmt.format(Date(s.startedAt))} · ${s.decisions} decisions · ${s.endReason ?: ""}",
                        color = Palette.Text, fontSize = 11.sp)
                    if (m != null) Text(
                        "passes ${m.passesSuccessful}/${m.passesAttempted}, shots ${m.shots}, recoveries ${m.ballRecoveries}, " +
                            "goals ${m.goalsScored ?: "?"}-${m.goalsConceded ?: "?"}, ineffective ${m.repeatedIneffective}",
                        color = Palette.Muted, fontSize = 10.sp,
                    )
                }
            }
        }

        Card("Policy versions", Palette.Cyan) {
            policies.reversed().forEach { p ->
                Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Row {
                        Text("${p.version} · ${p.kind}${if (p.active) " · ACTIVE" else ""}",
                            color = if (p.active) Palette.Green else Palette.Text, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f))
                        Text(fmt.format(Date(p.createdAt)), color = Palette.Muted, fontSize = 10.sp)
                    }
                    Text(p.note, color = Palette.Muted, fontSize = 10.sp)
                    changesOf(p).forEach { c -> Text("• ${c.name}: ${c.from} → ${c.to}  (${c.evidence})", color = Palette.Text, fontSize = 10.sp) }
                    if (!p.active) SecondaryButton("Activate this version") {
                        scope.launch {
                            withContext(Dispatchers.IO) { app.policies.switchTo(p.id) }
                            app.engine.reloadPolicy(); msg = "Activated ${p.version}"
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton("Restore baseline", Modifier.weight(1f), enabled = active?.kind != "BASELINE") {
                    scope.launch {
                        val b = withContext(Dispatchers.IO) { app.policies.restoreBaseline() }
                        app.engine.reloadPolicy(); msg = "Baseline ${b.version} active"
                    }
                }
            }
            if (msg.isNotEmpty()) Text(msg, color = Palette.Muted, fontSize = 11.sp)
        }

        Card("Learning log") {
            if (learningEvents.isEmpty()) Text("No learning events yet.", color = Palette.Muted, fontSize = 12.sp)
            learningEvents.take(15).forEach { e ->
                Text("${fmt.format(Date(e.ts))} [${e.type}] ${e.message}", color = Palette.Text, fontSize = 10.sp)
            }
        }
    }
}

@Composable
private fun TrendLine(label: String, values: List<Float?>, color: Color) {
    Column(Modifier.padding(vertical = 4.dp)) {
        val last = values.lastOrNull { it != null }
        Row {
            Text(label, color = Palette.Text, fontSize = 11.sp, modifier = Modifier.weight(1f))
            Text(last?.let { "%.2f".format(it) } ?: "—", color = color, fontSize = 11.sp)
        }
        val present = values.filterNotNull()
        if (present.size >= 2) {
            val lo = present.min(); val hi = present.max(); val span = (hi - lo).takeIf { it > 1e-6f } ?: 1f
            Canvas(Modifier.fillMaxWidth().height(36.dp)) {
                val n = values.size
                var prev: Offset? = null
                values.forEachIndexed { i, v ->
                    if (v == null) { prev = null; return@forEachIndexed }
                    val p = Offset(size.width * i / (n - 1).coerceAtLeast(1), size.height * (1f - (v - lo) / span))
                    prev?.let { drawLine(color, it, p, strokeWidth = 3f) }
                    drawCircle(color, 4f, p)
                    prev = p
                }
            }
        }
    }
}
