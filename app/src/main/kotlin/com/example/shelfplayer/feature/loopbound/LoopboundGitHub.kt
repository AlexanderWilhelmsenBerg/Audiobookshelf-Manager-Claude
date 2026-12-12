package com.example.shelfplayer.feature.loopbound

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection.HTTP_FORBIDDEN
import java.net.HttpURLConnection.HTTP_MOVED_TEMP
import java.net.HttpURLConnection.HTTP_NOT_FOUND
import java.net.HttpURLConnection.HTTP_UNAUTHORIZED
import java.util.concurrent.TimeUnit

internal data class LoopboundBuild(
    val revision: String,
    val artifactId: Long,
    val digest: String,
    val isPr: Boolean = false,
    val fromRelease: Boolean = false,
)

private data class PackagedLoopbound(val build: LoopboundBuild, val runNumber: Long)

internal data class LoopboundPullRequest(val number: Int, val title: String)

internal class LoopboundGitHub(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(GAME_REQUEST_TIMEOUT_MINUTES, TimeUnit.MINUTES)
        .build(),
) {
    fun openPullRequests(token: String): List<LoopboundPullRequest> = JSONArray(
        jsonBody(api.newBuilder().addPathSegment("pulls").addQueryParameter("per_page", "30").build(), token),
    ).objects().mapNotNull {
        val number = it.optInt("number")
        val title = it.optString("title")
        if (number > 0 && title.isNotBlank()) LoopboundPullRequest(number, title) else null
    }.toList()

    fun find(token: String, pr: Int?, installed: String?, allowMainSwitch: Boolean = false): LoopboundBuild? {
        val prRevision = pr?.let { pullRequestRevision(token, it) }
        val release = findRelease(token, pr, prRevision)
        val candidates = if (release == null) actionArtifacts(token, prRevision) else listOf(release)
        if (pr != null || allowMainSwitch || installed == null) {
            return candidates.firstOrNull()?.takeUnless { it.revision == installed }
        }
        return candidates.firstOrNull { it.revision != installed && isAhead(installed, it.revision, token) }
    }

    private fun pullRequestRevision(token: String, pr: Int): String = json(endpoint("pulls", pr.toString()), token)
        .optJSONObject("head")?.optString("sha")?.takeIf(LOOPBOUND_REVISION::matches) ?: throw IOException()

    private fun actionArtifacts(token: String, prRevision: String?): List<LoopboundBuild> {
        val name = if (prRevision == null) "bookwave-game-main" else "bookwave-game-pr-$prRevision"
        val feed = endpoint("actions", "artifacts").newBuilder()
            .addQueryParameter("name", name)
            .addQueryParameter("per_page", "15")
            .build()
        return json(feed, token).getJSONArray("artifacts").objects()
            .filter { it.optString("name") == name && !it.optBoolean("expired", true) }
            .mapNotNull { verifiedBuild(it, token, prRevision) }
            .sortedByDescending { it.runNumber }
            .map { it.build }
            .toList()
    }

    private fun findRelease(token: String, pr: Int?, prRevision: String?): LoopboundBuild? {
        val url = if (pr == null) {
            endpoint("releases", "latest")
        } else {
            endpoint("releases", "tags", "bookwave-pr-$pr-" + requireNotNull(prRevision))
        }
        val release = optionalJson(url, token) ?: return null
        val build = parseLoopboundRelease(release, pr, prRevision) ?: return null
        val tag = release.getString("tag_name")
        val commit = optionalJson(endpoint("git", "ref", "tags", tag), token)?.optJSONObject("object")
        val matchesTag = commit?.optString("type") == "commit" && commit.optString("sha") == build.revision
        return build.takeIf { matchesTag && (pr != null || isMainRevision(token, build.revision)) }
    }

    private fun isMainRevision(token: String, revision: String): Boolean {
        val main = json(endpoint("branches", "main"), token).optJSONObject("commit")?.optString("sha")
            ?.takeIf(LOOPBOUND_REVISION::matches) ?: return false
        return main == revision || isAhead(revision, main, token)
    }

    private fun optionalJson(url: HttpUrl, token: String): JSONObject? =
        client.newCall(authenticated(url, token).build()).execute().use {
            if (it.code == HTTP_NOT_FOUND) return@use null
            it.requireSuccess()
            JSONObject(it.peekBody(MAX_API_BYTES).string())
        }

    fun requestPrBuild(token: String, pr: Int) {
        require(pr > 0)
        val data = JSONObject().put("ref", "main").put("inputs", JSONObject().put("pr", pr.toString()))
        val request = authenticated(endpoint("actions", "workflows", "bookwave-game.yml", "dispatches"), token)
            .post(data.toString().toRequestBody(JSON))
            .build()
        client.newCall(request).execute().use { it.requireSuccess() }
    }

    fun download(token: String, build: LoopboundBuild, copy: (InputStream) -> Unit) {
        val id = build.artifactId.toString()
        val request = if (build.fromRelease) {
            authenticated(endpoint("releases", "assets", id), token)
                .header("Accept", "application/octet-stream").build()
        } else {
            authenticated(endpoint("actions", "artifacts", id, "zip"), token).build()
        }
        val assetUrl = client.newCall(request).execute().use { response ->
            if (build.fromRelease && response.isSuccessful) {
                response.body.byteStream().use(copy)
                return
            }
            if (response.code != HTTP_MOVED_TEMP) {
                response.requireSuccess()
                throw IOException()
            }
            response.header("Location")?.let(request.url::resolve)?.takeIf(::artifactDownloadAllowed)
                ?: throw IOException()
        }
        // The short-lived, signed storage URL authorizes the download by itself.
        client.newCall(Request.Builder().url(assetUrl).build()).execute().use { response ->
            response.requireSuccess()
            response.body.byteStream().use(copy)
        }
    }

    private fun verifiedBuild(artifact: JSONObject, token: String, prRevision: String?): PackagedLoopbound? {
        val id = artifact.optLong("id")
        val digest = digestPattern.matchEntire(artifact.optString("digest"))?.groupValues?.get(1) ?: return null
        val runId = artifact.optJSONObject("workflow_run")?.optLong("id") ?: 0
        if (id <= 0 || runId <= 0 || artifact.optLong("size_in_bytes") !in 1..MAX_LOOPBOUND_ARCHIVE_BYTES) return null
        val run = json(endpoint("actions", "runs", runId.toString()), token)
        val revision = prRevision ?: run.optString("head_sha")
        val number = run.optLong("run_number")
        if (number <= 0 || !trustedPackagingRun(run, prRevision == null) ||
            !LOOPBOUND_REVISION.matches(revision)
        ) {
            return null
        }
        return PackagedLoopbound(LoopboundBuild(revision, id, digest, isPr = prRevision != null), number)
    }

    private fun isAhead(installed: String, candidate: String, token: String): Boolean = json(
        endpoint("compare", "$installed...$candidate").newBuilder()
            .addQueryParameter("per_page", "1")
            .addQueryParameter("page", "2")
            .build(),
        token,
    ).optString("status") == "ahead"

    private fun json(url: HttpUrl, token: String): JSONObject = JSONObject(jsonBody(url, token))

    private fun jsonBody(url: HttpUrl, token: String): String =
        client.newCall(authenticated(url, token).build()).execute().use {
            it.requireSuccess()
            it.peekBody(MAX_API_BYTES).string()
        }

    private fun authenticated(url: HttpUrl, token: String): Request.Builder = Request.Builder()
        .url(url)
        .header("Accept", "application/vnd.github+json")
        .header("X-GitHub-Api-Version", "2026-03-10")
        .header("Authorization", "Bearer $token")

    private fun endpoint(vararg segments: String): HttpUrl = api.newBuilder().apply {
        segments.forEach { addPathSegment(it) }
    }.build()
}

