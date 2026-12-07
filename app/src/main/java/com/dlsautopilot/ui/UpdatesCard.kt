package com.dlsautopilot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dlsautopilot.DlsAutopilotApp
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** Home-screen update card: shows available update banner or a compact "Check for updates" control. */
@Composable
fun UpdateBanner() {
    val updates = DlsAutopilotApp.instance.updates
    val st by updates.state.collectAsState()
    val scope = rememberCoroutineScope()
    val rel = st.available
    if (rel != null) {
        Card("Update available", Palette.Cyan) {
            Text("Version ${rel.version} (installed ${updates.currentVersion})", color = Palette.Text, fontSize = 13.sp)
            UpdateProgress(st.downloading, st.downloadedBytes, rel.apk.size, st.message)
            PrimaryButton(if (st.downloading) "Downloading…" else "Download and install", Modifier.fillMaxWidth(), enabled = !st.downloading) {
                scope.launch { updates.downloadAndInstall(rel) }
            }
        }
    } else {
        Card("Updates", Palette.Cyan) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Text(
                    st.message.ifEmpty { "Installed: v${updates.currentVersion}" },
                    color = if (st.upToDate) Palette.Green else Palette.Muted,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f),
                )
                SecondaryButton(if (st.checking) "Checking…" else "Check for updates", enabled = !st.checking && !st.downloading) {
                    scope.launch { updates.check() }
                }
            }
        }
    }
}

/** Security & privacy summary card in Settings. */
@Composable
fun SecurityInfoCard() {
    Card("Security & privacy", Palette.Green) {
        Text(
            "• Offline-only gameplay: no telemetry, no analytics, no gameplay network calls.\n" +
                "• Accessibility safety: canRetrieveWindowContent = false (never reads screen text/passwords).\n" +
                "• Backup protection: allowBackup = false and data extraction rules exclude local DB & tokens.\n" +
                "• Verified updates: HTTPS-only GitHub Releases with SHA-256 checksum & signing-key checks.",
            color = Palette.Text,
            fontSize = 11.sp,
        )
    }
}

@Composable
private fun UpdateProgress(downloading: Boolean, done: Long, total: Long, message: String) {
    if (downloading && total > 0) Text("${done / 1_048_576} / ${total / 1_048_576} MB", color = Palette.Cyan, fontSize = 12.sp)
    if (message.isNotEmpty()) Text(message, color = Palette.Muted, fontSize = 11.sp)
}

/** Settings card: automatic check toggle, manual check, release notes and repository access. */
@Composable
fun UpdatesSettingsCard() {
    val app = DlsAutopilotApp.instance
    val updates = app.updates
    val s by app.settings.settings.collectAsState()
    val st by updates.state.collectAsState()
    val scope = rememberCoroutineScope()
    Card("App updates") {
        KV("Installed version", updates.currentVersion.toString())
        KV("Last check", if (st.lastCheckedAt == 0L) "never" else DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(st.lastCheckedAt)))
        Toggle("Check for updates automatically", s.autoCheckUpdates) { v -> app.settings.update { it.copy(autoCheckUpdates = v) } }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton(if (st.checking) "Checking…" else "Check now", Modifier.weight(1f), enabled = !st.checking && !st.downloading) {
                scope.launch { updates.check() }
            }
            st.available?.let { rel ->
                PrimaryButton("Install ${rel.version}", Modifier.weight(1f), enabled = !st.downloading) { scope.launch { updates.downloadAndInstall(rel) } }
            }
        }
        UpdateProgress(st.downloading, st.downloadedBytes, st.available?.apk?.size ?: 0, st.message)
        st.available?.takeIf { it.notes.isNotBlank() }?.let { Text(it.notes.take(600), color = Palette.Text, fontSize = 11.sp) }

        var repo by remember { mutableStateOf(updates.repo) }
        var token by remember { mutableStateOf(updates.token) }
        Text("Repository (owner/name)", color = Palette.Muted, fontSize = 11.sp)
        TextField(repo, { repo = it }, Modifier.fillMaxWidth(), singleLine = true, textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.sp))
        Text("Access token (only for a private repository; read-only \"Contents\" permission is enough)", color = Palette.Muted, fontSize = 11.sp)
        TextField(token, { token = it }, Modifier.fillMaxWidth(), singleLine = true, visualTransformation = PasswordVisualTransformation(),
            textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.sp))
        SecondaryButton("Save", Modifier.fillMaxWidth()) { updates.repo = repo; updates.token = token }
        Text("Only GitHub is contacted, to read the latest release and download its APK. The token stays in app-private " +
            "storage and is never exported. Android shows its own confirmation before installing.", color = Palette.Muted, fontSize = 11.sp)
    }
}
