package com.dlsautopilot.ui

import android.content.Context
import android.net.Uri
import android.os.Build
import com.dlsautopilot.DlsAutopilotApp
import com.dlsautopilot.core.policy.ButtonMapping
import com.dlsautopilot.core.policy.PhysicalButton
import com.dlsautopilot.core.policy.SemanticButton
import com.dlsautopilot.data.AppJson
import com.dlsautopilot.overlay.InputTestResults
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Builds a diagnostics zip (all local data, nothing is uploaded anywhere):
 *  decisions.jsonl  experience in the format read by training/dls_train/app_export.py
 *  decisions_full.jsonl  every stored column
 *  sessions.json, policies.json, events.json, settings.json, calibrations.json, input_test.json, device.txt
 * Must be called off the main thread.
 */
object Diagnostics {
    fun export(context: Context, uri: Uri): String {
        val app = DlsAutopilotApp.instance
        val db = app.db
        val mapping = ButtonMapping()
        var decisions = 0
        context.contentResolver.openOutputStream(uri)?.use { raw ->
            ZipOutputStream(raw.buffered()).use { zip ->
                fun entry(name: String, text: String) {
                    zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry()
                }
                // Experience, paged so memory stays bounded.
                zip.putNextEntry(ZipEntry("decisions.jsonl"))
                var offset = 0
                while (true) {
                    val page = db.decisions().page(2000, offset)
                    if (page.isEmpty()) break
                    for (d in page) {
                        val btn = when (mapping.map(SemanticButton.valueOf(d.button))) {
                            PhysicalButton.A -> "a"; PhysicalButton.B -> "b"; PhysicalButton.C -> "c"; PhysicalButton.NONE -> "none"
                        }
                        val poss = when (d.possessionBefore) { "OURS" -> 1; "THEIRS" -> -1; else -> 0 }
                        val o = buildJsonObject {
                            put("ts", d.ts); put("matchId", d.sessionId); put("tacticalMode", d.mode)
                            put("ballX", d.ballX); put("ballY", d.ballY); put("ballConf", d.ballConf)
                            put("possession", poss); put("moveX", d.moveX); put("moveY", d.moveY)
                            put("button", btn); put("durationMs", d.durationMs); put("reward", d.reward)
                            put("outcome", d.outcome)
                        }
                        zip.write((o.toString() + "\n").toByteArray())
                    }
                    decisions += page.size
                    offset += page.size
                }
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("decisions_full.jsonl"))
                offset = 0
                while (true) {
                    val page = db.decisions().page(2000, offset)
                    if (page.isEmpty()) break
                    page.forEach { zip.write((AppJson.encodeToString(it) + "\n").toByteArray()) }
                    offset += page.size
                }
                zip.closeEntry()

                entry("sessions.json", AppJson.encodeToString(db.sessions().recent(10_000)))
                entry("policies.json", AppJson.encodeToString(db.policies().all()))
                entry("events.json", AppJson.encodeToString(db.events().latest(5000)))
                entry("settings.json", AppJson.encodeToString(app.settings.settings.value))
                entry("calibrations.json", AppJson.encodeToString(db.calibrations().all()))
                entry("input_test.json", InputTestResults.results.value.joinToString(",\n", "[", "]") {
                    buildJsonObject { put("name", it.name); put("passed", it.passed); put("detail", it.detail) }.toString()
                })
                val pkgInfo = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
                entry("device.txt", buildString {
                    appendLine("app=${context.packageName} ${pkgInfo?.versionName}")
                    appendLine("device=${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
                    appendLine("android=${Build.VERSION.RELEASE} sdk=${Build.VERSION.SDK_INT}")
                    val dm = context.resources.displayMetrics
                    appendLine("display=${dm.widthPixels}x${dm.heightPixels} dpi=${dm.densityDpi}")
                    appendLine("engine=${app.engine.status.value}")
                })
                File(context.filesDir, "debug_frames").listFiles()?.sortedBy { it.name }?.takeLast(30)?.forEach { f ->
                    zip.putNextEntry(ZipEntry("debug_frames/${f.name}")); f.inputStream().use { it.copyTo(zip) }; zip.closeEntry()
                }
            }
        } ?: return "Could not open the destination file"
        return "Exported $decisions decisions and logs"
    }
}
