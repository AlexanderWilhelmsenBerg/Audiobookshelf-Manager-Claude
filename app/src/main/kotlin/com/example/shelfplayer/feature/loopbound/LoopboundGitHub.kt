package com.example.shelfplayer.feature.loopbound

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection.HTTP_MOVED_TEMP
import java.net.HttpURLConnection.HTTP_NOT_FOUND
import java.util.concurrent.TimeUnit

internal data class LoopboundBuild(
    val revision: String,
    val artifactId: Long,
    val digest: String,
    val pr: Int? = null,
) {
    val tag: String get() = loopboundTag(pr, revision)
}

internal data class LoopboundPullRequest(val number: Int, val title: String)

internal data class LoopboundUpdateCheck(
    val repositoryRevision: String,
    val publishedRevision: String?,
    val update: LoopboundBuild?,
)

internal class LoopboundGitHub(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(GAME_REQUEST_TIMEOUT_MINUTES, TimeUnit.MINUTES)
        .build(),
) {
    fun openPullRequests(): List<LoopboundPullRequest> {
        val entries = mutableListOf<LoopboundPullRequest>()
        for (page in 1..MAX_PULL_REQUEST_PAGES) {
            val url = endpoint("pulls").newBuilder()
                .addQueryParameter("state", "open")
                .addQueryParameter("per_page", "100")
                .addQueryParameter("page", page.toString())
                .build()
            val hasNext = client.newCall(apiRequest(url)).execute().use { response ->
                response.requireSuccess()
                JSONArray(response.jsonBody()).objects().mapNotNull { pullRequest(it) }.forEach(entries::add)
                response.header("Link")?.contains("rel=\"next\"") == true
            }
            if (!hasNext) break
        }
        return entries.distinctBy(LoopboundPullRequest::number)
    }

    fun check(pr: Int?, installed: String?, allowVersionSwitch: Boolean = false): LoopboundUpdateCheck {
        val head = if (pr == null) mainHead() else pullRequestHead(pr)
        val tagged = optionalJson(endpoint("releases", "tags", loopboundTag(pr, head)))
        val exact = tagged?.let { verifyRelease(it, pr, head) }
        val published = exact ?: if (pr == null) olderMainRelease(head) else null
        val update = published?.takeUnless { it.revision == installed }?.takeIf {
            installed == null || allowVersionSwitch || pr != null || isAhead(installed, it.revision)
        }
        return LoopboundUpdateCheck(head, published?.revision, update)
    }

    private fun olderMainRelease(head: String): LoopboundBuild? {
        val release = optionalJson(endpoint("releases", "latest")) ?: return null
        val build = verifyRelease(release, pr = null, head = head) ?: return null
        return build.takeIf { it.revision == head || isAhead(it.revision, head) }
    }

    private fun verifyRelease(release: JSONObject, pr: Int?, head: String): LoopboundBuild? {
        val build = parseLoopboundRelease(release, pr, head) ?: return null
        val commit = optionalJson(endpoint("git", "ref", "tags", build.tag))?.optJSONObject("object")
        return build.takeIf { commit?.optString("type") == "commit" && commit.optString("sha") == build.revision }
    }

    private fun mainHead(): String = json(endpoint("branches", "main")).optJSONObject("commit").validRevision()

    private fun pullRequestHead(pr: Int): String {
        val request = json(endpoint("pulls", pr.toString()))
        if (request.optString("state") != "open") throw IOException("Loopbound pull request is closed.")
        return request.optJSONObject("head").validRevision()
    }

    fun download(build: LoopboundBuild, copy: (InputStream) -> Unit) {
        val request = Request.Builder().url(releaseAssetUrl(build.tag)).build()
        val redirect = client.newCall(request).execute().use { response ->
            if (response.isSuccessful) {
                response.body.byteStream().use(copy)
                return
            }
            if (response.code != HTTP_MOVED_TEMP) {
                response.requireSuccess()
                throw IOException("Unexpected Loopbound release response.")
            }
            response.header("Location")?.let(request.url::resolve)?.takeIf(::releaseStorageAllowed)
                ?: throw IOException("Invalid Loopbound release storage.")
        }
        client.newCall(Request.Builder().url(redirect).build()).execute().use { response ->
            response.requireSuccess()
            response.body.byteStream().use(copy)
        }
    }

    private fun isAhead(base: String, candidate: String): Boolean = optionalJson(
        endpoint("compare", "$base...$candidate").newBuilder()
            .addQueryParameter("per_page", "1")
            .addQueryParameter("page", "2")
            .build(),
    )?.optString("status") == "ahead"

    private fun optionalJson(url: HttpUrl): JSONObject? = client.newCall(apiRequest(url)).execute().use {
        if (it.code == HTTP_NOT_FOUND) return@use null
        it.requireSuccess()
        JSONObject(it.jsonBody())
    }

    private fun json(url: HttpUrl): JSONObject = optionalJson(url) ?: throw IOException("Loopbound source unavailable.")

    private fun endpoint(vararg segments: String): HttpUrl = api.newBuilder().apply {
        segments.forEach { addPathSegment(it) }
    }.build()

    private fun apiRequest(url: HttpUrl): Request = Request.Builder()
        .url(url)
        .header("Accept", "application/vnd.github+json")
        .header("X-GitHub-Api-Version", "2026-03-10")
        .build()
}

