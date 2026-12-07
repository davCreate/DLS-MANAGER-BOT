package com.dlsautopilot.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.dlsautopilot.DlsAutopilotApp
import com.dlsautopilot.input.AutopilotAccessibilityService
import com.dlsautopilot.overlay.AutopilotService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { DlsTheme { AppRoot() } }
    }
}

private enum class Tab(val label: String) { HOME("Home"), SETUP("Setup"), LEARNING("Learning"), DEBUG("Debug"), SETTINGS("Settings") }

@Composable
private fun AppRoot() {
    val wizardDone = DlsAutopilotApp.instance.settings.settings.collectAsState().value.wizardCompleted
    var tab by remember { mutableStateOf(if (wizardDone) Tab.HOME else Tab.SETUP) }
    Scaffold(
        containerColor = Palette.Bg,
        bottomBar = {
            NavigationBar(containerColor = Palette.Surface) {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t, onClick = { tab = t },
                        icon = {
                            Icon(when (t) {
                                Tab.HOME -> Icons.Filled.Home; Tab.SETUP -> Icons.Filled.Checklist; Tab.LEARNING -> Icons.Filled.Insights
                                Tab.DEBUG -> Icons.Filled.BugReport; Tab.SETTINGS -> Icons.Filled.Settings
                            }, t.label)
                        },
                        label = { Text(t.label, fontSize = 11.sp) },
                    )
                }
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (tab) {
                Tab.HOME -> HomeScreen(onSetup = { tab = Tab.SETUP })
                Tab.SETUP -> WizardScreen(onDone = { tab = Tab.HOME })
                Tab.LEARNING -> LearningScreen()
                Tab.DEBUG -> DebugScreen()
                Tab.SETTINGS -> SettingsScreen()
            }
        }
    }
}

// ====================================================================== shared building blocks

/** Live permission/service checks, re-evaluated every 700 ms while the screen is visible. */
data class Readiness(val overlay: Boolean, val accessibility: Boolean, val capture: Boolean, val calibration: Boolean, val notifications: Boolean) {
    val allForStart get() = overlay && accessibility && calibration
}

@Composable
fun rememberReadiness(): Readiness {
    val ctx = LocalContext.current
    val app = DlsAutopilotApp.instance
    val acc by AutopilotAccessibilityService.instance.collectAsState()
    val capture by AutopilotService.captureActive.collectAsState()
    val settings by app.settings.settings.collectAsState()
    var overlay by remember { mutableStateOf(Settings.canDrawOverlays(ctx)) }
    var calOk by remember { mutableStateOf(false) }
    var notif by remember { mutableStateOf(true) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(settings.activeCalibration) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                overlay = Settings.canDrawOverlays(ctx)
                notif = Build.VERSION.SDK_INT < 33 ||
                    ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED
                calOk = withContext(Dispatchers.IO) {
                    settings.activeCalibration.isNotEmpty() &&
                        app.calibrations.load(settings.activeCalibration)?.let { it.userConfirmed && it.validate().isEmpty() } == true
                }
                delay(700)
            }
        }
    }
    return Readiness(overlay, acc != null, capture, calOk, notif)
}

@Composable
fun Card(title: String? = null, accent: Color = Palette.Green, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 6.dp).clip(RoundedCornerShape(14.dp))
            .background(Palette.Surface).padding(14.dp)
    ) {
        if (title != null) {
            Text(title, color = accent, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Spacer(Modifier.height(6.dp))
        }
        content()
    }
}

@Composable
fun CheckRow(label: String, ok: Boolean, detail: String = "") {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(if (ok) Palette.Green else Palette.Red))
        Spacer(Modifier.size(8.dp))
        Text(label, color = Palette.Text, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text(if (ok) "OK" else detail.ifEmpty { "missing" }, color = if (ok) Palette.Green else Palette.Muted, fontSize = 12.sp)
    }
}

@Composable
fun KV(k: String, v: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
        Text(k, color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Text(v, color = Palette.Text, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
    }
}

@Composable
fun PrimaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) =
    Button(onClick = onClick, enabled = enabled, modifier = modifier, shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Palette.Green, contentColor = Color(0xFF00281D))) { Text(text, fontWeight = FontWeight.Bold) }

@Composable
fun SecondaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) =
    OutlinedButton(onClick = onClick, enabled = enabled, modifier = modifier, shape = RoundedCornerShape(12.dp)) { Text(text, color = Palette.Cyan) }

@Composable
fun ScreenColumn(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) { content() }
}

fun openOverlay(ctx: Context) = AutopilotService.send(ctx, AutopilotService.ACTION_SHOW_OVERLAY)

fun openOverlaySettings(ctx: Context) =
    ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")))

fun openAccessibilitySettings(ctx: Context) =
    ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

