package com.example.shelfplayer.feature.loopbound

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LoopboundGitHubTest {
    @Test
    fun pullRequestBuildUsesTheExactHeadAndTrustedWorkflow() {
        val client = github { request ->
            when (request.url.pathSegments.last()) {
                "42" -> response(request, """{"head":{"sha":"$REVISION"}}""")

                "artifacts" -> {
                    assertEquals("bookwave-game-pr-$REVISION", request.url.queryParameter("name"))
                    response(request, artifacts)
                }

                "25" -> response(request, trustedRun("workflow_dispatch"))

                else -> error("Unexpected request")
            }
        }
        assertEquals(LoopboundBuild(REVISION, 7, DIGEST, isPr = true), client.find(TOKEN, 42, null))

        val wrongWorkflow = github { request ->
            when (request.url.pathSegments.last()) {
                "42" -> response(request, """{"head":{"sha":"$REVISION"}}""")
                "artifacts" -> response(request, artifacts)
                "25" -> response(request, trustedRun("workflow_dispatch").replace("bookwave-game", "ci"))
                else -> error("Unexpected request")
            }
        }
        assertNull(wrongWorkflow.find(TOKEN, 42, null))
    }

    @Test
    fun mainRejectsManualBuildsAndOlderRevisions() {
        fun feed(event: String, relation: String) = github { request ->
            when {
                request.url.pathSegments.last() == "artifacts" -> {
                    assertEquals("bookwave-game-main", request.url.queryParameter("name"))
                    response(request, artifacts.replace("bookwave-game-pr-$REVISION", "bookwave-game-main"))
                }

                request.url.pathSegments.last() == "25" -> response(
                    request,
                    trustedRun(event).replace("bookwave-game.yml", "bookwave-main-game.yml"),
                )

                request.url.pathSegments.contains("compare") -> response(request, """{"status":"$relation"}""")

                else -> error("Unexpected request")
            }
        }
        assertNull(feed("workflow_dispatch", "ahead").find(TOKEN, null, INSTALLED))
        assertNull(feed("workflow_run", "behind").find(TOKEN, null, INSTALLED))
        assertEquals(
            REVISION,
            feed("workflow_run", "behind").find(TOKEN, null, INSTALLED, allowMainSwitch = true)?.revision,
        )
        assertEquals(REVISION, feed("workflow_run", "ahead").find(TOKEN, null, INSTALLED)?.revision)
    }

    @Test
    fun debugDoesNotOfferAnOlderMainBuildWhenTheNewestIsAlreadyInstalled() {
        val entry = JSONObject(artifacts).getJSONArray("artifacts").getJSONObject(0)
            .put("name", "bookwave-game-main")
            .put("created_at", "2026-12-11T12:00:00Z")
        val older = JSONObject(entry.toString()).put("created_at", "2026-12-12T12:00:00Z")
            .put("workflow_run", JSONObject().put("id", 24))
        val feed = JSONObject().put("artifacts", JSONArray().put(older).put(entry))
        val client = github { request ->
            when (request.url.pathSegments.last()) {
                "artifacts" -> response(request, feed.toString())

                "25" -> response(request, mainRun())

                "24" -> response(
                    request,
                    mainRun().replace(REVISION, INSTALLED).replace("\"run_number\":2", "\"run_number\":1"),
                )

                else -> error("Unexpected request")
            }
        }
        assertNull(client.find(TOKEN, null, REVISION, allowMainSwitch = true))
        assertEquals(REVISION, client.find(TOKEN, null, INSTALLED, allowMainSwitch = true)?.revision)
    }

    @Test
    fun credentialsOnlyGoToGitHubAndDispatchIsLimitedToTheGameWorker() {
        val client = github { request ->
            when {
                request.url.pathSegments.last() == "dispatches" -> {
                    assertEquals("Bearer $TOKEN", request.header("Authorization"))
                    assertEquals("bookwave-game.yml", request.url.pathSegments.dropLast(1).last())
                    val buffer = Buffer()
                    assertNotNull(request.body).writeTo(buffer)
                    val payload = JSONObject(buffer.readUtf8())
                    assertEquals("main", payload.getString("ref"))
                    assertEquals("42", payload.getJSONObject("inputs").getString("pr"))
                    response(request, "")
                }

                request.url.host == "api.github.com" -> {
                    assertEquals("Bearer $TOKEN", request.header("Authorization"))
                    response(request, "", 302).newBuilder()
                        .header("Location", "https://game.blob.core.windows.net/artifact.zip")
                        .build()
                }

                else -> {
                    assertEquals("game.blob.core.windows.net", request.url.host)
                    assertNull(request.header("Authorization"))
                    response(request, "archive")
                }
            }
        }
        client.requestPrBuild(TOKEN, 42)
        client.download(TOKEN, LoopboundBuild(REVISION, 7, DIGEST)) {
            assertEquals("archive", it.bufferedReader().use { reader -> reader.readText() })
        }
    }

    @Test
    fun stableAndPreviewSelectDifferentVerifiedReleases() {
        legacyReleaseFixture = false
        val mainTag = "bookwave-main-$REVISION"
        val prTag = "bookwave-pr-42-$INSTALLED"
        val client = github { request ->
            when (request.url.pathSegments.last()) {
                "latest" -> response(request, release(mainTag))

                "42" -> response(request, """{"head":{"sha":"$INSTALLED"}}""")

                "main" -> response(request, """{"commit":{"sha":"$REVISION"}}""")

                prTag -> if (request.url.pathSegments.contains("git")) {
                    response(request, """{"object":{"type":"commit","sha":"$INSTALLED"}}""")
                } else {
                    response(request, release(prTag, prerelease = true))
                }

                mainTag -> response(request, """{"object":{"type":"commit","sha":"$REVISION"}}""")

                "$INSTALLED...$REVISION" -> response(request, """{"status":"ahead"}""")

                else -> error("Unexpected request: ${request.url}")
            }
        }
        assertEquals(LoopboundBuild(REVISION, 7, DIGEST, fromRelease = true), client.find(TOKEN, null, INSTALLED))
        assertEquals(
            LoopboundBuild(INSTALLED, 7, DIGEST, isPr = true, fromRelease = true),
            client.find(TOKEN, 42, REVISION),
        )
        assertNull(client.find(TOKEN, null, REVISION))
        assertEquals(REVISION, client.find(TOKEN, null, INSTALLED, allowMainSwitch = true)?.revision)
    }

    @Test
    fun previewRequiresTheCurrentHeadAndAnUploadedDigest() {
        val tag = "bookwave-pr-42-$REVISION"
        val candidate = JSONObject(release(tag, prerelease = true))
        assertNull(parseLoopboundRelease(candidate, 42, INSTALLED))
        assertNull(parseLoopboundRelease(candidate, null, null))
        candidate.put("draft", true)
        assertNull(parseLoopboundRelease(candidate, 42, REVISION))
        candidate.put("draft", false)
        candidate.getJSONArray("assets").getJSONObject(0).remove("digest")
        assertNull(parseLoopboundRelease(candidate, 42, REVISION))
    }

    @Test
    fun releaseDownloadAcceptsBinaryOrSignedStorageWithoutForwardingCredentials() {
        for (redirect in listOf(false, true)) {
            val client = github { request ->
                if (request.url.host == "api.github.com") {
                    assertEquals(listOf("releases", "assets", "7"), request.url.pathSegments.takeLast(3))
                    assertEquals("Bearer $TOKEN", request.header("Authorization"))
                    assertEquals("application/octet-stream", request.header("Accept"))
                    if (redirect) {
                        response(request, "", 302).newBuilder()
                            .header("Location", "https://release-assets.githubusercontent.com/loopbound-web.zip")
                            .build()
                    } else {
                        response(request, "archive")
                    }
                } else {
                    assertEquals("release-assets.githubusercontent.com", request.url.host)
                    assertNull(request.header("Authorization"))
                    response(request, "archive")
                }
            }
            client.download(TOKEN, LoopboundBuild(REVISION, 7, DIGEST, fromRelease = true)) {
                assertEquals("archive", it.bufferedReader().use { reader -> reader.readText() })
            }
        }
    }

    private fun release(tag: String, prerelease: Boolean = false) = """
        {"tag_name":"$tag","draft":false,"prerelease":$prerelease,"author":{"login":"github-actions[bot]"},
         "assets":[{"name":"loopbound-web.zip","state":"uploaded","id":7,"size":300,"digest":"sha256:$DIGEST"}]}
    """.trimIndent()

    private fun github(respond: (Request) -> Response): LoopboundGitHub = LoopboundGitHub(
        OkHttpClient.Builder().followRedirects(false).addInterceptor {
            val request = it.request()
            if (request.url.pathSegments.contains("releases") &&
                request.url.pathSegments.last() in setOf("latest", "bookwave-pr-42-$REVISION") &&
                legacyReleaseFixture
            ) {
                response(request, "", 404)
            } else {
                respond(request)
            }
        }.build(),
    )

    private var legacyReleaseFixture = true

    private fun response(request: Request, body: String, code: Int = 200): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("GitHub fixture")
        .body(body.toResponseBody())
        .build()

    private fun mainRun() = trustedRun("workflow_run").replace("bookwave-game.yml", "bookwave-main-game.yml")

    private fun trustedRun(event: String) = """
        {"event":"$event","path":".github/workflows/bookwave-game.yml@main","head_branch":"main",
         "head_sha":"$REVISION","head_repository":{"full_name":"AlexanderWilhelmsenBerg/Loopbound"},
         "conclusion":"success","run_number":2}
    """.trimIndent()

    private val artifacts = """
        {"artifacts":[{"name":"bookwave-game-pr-$REVISION","id":7,"digest":"sha256:$DIGEST",
         "size_in_bytes":300,"expired":false,"workflow_run":{"id":25}}]}
    """.trimIndent()

    private companion object {
        val REVISION = "a".repeat(40)
        val INSTALLED = "b".repeat(40)
        val DIGEST = "c".repeat(64)
        const val TOKEN = "fixture-token"
    }
}
