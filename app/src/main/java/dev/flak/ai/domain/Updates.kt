package dev.flak.ai.domain

import dev.flak.ai.BuildConfig
import dev.flak.ai.data.Preferences
import dev.flak.ai.network.awaitResponse
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/** "0.9.0-dev.8" → comparable parts; dev < beta < rc < stable of the same x.y.z. */
data class VersionName(val major: Int, val minor: Int, val patch: Int, val stage: Int, val number: Int) : Comparable<VersionName> {
    override fun compareTo(other: VersionName) = compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch }, { it.stage }, { it.number })

    companion object {
        private val pattern = Regex("^v?(\\d+)(?:\\.(\\d+))?(?:\\.(\\d+))?(?:[-.]?(dev|alpha|beta|rc)[.-]?(\\d+)?)?$", RegexOption.IGNORE_CASE)
        private val stages = mapOf("dev" to 0, "alpha" to 0, "beta" to 1, "rc" to 2)

        fun parse(text: String): VersionName? {
            val m = pattern.find(text.trim()) ?: return null
            val (a, b, c, stage, n) = m.destructured
            return VersionName(a.toInt(), b.toIntOrNull() ?: 0, c.toIntOrNull() ?: 0, stages[stage.lowercase()] ?: 3, n.toIntOrNull() ?: 0)
        }
    }
}

/** A version offered by the update source. */
data class UpdateRelease(val versionName: String, val versionCode: Int?, val downloadUrl: String, val pageUrl: String, val notes: String, val published: String) {
    fun toJson(): JSONObject =
        JSONObject().put("versionName", versionName).put("versionCode", versionCode ?: JSONObject.NULL).put("downloadUrl", downloadUrl).put("pageUrl", pageUrl).put("notes", notes).put("published", published)

    companion object {
        fun from(o: JSONObject?): UpdateRelease? =
            o?.optString("versionName")?.takeIf { it.isNotBlank() }?.let {
                UpdateRelease(it, if (o.isNull("versionCode")) null else o.optInt("versionCode"), o.optString("downloadUrl"), o.optString("pageUrl"), o.optString("notes"), o.optString("published"))
            }
    }
}

data class UpdateState(
    val current: String,
    val currentCode: Int,
    val source: String,
    val latest: UpdateRelease?,
    val checkedAt: Long,
    val error: String,
) {
    val configured get() = source.isNotBlank()

    /** Newer than what is installed (versionCode when the source publishes it, otherwise the version name). */
    val available: Boolean
        get() {
            val l = latest ?: return false
            l.versionCode?.let { return it > currentCode }
            val remote = VersionName.parse(l.versionName) ?: return false
            val local = VersionName.parse(current) ?: return false
            return remote > local
        }
}

/**
 * Checks where a newer FlaK is published — a GitHub repository ("owner/repo" or its URL; releases,
 * including pre-releases) or any HTTPS JSON manifest (`{"versionName","versionCode","url","notes"}`).
 * FlaK has no update server of its own, so nothing is checked until the user sets a source.
 * Results are cached; automatic checks run at most once a day. Nothing is downloaded or installed
 * here: "Завантажити" opens the link, and Android asks the user to confirm the installation.
 */
@Singleton
class UpdateChecker @Inject constructor(@dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context, private val prefs: Preferences, http: OkHttpClient) {
    private fun ui(id: Int, vararg args: Any) = dev.flak.ai.data.AppLanguageSettings.text(context, id, *args)

    private val client = http.newBuilder().followRedirects(true).followSslRedirects(false).callTimeout(20, java.util.concurrent.TimeUnit.SECONDS).build()
    private val guardedClient = dev.flak.ai.network.Ssrf.sharedHttp.newBuilder().followRedirects(true).followSslRedirects(false).callTimeout(20, java.util.concurrent.TimeUnit.SECONDS).build()

    var githubApi = DEFAULT_GITHUB_API
    var now: () -> Long = System::currentTimeMillis

    suspend fun state(): UpdateState {
        val p = prefs.values.first()
        return UpdateState(
            current = BuildConfig.VERSION_NAME,
            currentCode = BuildConfig.VERSION_CODE,
            source = p[SOURCE].orEmpty(),
            latest = runCatching { UpdateRelease.from(JSONObject(p[LATEST].orEmpty())) }.getOrNull(),
            checkedAt = p[CHECKED]?.toLongOrNull() ?: 0,
            error = p[ERROR].orEmpty(),
        )
    }

    suspend fun setSource(value: String) {
        // A different source means the cached answer is not about it. One edit: a check finishing
        // meanwhile never sees the new source with the old answer.
        prefs.edit { mapOf(SOURCE to value.trim(), LATEST to "", CHECKED to "0", ERROR to "") }
    }

    /** Automatic check: only with a source and when the cached result is older than a day. */
    suspend fun checkIfDue(): UpdateState {
        val s = state()
        if (!s.configured || now() - s.checkedAt < INTERVAL_MS) return s
        return check()
    }

