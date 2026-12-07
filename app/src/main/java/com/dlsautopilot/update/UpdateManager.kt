package com.dlsautopilot.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.dlsautopilot.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** A semantic version "major.minor.patch" parsed from a release tag such as "v0.2.1". */
data class AppVersion(val major: Int, val minor: Int, val patch: Int) : Comparable<AppVersion> {
    override fun compareTo(other: AppVersion) = compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch })
    override fun toString() = "$major.$minor.$patch"

    companion object {
        private val re = Regex("""(\d+)\.(\d+)(?:\.(\d+))?""")
        fun parse(s: String): AppVersion? = re.find(s)?.destructured?.let { (a, b, c) ->
            AppVersion(a.toInt(), b.toInt(), c.ifEmpty { "0" }.toInt())
        }
    }
}

data class ReleaseAsset(val name: String, val apiUrl: String, val size: Long)

data class ReleaseInfo(
    val tag: String,
    val version: AppVersion,
    val title: String,
    val notes: String,
    val apk: ReleaseAsset,
    /** Optional "<apk name>.sha256" asset; when present the download must match it. */
    val checksum: ReleaseAsset?,
)

data class UpdateState(
    val checking: Boolean = false,
    val lastCheckedAt: Long = 0,
    val available: ReleaseInfo? = null,
    val upToDate: Boolean = false,
    val downloadedBytes: Long = 0,
    val downloading: Boolean = false,
    val message: String = "",
)

/**
 * Checks the project's GitHub Releases for a newer APK, downloads the asset that matches this
 * device's ABI, verifies it and hands it to the system installer.
 *
 * Android never lets a normal app install silently on the first update: the user confirms the system
 * install dialog. Android only accepts the update when it is signed with the same key as the
 * installed app and has a higher versionCode.
 * Only GitHub is contacted (no gameplay or personal data is sent). A token is needed only for a private
 * repository; it is typed in by the user and kept in app-private storage, never in the APK or in
 * exported diagnostics.
 */
class UpdateManager(private val context: Context) {
    private val prefs = context.getSharedPreferences("update_auth", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(UpdateState(lastCheckedAt = prefs.getLong("last_check", 0)))
    val state: StateFlow<UpdateState> = _state
    private val json = Json { ignoreUnknownKeys = true }

    val currentVersion: AppVersion = AppVersion.parse(BuildConfig.VERSION_NAME) ?: AppVersion(0, 0, 0)

    var repo: String
        get() = prefs.getString("repo", null)?.takeIf { it.isNotBlank() } ?: BuildConfig.UPDATE_REPO
        set(v) = prefs.edit().putString("repo", v.trim()).apply()

    var token: String
        get() = prefs.getString("token", "") ?: ""
        set(v) = prefs.edit().putString("token", v.trim()).apply()

    /** Automatic check, at most every [minIntervalMs]. */
    suspend fun checkIfDue(minIntervalMs: Long = 6 * 3600_000L) {
        if (System.currentTimeMillis() - _state.value.lastCheckedAt < minIntervalMs) return
        check()
    }

    suspend fun check(): ReleaseInfo? = withContext(Dispatchers.IO) {
        if (_state.value.checking || _state.value.downloading) return@withContext _state.value.available
        _state.value = _state.value.copy(checking = true, message = "Checking for updates…")
        val now = System.currentTimeMillis()
        try {
            val body = get("https://api.github.com/repos/$repo/releases/latest", "application/vnd.github+json")
            val rel = parseRelease(json.parseToJsonElement(body).jsonObject)
            prefs.edit().putLong("last_check", now).apply()
            val newer = rel != null && rel.version > currentVersion
            _state.value = _state.value.copy(checking = false, lastCheckedAt = now, available = rel.takeIf { newer }, upToDate = !newer,
                message = when {
                    rel == null -> "Latest release has no APK for this device"
                    newer -> "Version ${rel.version} is available"
                    else -> "Up to date ($currentVersion)"
                })
            rel.takeIf { newer }
        } catch (e: HttpError) {
            val hint = when (e.code) {
                404 -> if (token.isBlank()) "No release found. If the repository is private, add a read-only token." else "No release found for $repo."
                401, 403 -> "GitHub refused the request (${e.code}). Check the token."
                else -> "GitHub error ${e.code}"
            }
            _state.value = _state.value.copy(checking = false, lastCheckedAt = now, message = hint); null
        } catch (t: Throwable) {
            Log.w(TAG, "update check failed", t)
            _state.value = _state.value.copy(checking = false, lastCheckedAt = now, message = "Update check failed: ${t.message}"); null
        }
    }

    private fun parseRelease(o: JsonObject): ReleaseInfo? {
        val tag = o["tag_name"]?.jsonPrimitive?.content ?: return null
        val version = AppVersion.parse(tag) ?: return null
        val assets = o["assets"]?.jsonArray?.map { it.jsonObject }?.map {
            ReleaseAsset(it["name"]!!.jsonPrimitive.content, it["url"]!!.jsonPrimitive.content, it["size"]?.jsonPrimitive?.longOrNull ?: 0)
        } ?: emptyList()
        val apk = pickApk(assets.filter { it.name.endsWith(".apk") }) ?: return null
        return ReleaseInfo(tag, version, o["name"]?.jsonPrimitive?.content ?: tag, o["body"]?.jsonPrimitive?.content ?: "",
            apk, assets.firstOrNull { it.name == apk.name + ".sha256" })
    }

    /** Prefer the APK built for this device's primary ABI, then the universal one. */
    private fun pickApk(apks: List<ReleaseAsset>): ReleaseAsset? {
        for (abi in Build.SUPPORTED_ABIS) apks.firstOrNull { it.name.contains(abi) }?.let { return it }
        return apks.firstOrNull { it.name.contains("universal") } ?: apks.singleOrNull()
    }

    /** Downloads, verifies and starts installing [rel]. Returns a user-facing message. */
    suspend fun downloadAndInstall(rel: ReleaseInfo): String = withContext(Dispatchers.IO) {
        if (!context.packageManager.canRequestPackageInstalls()) {
            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return@withContext "Allow \"Install unknown apps\" for DLS Autopilot, then press Install again"
                .also { _state.value = _state.value.copy(message = it) }
        }
        _state.value = _state.value.copy(downloading = true, downloadedBytes = 0, message = "Downloading ${rel.apk.name}…")
        try {
            val dir = File(context.cacheDir, "updates").apply { deleteRecursively(); mkdirs() }
            val file = File(dir, "update.apk")
            val sha = download(rel.apk.apiUrl, file)
            rel.checksum?.let { c ->
                val expected = get(c.apiUrl, "application/octet-stream").trim().split(Regex("\\s+")).first().lowercase()
                if (expected != sha) throw IllegalStateException("checksum mismatch, download discarded")
            }
            verifyArchive(file)
            install(file)
            "Confirm the installation in the system dialog".also {
                _state.value = _state.value.copy(downloading = false, message = it)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "update failed", t)
            "Update failed: ${t.message}".also { _state.value = _state.value.copy(downloading = false, message = it) }
        }
    }

    /** The APK must be this app, newer than the installed build. (Android itself checks the signature.) */
    private fun verifyArchive(file: File) {
        val pm = context.packageManager
        val info = pm.getPackageArchiveInfo(file.path, 0) ?: throw IllegalStateException("downloaded file is not a valid APK")
        if (info.packageName != context.packageName) throw IllegalStateException("APK is for ${info.packageName}")
        val installed = pm.getPackageInfo(context.packageName, 0)
        val newCode = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
        val oldCode = if (Build.VERSION.SDK_INT >= 28) installed.longVersionCode else @Suppress("DEPRECATION") installed.versionCode.toLong()
        if (newCode <= oldCode) throw IllegalStateException("APK versionCode $newCode is not newer than installed $oldCode")
    }

    private fun install(file: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            // Lets later self-updates skip the dialog once this app is the installer of record (Android 12+).
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            s.openWrite("base.apk", 0, file.length()).use { out -> file.inputStream().use { it.copyTo(out) }; s.fsync(out) }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pi = PendingIntent.getBroadcast(context, id, Intent(context, UpdateInstallReceiver::class.java), flags)
            s.commit(pi.intentSender)
        }
    }

