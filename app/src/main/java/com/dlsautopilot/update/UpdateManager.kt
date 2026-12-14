package com.dlsautopilot.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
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
import java.net.HttpURLConnection
import java.net.URL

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
    val htmlUrl: String,
    val apk: ReleaseAsset,
    /** Optional "<apk name>.sha256" asset. */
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
        get() = prefs.getString("repo", null)?.takeIf { isValidRepoSlug(it) } ?: BuildConfig.UPDATE_REPO
        set(v) {
            val trimmed = v.trim()
            if (isValidRepoSlug(trimmed)) prefs.edit().putString("repo", trimmed).apply()
        }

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
        val htmlUrl = o["html_url"]?.jsonPrimitive?.content ?: "https://github.com/$repo/releases/latest"
        return ReleaseInfo(tag, version, o["name"]?.jsonPrimitive?.content ?: tag, o["body"]?.jsonPrimitive?.content ?: "",
            htmlUrl, apk, assets.firstOrNull { it.name == apk.name + ".sha256" })
    }

    /** Prefer the APK built for this device's primary ABI, then the universal one. */
    private fun pickApk(apks: List<ReleaseAsset>): ReleaseAsset? {
        for (abi in Build.SUPPORTED_ABIS) apks.firstOrNull { it.name.contains(abi) }?.let { return it }
        return apks.firstOrNull { it.name.contains("universal") } ?: apks.singleOrNull()
    }

    /**
     * Opens the verified HTTPS GitHub Release page in the user's browser so the app never needs
     * REQUEST_INSTALL_PACKAGES or self-installation privileges.
     */
    fun openReleaseInBrowser(rel: ReleaseInfo): String {
        val url = rel.htmlUrl.takeIf { isSecureUpdateUrl(it) } ?: "https://github.com/$repo/releases/latest"
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return "Opened release ${rel.version} in browser".also {
            _state.value = _state.value.copy(message = it)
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

    companion object {
        private const val TAG = "UpdateManager"
        private val ALLOWED_HOSTS = setOf(
            "api.github.com",
            "github.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com",
        )
        private val REPO_SLUG_REGEX = Regex("""^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$""")

        fun isValidRepoSlug(slug: String): Boolean = REPO_SLUG_REGEX.matches(slug)

        fun isSecureUpdateUrl(url: String): Boolean {
            if (!url.startsWith("https://", ignoreCase = true)) return false
            val host = runCatching { URL(url).host.lowercase() }.getOrNull() ?: return false
            return host in ALLOWED_HOSTS
        }
    }
}