/** Launches the first installed DLS package from the settings list, if any. */
fun launchGame(ctx: Context): Boolean {
    for (p in DlsAutopilotApp.instance.settings.settings.value.packages()) {
        val i = ctx.packageManager.getLaunchIntentForPackage(p) ?: continue
        ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return true
    }
    return false
}

// ====================================================================== home

@Composable
private fun HomeScreen(onSetup: () -> Unit) {
    val ctx = LocalContext.current
    val app = DlsAutopilotApp.instance
    val r = rememberReadiness()
    val st by app.engine.status.collectAsState()
    val running by AutopilotService.running.collectAsState()
    val msg by AutopilotService.message.collectAsState()
    var exportMsg by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) scope.launch {
            exportMsg = "Exporting…"
            exportMsg = withContext(Dispatchers.IO) { runCatching { Diagnostics.export(ctx, uri) }.getOrElse { "Export failed: ${it.message}" } }
        }
    }

    ScreenColumn {
        Text("DLS Autopilot", color = Palette.Green, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Text("v${com.dlsautopilot.BuildConfig.VERSION_NAME} · offline matches only · all processing on this device", color = Palette.Muted, fontSize = 12.sp)
        UpdateBanner()
        Card("Readiness") {
            CheckRow("Overlay permission", r.overlay)
            CheckRow("Accessibility service", r.accessibility, "not enabled")
            CheckRow("Calibration (confirmed)", r.calibration, "not calibrated")
            CheckRow("Screen capture", r.capture, "granted when you press START")
            if (!r.allForStart) {
                Spacer(Modifier.height(6.dp))
                PrimaryButton("Open setup wizard", Modifier.fillMaxWidth(), onClick = onSetup)
            }
        }
        Card("Agent", Palette.Cyan) {
            KV("AI state", st.agent.name)
            KV("Game state", st.game?.let { "${it.state} (${(it.confidence * 100).toInt()}%)" } ?: "—")
            KV("Capture / processing", if (st.captureActive) "%.1f / %.1f fps".format(st.captureFps, st.processingFps) else "off")
            KV("Session decisions", st.sessionDecisions.toString())
            if (st.note.isNotEmpty()) Text(st.note, color = Palette.Muted, fontSize = 11.sp)
            if (msg.isNotEmpty()) Text(msg, color = Palette.Muted, fontSize = 11.sp)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton(if (running) "Show overlay" else "Open overlay", Modifier.weight(1f), enabled = r.overlay) { openOverlay(ctx) }
                SecondaryButton("Open DLS", Modifier.weight(1f)) {
                    if (!launchGame(ctx)) exportMsg = "No configured DLS package is installed"
                }
            }
            Text("Start an OFFLINE match in DLS, then press START AI on the overlay. The agent never starts by itself.",
                color = Palette.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
        }
        Card("Tools", Palette.Cyan) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton("Calibrate", Modifier.weight(1f), enabled = r.overlay) { AutopilotService.send(ctx, AutopilotService.ACTION_CALIBRATE) }
                SecondaryButton("Input test", Modifier.weight(1f), enabled = r.overlay) { AutopilotService.send(ctx, AutopilotService.ACTION_INPUT_TEST) }
            }
            SecondaryButton("Export diagnostics (.zip)", Modifier.fillMaxWidth()) { exporter.launch("dls-autopilot-diagnostics-${System.currentTimeMillis()}.zip") }
            if (exportMsg.isNotEmpty()) Text(exportMsg, color = Palette.Muted, fontSize = 11.sp)
        }
        Card("Safety", Palette.Amber) {
            Text("• Inputs are only sent while the game is confidently detected as PLAYING.\n" +
                "• PAUSE and EMERGENCY STOP release the joystick and buttons immediately.\n" +
                "• Online modes are detected and blocked; no menus are automated.\n" +
                "• No root, no game memory access, no game file changes.", color = Palette.Text, fontSize = 12.sp)
        }
    }
}

// ====================================================================== settings

