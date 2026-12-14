package com.example.shelfplayer.feature.loopbound

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LoopboundGitHubTest {
    @Test
    fun listsOpenPullRequestsWithoutGitHubCredentials() {
        val client = github { request ->
            assertEquals("pulls", request.url.pathSegments.last())
            assertEquals("open", request.url.queryParameter("state"))
            when (request.url.queryParameter("page")) {
                "1" -> response(request, """[{"number":42,"title":"Map playtest"}]""").newBuilder()
                    .header("Link", "<https://api.github.com/example?page=2>; rel=\"next\"")
                    .build()

                "2" -> response(request, """[{"number":43,"title":"Audio playtest"}]""")

                else -> error("Unexpected page")
            }
        }

        assertEquals(
            listOf(LoopboundPullRequest(42, "Map playtest"), LoopboundPullRequest(43, "Audio playtest")),
            client.openPullRequests(),
        )
    }

    @Test
    fun reportsMainHeadWhileItsPackageIsStillBeingBuilt() {
        val client = github { request ->
            when (request.url.pathSegments.last()) {
                "main" -> response(request, """{"commit":{"sha":"$HEAD"}}""")
                "bookwave-main-$HEAD", "latest" -> response(request, "", 404)
                else -> error("Unexpected request")
            }
        }

        assertEquals(LoopboundUpdateCheck(HEAD, null, null), client.check(null, INSTALLED))
    }

    @Test
    fun stableOnlyOffersAnAdvancingPublishedMainPackage() {
        val publishedTag = "bookwave-main-$PUBLISHED"
        fun feed(relation: String) = github { request ->
            when (request.url.pathSegments.last()) {
                "main" -> response(request, """{"commit":{"sha":"$HEAD"}}""")
                "bookwave-main-$HEAD" -> response(request, "", 404)
                "latest" -> response(request, release(publishedTag))
                publishedTag -> response(request, tagRef(PUBLISHED))
                "$PUBLISHED...$HEAD" -> response(request, """{"status":"ahead"}""")
                "$INSTALLED...$PUBLISHED" -> response(request, """{"status":"$relation"}""")
                else -> error("Unexpected request")
            }
        }

        assertEquals(
            LoopboundUpdateCheck(HEAD, PUBLISHED, LoopboundBuild(PUBLISHED, 7, DIGEST)),
            feed("ahead").check(null, INSTALLED),
        )
        assertEquals(
            LoopboundUpdateCheck(HEAD, PUBLISHED, null),
            feed("behind").check(null, INSTALLED),
        )
        assertEquals(
            PUBLISHED,
            feed("diverged").check(null, INSTALLED, allowVersionSwitch = true).update?.revision,
        )
    }

    @Test
    fun previewAcceptsOnlyThePublishedPackageForTheOpenPullRequestHead() {
        val tag = "bookwave-pr-42-$HEAD"
        val client = github { request ->
            when {
                request.url.pathSegments.last() == "42" ->
                    response(request, """{"state":"open","head":{"sha":"$HEAD"}}""")

                request.url.pathSegments.contains("git") -> response(request, tagRef(HEAD))

                request.url.pathSegments.last() == tag -> response(request, release(tag, prerelease = true))

                else -> error("Unexpected request")
            }
        }
        assertEquals(LoopboundBuild(HEAD, 7, DIGEST, pr = 42), client.check(42, INSTALLED).update)

        val stale = github { request ->
            when (request.url.pathSegments.last()) {
                "42" -> response(request, """{"state":"open","head":{"sha":"$HEAD"}}""")
                tag -> response(request, release("bookwave-pr-42-$PUBLISHED", prerelease = true))
                else -> error("Unexpected request")
            }
        }
        assertEquals(LoopboundUpdateCheck(HEAD, null, null), stale.check(42, INSTALLED))
    }

    @Test
    fun rejectsDraftsAndAssetsWithoutThePublishedDigestOrCanonicalUrl() {
        val tag = "bookwave-pr-42-$HEAD"
        val candidate = JSONObject(release(tag, prerelease = true))
        assertNull(parseLoopboundRelease(candidate, null, HEAD))
        candidate.put("draft", true)
        assertNull(parseLoopboundRelease(candidate, 42, HEAD))
        candidate.put("draft", false)
        val asset = candidate.getJSONArray("assets").getJSONObject(0)
        asset.put("browser_download_url", "https://example.invalid/loopbound-web.zip")
        assertNull(parseLoopboundRelease(candidate, 42, HEAD))
        asset.put("browser_download_url", assetUrl(tag))
        asset.remove("digest")
        assertNull(parseLoopboundRelease(candidate, 42, HEAD))
    }

    @Test
    fun publicDownloadsFollowOnlyTheKnownGitHubAssetRedirect() {
        val tag = "bookwave-main-$HEAD"
        val build = LoopboundBuild(HEAD, 7, DIGEST)
        val client = github { request ->
            when (request.url.host) {
                "github.com" -> {
                    assertEquals(assetUrl(tag), request.url.toString())
                    response(request, "", 302).newBuilder()
                        .header("Location", "https://release-assets.githubusercontent.com/loopbound-web.zip")
                        .build()
                }

                "release-assets.githubusercontent.com" -> response(request, "archive")

                else -> error("Unexpected request")
            }
        }
        client.download(build) {
            assertEquals("archive", it.bufferedReader().use { reader -> reader.readText() })
        }
        val wrongHost = github { request ->
            response(request, "", 302).newBuilder()
                .header("Location", "https://example.invalid/loopbound-web.zip")
                .build()
        }
        assertFailsWith<IOException> { wrongHost.download(build) { error("Unexpected body") } }
    }

    private fun release(tag: String, prerelease: Boolean = false) = """
        {"tag_name":"$tag","draft":false,"prerelease":$prerelease,"author":{"login":"github-actions[bot]"},
         "assets":[{"name":"loopbound-web.zip","state":"uploaded","id":7,"size":300,"digest":"sha256:$DIGEST",
                    "browser_download_url":"${assetUrl(tag)}"}]}
    """.trimIndent()

    private fun tagRef(revision: String): String = """{"object":{"type":"commit","sha":"$revision"}}"""

    private fun assetUrl(tag: String): String =
        "https://github.com/AlexanderWilhelmsenBerg/Loopbound/releases/download/$tag/loopbound-web.zip"

    private fun github(respond: (Request) -> Response): LoopboundGitHub = LoopboundGitHub(
        OkHttpClient.Builder().followRedirects(false).addInterceptor {
            val request = it.request()
            assertNull(request.header("Authorization"))
            assertEquals("GET", request.method)
            respond(request)
        }.build(),
    )

    private fun response(request: Request, body: String, code: Int = 200): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("GitHub fixture")
        .body(body.toResponseBody())
        .build()

    private companion object {
        val HEAD = "a".repeat(40)
        val PUBLISHED = "b".repeat(40)
        val INSTALLED = "c".repeat(40)
        val DIGEST = "d".repeat(64)
    }
}