    private class HttpError(val code: Int) : Exception("HTTP $code")

    private fun open(url: String, accept: String, auth: Boolean): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 30_000
            instanceFollowRedirects = false
            setRequestProperty("Accept", accept)
            setRequestProperty("User-Agent", "DLSAutopilot-Updater")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            if (auth && token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
        }

    /**
     * Follows redirects by hand: the token is only sent to api.github.com, never to the storage host
     * the asset download redirects to.
     */
    private fun connect(url: String, accept: String): HttpURLConnection {
        var u = url
        repeat(5) {
            require(isSecureUpdateUrl(u)) { "only HTTPS update URLs are allowed" }
            val c = open(u, accept, auth = URL(u).host == "api.github.com")
            val code = c.responseCode
            if (code in 300..399) {
                u = c.getHeaderField("Location") ?: throw HttpError(code); c.disconnect(); return@repeat
            }
            if (code !in 200..299) { c.disconnect(); throw HttpError(code) }
            return c
        }
        throw IllegalStateException("too many redirects")
    }

    private fun get(url: String, accept: String): String = connect(url, accept).let { c ->
        try { c.inputStream.bufferedReader().readText() } finally { c.disconnect() }
    }

    /** Streams [url] into [dest]; returns the lowercase hex SHA-256. */
    private fun download(url: String, dest: File): String {
        val c = connect(url, "application/octet-stream")
        val md = MessageDigest.getInstance("SHA-256")
        try {
            c.inputStream.use { input ->
                dest.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024); var total = 0L; var lastReport = 0L
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        out.write(buf, 0, n); md.update(buf, 0, n); total += n
                        if (total - lastReport > 512 * 1024) { lastReport = total; _state.value = _state.value.copy(downloadedBytes = total) }
                    }
                    _state.value = _state.value.copy(downloadedBytes = total)
                }
            }
        } finally { c.disconnect() }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val TAG = "UpdateManager"
        fun isSecureUpdateUrl(url: String): Boolean = url.startsWith("https://", ignoreCase = true)
    }
}

/** Receives the PackageInstaller result and shows the system confirmation when Android asks for it. */
class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm: Intent? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
                confirm?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            PackageInstaller.STATUS_SUCCESS -> Log.i("UpdateManager", "update installed")
            else -> Log.w("UpdateManager", "install status $status: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
        }
    }
}