@Composable
private fun SettingsScreen() {
    val repo = DlsAutopilotApp.instance.settings
    val s by repo.settings.collectAsState()
    ScreenColumn {
        Card("Agent") {
            LabeledSlider("Aggressiveness", s.aggressiveness, 0f..1f, "${(s.aggressiveness * 100).toInt()}%") { v -> repo.update { it.copy(aggressiveness = v) } }
            LabeledSlider("Decision frequency", s.decisionHz, 2f..12f, "%.0f Hz".format(s.decisionHz)) { v -> repo.update { it.copy(decisionHz = v) } }
            LabeledSlider("Movement sensitivity", s.movementSensitivity, 0.3f..1.5f, "%.2f".format(s.movementSensitivity)) { v -> repo.update { it.copy(movementSensitivity = v) } }
            LabeledSlider("Action duration", s.actionDurationMs.toFloat(), 100f..800f, "${s.actionDurationMs} ms") { v -> repo.update { it.copy(actionDurationMs = v.toInt()) } }
            LabeledSlider("Detection confidence threshold", s.confidenceThreshold, 0.3f..0.9f, "${(s.confidenceThreshold * 100).toInt()}%") { v -> repo.update { it.copy(confidenceThreshold = v) } }
        }
        Card("Capture") {
            LabeledSlider("Capture FPS", s.captureFps.toFloat(), 4f..15f, "${s.captureFps}") { v -> repo.update { it.copy(captureFps = v.toInt()) } }
            LabeledSlider("Processing height", s.processingHeight.toFloat(), 360f..1080f, "${s.processingHeight} px (applies on next capture)") { v ->
                repo.update { it.copy(processingHeight = (v / 60).toInt() * 60) }
            }
        }
        Card("Learning & debug") {
            Toggle("Debug mode", s.debugMode) { v -> repo.update { it.copy(debugMode = v) } }
            Toggle("Record low-res debug screenshots (max 300)", s.recordDebugScreenshots) { v -> repo.update { it.copy(recordDebugScreenshots = v) } }
            Toggle("Auto-activate adaptive parameter updates", s.autoApplyAdaptiveUpdates) { v -> repo.update { it.copy(autoApplyAdaptiveUpdates = v) } }
            Toggle("Our score is the RIGHT number on the scoreboard", s.ourScoreOnRight) { v -> repo.update { it.copy(ourScoreOnRight = v) } }
        }
        UpdatesSettingsCard()
        SecurityInfoCard()
        Card("Game packages") {
            var text by remember { mutableStateOf(s.gamePackages) }
            TextField(value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth(), textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.sp))
            SecondaryButton("Save packages") { repo.update { it.copy(gamePackages = text) } }
            Text("Used to know whether DLS is in the foreground. Comma separated.", color = Palette.Muted, fontSize = 11.sp)
        }
    }
}

@Composable
fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, text: String, onChange: (Float) -> Unit) {
    Column(Modifier.padding(vertical = 2.dp)) {
        Row {
            Text(label, color = Palette.Text, fontSize = 13.sp, modifier = Modifier.weight(1f))
            Text(text, color = Palette.Cyan, fontSize = 12.sp)
        }
        Slider(value = value.coerceIn(range), onValueChange = onChange, valueRange = range)
    }
}

@Composable
fun Toggle(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, color = Palette.Text, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Switch(checked = value, onCheckedChange = onChange)
    }
}

// ====================================================================== wizard

