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
        val prRevision = pr?.let {
            json(endpoint("pulls", it.toString()), token).optJSONObject("head")?.optString("sha")
        }
        if (pr != null && (prRevision == null || !LOOPBOUND_REVISION.matches(prRevision))) throw IOException()
        val name = if (prRevision == null) "bookwave-game-main" else "bookwave-game-pr-$prRevision"
        val feed = endpoint("actions", "artifacts").newBuilder()
            .addQueryParameter("name", name)
            .addQueryParameter("per_page", "15")
            .build()
        val artifacts = json(feed, token).getJSONArray("artifacts")
        val candidates = artifacts.objects()
            .filter { it.optString("name") == name && !it.optBoolean("expired", true) }
            .mapNotNull { verifiedBuild(it, token, prRevision) }
            .sortedByDescending { it.runNumber }
            .map { it.build }
        if (pr != null || allowMainSwitch || installed == null) {
            return candidates.firstOrNull()?.takeUnless { it.revision == installed }
        }
        return candidates.firstOrNull { it.revision != installed && isAhead(installed, it.revision, token) }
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
        val request = authenticated(endpoint("actions", "artifacts", build.artifactId.toString(), "zip"), token).build()
        val assetUrl = client.newCall(request).execute().use { response ->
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