internal fun parseLoopboundRelease(release: JSONObject, pr: Int?, prRevision: String?): LoopboundBuild? {
    val isPr = pr != null
    val prefix = if (pr == null) "bookwave-main-" else "bookwave-pr-$pr-"
    val tag = release.optString("tag_name")
    val revision = tag.removePrefix(prefix)
    val correctChannel = release.optBoolean("prerelease") == isPr && (!isPr || prRevision == revision)
    val isPublished =
        !release.optBoolean("draft", true) &&
            release.optJSONObject("author")?.optString("login") == "github-actions[bot]"
    if (!isPublished || !correctChannel || !tag.startsWith(prefix)) return null
    val asset = release.optJSONArray("assets")?.objects()
        ?.singleOrNull { it.optString("name") == "loopbound-web.zip" && it.optString("state") == "uploaded" }
        ?: return null
    val digest = digestPattern.matchEntire(asset.optString("digest"))?.groupValues?.get(1) ?: return null
    val id = asset.optLong("id")
    val validAsset = id > 0 && asset.optLong("size") in 1..MAX_LOOPBOUND_ARCHIVE_BYTES
    return LoopboundBuild(revision, id, digest, isPr = isPr, fromRelease = true)
        .takeIf { validAsset && LOOPBOUND_REVISION.matches(revision) }
}

internal fun trustedPackagingRun(run: JSONObject, isMain: Boolean): Boolean {
    val event = run.optString("event")
    val workflow = if (isMain) "bookwave-main-game.yml" else "bookwave-game.yml"
    return run.optString("path").substringBefore('@') == ".github/workflows/$workflow" &&
        run.optString("head_branch") == "main" &&
        run.optJSONObject("head_repository")?.optString("full_name")?.equals(REPOSITORY, ignoreCase = true) == true &&
        run.optString("conclusion") == "success" &&
        (event == "workflow_run" || (!isMain && event == "workflow_dispatch"))
}

internal fun artifactDownloadAllowed(url: HttpUrl): Boolean =
    url.isHttps && url.port == HTTPS_PORT && url.username.isEmpty() && url.password.isEmpty() &&
        (
            url.host.endsWith(".blob.core.windows.net") ||
                url.host.endsWith(".actions.githubusercontent.com") ||
                url.host == "release-assets.githubusercontent.com" ||
                url.host == "objects.githubusercontent.com"
            )

private fun Response.requireSuccess() {
    if (code == HTTP_UNAUTHORIZED || code == HTTP_FORBIDDEN || code == HTTP_NOT_FOUND) throw LoopboundAccessDenied()
    if (!isSuccessful) throw IOException()
}

private fun JSONArray.objects(): Sequence<JSONObject> = (0 until length()).asSequence().mapNotNull(::optJSONObject)

internal class LoopboundAccessDenied : IOException()

internal fun validLoopboundToken(token: String): Boolean = token.isNotEmpty() && token.all { it in '!'..'~' }

internal val LOOPBOUND_REVISION = Regex("[a-f0-9]{40}")
private val digestPattern = Regex("sha256:([a-f0-9]{64})")
private const val REPOSITORY = "AlexanderWilhelmsenBerg/Loopbound"
private val api = "https://api.github.com/repos/$REPOSITORY".toHttpUrl()
private val JSON = "application/json".toMediaType()
private const val HTTPS_PORT = 443
private const val GAME_REQUEST_TIMEOUT_MINUTES = 5L
private const val MAX_API_BYTES = 2L * 1024L * 1024L