    /** "Перевірити зараз". */
    suspend fun check(): UpdateState {
        val s = state()
        if (!s.configured) return s
        // Cancellation is not a failed check (runCatching used to save it as the error).
        val result = try { Result.success(fetch(s.source)) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Result.failure(e) }
        // Written only while the source is still the one checked: a source changed during the request
        // never gets the old source's answer.
        prefs.edit { current ->
            if (current[SOURCE].orEmpty() != s.source) null
            else result.fold(
                { release -> mapOf(CHECKED to now().toString(), LATEST to release?.toJson()?.toString().orEmpty(),
                    ERROR to if (release == null) ui(dev.flak.ai.R.string.update_no_version) else "") },
                { e -> mapOf(CHECKED to now().toString(), ERROR to (e.message ?: e.javaClass.simpleName)) },
            )
        }
        return state()
    }

    /** A found update is announced once per version (the About screen always shows it). */
    suspend fun shouldAnnounce(s: UpdateState): Boolean {
        val v = s.latest?.versionName ?: return false
        if (prefs.values.first()[ANNOUNCED] == v) return false
        prefs.set(ANNOUNCED, v)
        return true
    }

    private suspend fun fetch(source: String): UpdateRelease? {
        val repo = githubRepo(source)
        return if (repo != null) {
            val arr = JSONArray(get("$githubApi/repos/$repo/releases?per_page=10", requirePublic = githubApi == DEFAULT_GITHUB_API))
            (0 until arr.length()).map { arr.getJSONObject(it) }.filter { !it.optBoolean("draft") }.mapNotNull(::fromGithub).maxWithOrNull(compareBy { VersionName.parse(it.versionName) ?: VersionName(0, 0, 0, 0, 0) })
        } else {
            require(source.startsWith("https://")) { ui(dev.flak.ai.R.string.update_bad_source) }
            val testManifest = githubApi != DEFAULT_GITHUB_API && source.startsWith(githubApi)
            val o = JSONObject(get(source, requirePublic = !testManifest))
            val name = o.optString("versionName").ifBlank { o.optString("version") }.removePrefix("v")
            if (name.isBlank()) null
            else UpdateRelease(
                name,
                if (!o.isNull("versionCode")) o.optInt("versionCode").takeIf { it > 0 } else null,
                httpsOnly(o.optString("url").ifBlank { o.optString("downloadUrl") }),
                httpsOnly(o.optString("page")),
                o.optString("notes").ifBlank { o.optString("changelog") }.take(MAX_NOTES),
                o.optString("published"),
            )
        }
    }

    private fun httpsOnly(url: String): String = url.trim().takeIf { it.startsWith("https://") }.orEmpty()

    private fun fromGithub(o: JSONObject): UpdateRelease? {
        val tag = o.optString("tag_name").removePrefix("v").removePrefix("FlaK-").removePrefix("flak-")
        if (VersionName.parse(tag) == null) return null
        val assets = o.optJSONArray("assets") ?: JSONArray()
        val apks = (0 until assets.length()).map { assets.getJSONObject(it) }.filter { it.optString("name").endsWith(".apk") }
        val apk = apks.firstOrNull { it.optString("name").contains("release", true) } ?: apks.firstOrNull()
        return UpdateRelease(tag, null, httpsOnly(apk?.optString("browser_download_url").orEmpty()), httpsOnly(o.optString("html_url")), o.optString("body").take(MAX_NOTES), o.optString("published_at"))
    }

    private suspend fun get(url: String, requirePublic: Boolean = true): String =
        withContext(Dispatchers.IO) {
            val active = if (requirePublic) guardedClient else client
            active.newCall(Request.Builder().url(url).header("Accept", "application/vnd.github+json, application/json").build()).awaitResponse().use { r ->
                require(r.request.url.isHttps) { ui(dev.flak.ai.R.string.update_bad_source) }
                if (!r.isSuccessful) error(ui(dev.flak.ai.R.string.update_http, r.code))
                val body = r.body ?: error(ui(dev.flak.ai.R.string.update_empty))
                if (body.contentLength() > MAX_BYTES) error(ui(dev.flak.ai.R.string.update_too_large))
                body.source().let { src ->
                    src.request(MAX_BYTES + 1L)
                    if (src.buffer.size > MAX_BYTES) error(ui(dev.flak.ai.R.string.update_too_large))
                    src.buffer.readUtf8()
                }
            }
        }

    companion object {
        const val SOURCE = "updateSource"
        const val LATEST = "updateLatest"
        const val CHECKED = "updateCheckedAt"
        const val ERROR = "updateError"
        const val ANNOUNCED = "updateAnnounced"
        const val INTERVAL_MS = 24 * 60 * 60 * 1000L
        private const val DEFAULT_GITHUB_API = "https://api.github.com"
        private const val MAX_BYTES = 1_000_000L
        private const val MAX_NOTES = 8_000

        /** "owner/repo", "github.com/owner/repo" or "https://github.com/owner/repo(/releases…)". */
        fun githubRepo(source: String): String? {
            val t = source.trim().removeSuffix("/").removeSuffix(".git")
            Regex("^(?:https?://)?(?:www\\.)?github\\.com/([\\w.-]+)/([\\w.-]+)").find(t)?.let { return "${it.groupValues[1]}/${it.groupValues[2]}" }
            return Regex("^([\\w.-]+)/([\\w.-]+)$").find(t)?.let { "${it.groupValues[1]}/${it.groupValues[2]}" }
        }
    }
}