internal fun parseLoopboundRelease(release: JSONObject, pr: Int?, head: String): LoopboundBuild? {
    val tag = release.optString("tag_name")
    val revision = tag.substringAfterLast('-')
    val isPr = pr != null
    val correctChannel = release.optBoolean("prerelease", !isPr) == isPr && (!isPr || head == revision)
    val isPublished = !release.optBoolean("draft", true) &&
        release.optJSONObject("author")?.optString("login") == "github-actions[bot]"
    if (!isPublished || !correctChannel || tag != loopboundTag(pr, revision)) return null
    val asset = release.optJSONArray("assets")?.objects()
        ?.singleOrNull { it.optString("name") == GAME_ASSET && it.optString("state") == "uploaded" }
        ?: return null
    if (asset.optString("browser_download_url") != releaseAssetUrl(tag)) return null
    val digest = digestPattern.matchEntire(asset.optString("digest"))?.groupValues?.get(1) ?: return null
    val id = asset.optLong("id")
    val validAsset = id > 0 && asset.optLong("size") in 1..MAX_LOOPBOUND_ARCHIVE_BYTES
    return LoopboundBuild(revision, id, digest, pr).takeIf { validAsset && LOOPBOUND_REVISION.matches(revision) }
}

private fun JSONObject?.validRevision(): String = this?.optString("sha")?.takeIf(LOOPBOUND_REVISION::matches)
    ?: throw IOException("Invalid Loopbound commit.")

private fun pullRequest(body: JSONObject): LoopboundPullRequest? {
    val number = body.optInt("number")
    val title = body.optString("title")
    return if (number > 0 && title.isNotBlank()) LoopboundPullRequest(number, title) else null
}

private fun loopboundTag(pr: Int?, revision: String): String =
    if (pr == null) "bookwave-main-$revision" else "bookwave-pr-$pr-$revision"

private fun releaseAssetUrl(tag: String): String = "https://github.com/$REPOSITORY/releases/download/$tag/$GAME_ASSET"

private fun releaseStorageAllowed(url: HttpUrl): Boolean = url.isHttps && url.port == HTTPS_PORT &&
    url.username.isEmpty() && url.password.isEmpty() && url.host in releaseStorageHosts

private fun Response.requireSuccess() {
    if (code == HTTP_TOO_MANY_REQUESTS || (!isSuccessful && header("X-RateLimit-Remaining") == "0")) {
        throw LoopboundRateLimited()
    }
    if (!isSuccessful) throw IOException("Loopbound download or metadata unavailable.")
}

private fun Response.jsonBody(): String = peekBody(MAX_API_BYTES).string()

private fun JSONArray.objects(): Sequence<JSONObject> = (0 until length()).asSequence().mapNotNull(::optJSONObject)

internal class LoopboundRateLimited : IOException()

internal val LOOPBOUND_REVISION = Regex("[a-f0-9]{40}")
private val digestPattern = Regex("sha256:([a-f0-9]{64})")
private const val REPOSITORY = "AlexanderWilhelmsenBerg/Loopbound"
private val api = "https://api.github.com/repos/$REPOSITORY".toHttpUrl()
private val releaseStorageHosts = setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com")
private const val GAME_ASSET = "loopbound-web.zip"
private const val HTTPS_PORT = 443
private const val HTTP_TOO_MANY_REQUESTS = 429
private const val MAX_PULL_REQUEST_PAGES = 5
private const val GAME_REQUEST_TIMEOUT_MINUTES = 5L
private const val MAX_API_BYTES = 2L * 1024L * 1024L