@Composable
private fun WizardScreen(onDone: () -> Unit) {
    val ctx = LocalContext.current
    val app = DlsAutopilotApp.instance
    val r = rememberReadiness()
    var step by remember { mutableIntStateOf(0) }
    val tests by com.dlsautopilot.overlay.InputTestResults.results.collectAsState()
    val debug by app.engine.debug.collectAsState()
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    // Steps 8-9 need debug snapshots even when debug mode is off.
    androidx.compose.runtime.DisposableEffect(Unit) {
        app.engine.debugViewers++
        onDispose { app.engine.debugViewers-- }
    }

    val titles = listOf(
        "Welcome", "Overlay permission", "Accessibility service", "Screen capture", "Calibrate joystick",
        "Calibrate A and B", "Safe input test", "Capture a test frame", "Vision detections", "Ready",
    )
    ScreenColumn {
        Text("Setup · step ${step + 1} of 10", color = Palette.Muted, fontSize = 12.sp)
        Text(titles[step], color = Palette.Green, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            repeat(10) { i -> Box(Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(2.dp)).background(if (i <= step) Palette.Green else Palette.SurfaceHi)) }
        }
        Card {
            when (step) {
                0 -> Text(
                    "DLS Autopilot watches the screen with Android screen capture, recognises the minimap, ball, possession and match state on this device, " +
                        "and plays by injecting joystick and button gestures through an accessibility service you enable.\n\n" +
                        "It is for OFFLINE matches only. It does not read game memory, modify files, use root, or automate menus, " +
                        "and it only acts while a match is confidently detected as being played.\n\n" +
                        "Learning in v0.1 means: experience is stored locally and a few interpretable policy parameters are adjusted " +
                        "from observed outcomes. No neural network is trained on the phone.",
                    color = Palette.Text, fontSize = 13.sp,
                )
                1 -> {
                    Text("The floating control panel needs 'Display over other apps'. Notifications are needed to show the foreground-service notification.", color = Palette.Text, fontSize = 13.sp)
                    CheckRow("Display over other apps", r.overlay)
                    CheckRow("Notifications", r.notifications)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PrimaryButton("Grant overlay", Modifier.weight(1f), enabled = !r.overlay) { openOverlaySettings(ctx) }
                        if (Build.VERSION.SDK_INT >= 33) SecondaryButton("Notifications", Modifier.weight(1f), enabled = !r.notifications) {
                            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                }
                2 -> {
                    Text("Open Accessibility settings, find 'DLS Autopilot' (on Samsung: Installed apps), and turn it on. " +
                        "It is only used to perform gestures; it does not read window content.", color = Palette.Text, fontSize = 13.sp)
                    CheckRow("Accessibility service connected", r.accessibility)
                    PrimaryButton("Open accessibility settings", Modifier.fillMaxWidth(), enabled = !r.accessibility) { openAccessibilitySettings(ctx) }
                    Text("If it shows as enabled but not connected, turn it off and on again (Samsung battery optimisation can stop it).", color = Palette.Muted, fontSize = 11.sp)
                }
                3 -> {
                    Text("Screen capture uses Android's official consent dialog. Choose 'Entire screen' (Android 14+ also offers single-app sharing; choose the DLS app or entire screen). " +
                        "Consent is asked again every time capture restarts.", color = Palette.Text, fontSize = 13.sp)
                    CheckRow("Screen capture running", r.capture)
                    PrimaryButton("Start screen capture", Modifier.fillMaxWidth(), enabled = r.overlay && !r.capture) {
                        openOverlay(ctx)
                        com.dlsautopilot.capture.ProjectionRequestActivity.launch(ctx, startAgentAfter = false)
                    }
                }
                4, 5 -> {
                    Text(if (step == 4) "Open DLS and start a training or offline match so the controls are visible. Then open the calibration editor and drag the green JOY marker onto the joystick centre and JOY R onto its edge."
                    else "In the same editor drag A onto the pass button and B onto the shoot button (B R on its edge), and the two white markers onto the minimap corners. Press SAVE.",
                        color = Palette.Text, fontSize = 13.sp)
                    CheckRow("Confirmed calibration saved", r.calibration)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SecondaryButton("Open DLS", Modifier.weight(1f)) { launchGame(ctx) }
                        PrimaryButton("Calibration editor", Modifier.weight(1f), enabled = r.overlay) { AutopilotService.send(ctx, AutopilotService.ACTION_CALIBRATE) }
                    }
                }
                6 -> {
                    Text("The input test covers the screen with a touch pad, so injected gestures land on the pad and never reach the game. " +
                        "It taps A and B, swipes the joystick, then holds stick + A together and checks that EMERGENCY release lifts every pointer.",
                        color = Palette.Text, fontSize = 13.sp)
                    if (tests.isEmpty()) Text("Not run yet.", color = Palette.Muted, fontSize = 12.sp)
                    tests.forEach { CheckRow(it.name, it.passed, "FAILED") ; Text(it.detail, color = Palette.Muted, fontSize = 10.sp) }
                    PrimaryButton("Run input test", Modifier.fillMaxWidth(), enabled = r.overlay && r.accessibility) { AutopilotService.send(ctx, AutopilotService.ACTION_INPUT_TEST) }
                }
                7 -> {
                    Text("With capture running and DLS open, the latest processed frame appears below (it refreshes about three times per second).", color = Palette.Text, fontSize = 13.sp)
                    val d = debug
                    if (!r.capture) Text("Capture is not running: go back to step 4.", color = Palette.Red, fontSize = 12.sp)
                    else if (d == null) Text("Waiting for a processed frame…", color = Palette.Muted, fontSize = 12.sp)
                    else {
                        FramePreview(d)
                        KV("Frame", "${d.frameW}x${d.frameH} @ ${java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(d.ts)}")
                    }
                }
                8 -> {
                    val d = debug
                    if (d == null) Text("No processed frame yet.", color = Palette.Muted, fontSize = 12.sp)
                    else DetectionSummary(d)
                }
                9 -> {
                    CheckRow("Overlay permission", r.overlay)
                    CheckRow("Accessibility service", r.accessibility)
                    CheckRow("Confirmed calibration", r.calibration)
                    CheckRow("Input test passed", tests.isNotEmpty() && tests.all { it.passed }, if (tests.isEmpty()) "not run" else "FAILED")
                    CheckRow("Screen capture", r.capture, "asked again on START")
                    Text("Setup never starts the agent. To play: open an OFFLINE match in DLS, then press START AI on the overlay.", color = Palette.Text, fontSize = 13.sp,
                        modifier = Modifier.padding(top = 6.dp))
                    PrimaryButton("Finish and open overlay", Modifier.fillMaxWidth(), enabled = r.allForStart) {
                        app.settings.update { it.copy(wizardCompleted = true) }
                        openOverlay(ctx)
                        onDone()
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton("Back", Modifier.weight(1f), enabled = step > 0) { step-- }
            PrimaryButton("Next", Modifier.weight(1f), enabled = step < 9) { step++ }
        }
    }
}

@Suppress("unused")
private val NoPadding = PaddingValues(0.dp)
