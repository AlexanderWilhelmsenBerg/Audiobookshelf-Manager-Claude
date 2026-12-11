package com.example.shelfplayer.updates

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

internal enum class UpdateChannel(val id: String, val prerelease: Boolean) {
    Debug("debug", true),
    Release("release", false),
    Companion("companion", true),
}

internal data class PublishedUpdate(val versionCode: Long, val size: Long, val sha256: String, val url: HttpUrl)

/** SET-002. Public GitHub updates use a client with no access to Audiobookshelf credentials. */
internal class GitHubUpdateFeed(private val client: OkHttpClient) {
    fun newerThan(channel: UpdateChannel, installedCode: Long): PublishedUpdate? {
        var newest: PublishedUpdate? = null
        for (page in 1..MAX_PAGES) {
            val url = FEED.newBuilder().addQueryParameter("page", page.toString()).build()
            val request = Request.Builder().url(url).header("Accept", "application/vnd.github+json").build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("Update feed unavailable")
                val body = JSONArray(response.peekBody(MAX_FEED_BYTES).string())
                val candidate = selectUpdate(body, channel, newest?.versionCode ?: installedCode)
                if (candidate != null) newest = candidate
                if (response.header("Link")?.contains("rel=\"next\"") != true) return newest
            }
        }
        throw IOException("Update feed exceeds page limit")
    }
}

internal fun selectUpdate(releases: JSONArray, channel: UpdateChannel, installedCode: Long): PublishedUpdate? =
    (0 until releases.length()).asSequence()
        .mapNotNull(releases::optJSONObject)
        .mapNotNull { it.updateFor(channel, installedCode) }
        .maxByOrNull(PublishedUpdate::versionCode)

private fun JSONObject.updateFor(channel: UpdateChannel, installedCode: Long): PublishedUpdate? {
    if (optBoolean("draft", true) || optBoolean("prerelease", !channel.prerelease) != channel.prerelease) return null
    val prefix = "bookwave-${channel.id}-"
    val tag = optString("tag_name")
    val code = tag.removePrefix(prefix).toLongOrNull()?.takeIf { tag == "$prefix$it" && it > installedCode }
        ?: return null
    val assets = optJSONArray("assets") ?: return null
    val filename = "$tag.apk"
    val url = "https://github.com/$REPOSITORY/releases/download/$tag/$filename".toHttpUrl()
    return (0 until assets.length()).asSequence()
        .mapNotNull(assets::optJSONObject)
        .filter { it.optString("name") == filename && it.optString("browser_download_url") == url.toString() }
        .mapNotNull { asset ->
            val digest = SHA256.matchEntire(asset.optString("digest"))?.groupValues?.get(1)
            val bytes = asset.optLong("size", -1)
            if (digest == null || bytes !in 1..MAX_APK_BYTES) null else PublishedUpdate(code, bytes, digest, url)
        }
        .singleOrNull()
}

internal fun githubUpdateClient(): OkHttpClient = OkHttpClient.Builder()
    .callTimeout(CALL_TIMEOUT_MINUTES, TimeUnit.MINUTES)
    .followSslRedirects(false)
    .addNetworkInterceptor { chain ->
        val request = chain.request()
        if (!request.url.isHttps || request.url.host !in UPDATE_HOSTS) throw IOException("Unexpected update host")
        chain.proceed(request)
    }
    .build()

private const val REPOSITORY = "AlexanderWilhelmsenBerg/Audiobookshelf-Manager-Claude"
private val FEED = "https://api.github.com/repos/$REPOSITORY/releases?per_page=100".toHttpUrl()
private val UPDATE_HOSTS = setOf(
    "api.github.com",
    "github.com",
    "release-assets.githubusercontent.com",
    "objects.githubusercontent.com",
)
private val SHA256 = Regex("sha256:([a-f0-9]{64})")
private const val MAX_PAGES = 10
private const val MAX_FEED_BYTES = 4L * 1024 * 1024
private const val MAX_APK_BYTES = 256L * 1024 * 1024
private const val CALL_TIMEOUT_MINUTES = 5L
