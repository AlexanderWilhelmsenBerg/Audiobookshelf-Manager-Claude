package com.example.shelfplayer.loopbound

import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LoopboundGitHubDeviceAuthTest {
    @Test
    fun startsOnGitHubAndRequestsExpiringAuthorization() {
        val auth = auth { path, form ->
            assertEquals("/login/device/code", path)
            assertEquals(mapOf("client_id" to CLIENT_ID, "scope" to "offline_access"), form)
            DEVICE_RESPONSE
        }

        val code = auth.start()
        assertEquals("ABCD-1234", code.userCode)
        assertEquals(5, code.intervalSeconds)
        assertEquals(900, code.expiresInSeconds)
    }

    @Test
    fun rejectsVerificationUrlsOutsideTheGitHubDevicePage() {
        val auth = auth { _, _ -> DEVICE_RESPONSE.replace("github.com", "example.invalid") }
        assertFailsWith<IOException> { auth.start() }
    }

    @Test
    fun distinguishesPendingSlowDownAndExpiredAuthorization() {
        val replies = ArrayDeque(listOf("authorization_pending", "slow_down", "expired_token"))
        val auth = auth { path, form ->
            if (path == "/login/device/code") {
                DEVICE_RESPONSE
            } else {
                assertEquals("/login/oauth/access_token", path)
                assertEquals("urn:ietf:params:oauth:grant-type:device_code", form["grant_type"])
                assertEquals("device-fixture", form["device_code"])
                assertNull(form["client_secret"])
                """{"error":"${replies.removeFirst()}"}"""
            }
        }
        val code = auth.start()
        assertEquals(LoopboundDevicePoll.Pending, auth.poll(code, NOW))
        assertEquals(LoopboundDevicePoll.SlowDown, auth.poll(code, NOW))
        assertEquals(LoopboundDevicePoll.Expired, auth.poll(code, NOW))
    }

    @Test
    fun acceptsOnlyExpiringSessionsAndRefreshesWithoutAnAppSecret() {
        val auth = auth { path, form ->
            assertEquals("/login/oauth/access_token", path)
            assertEquals(
                mapOf("client_id" to CLIENT_ID, "grant_type" to "refresh_token", "refresh_token" to "ghr_fixture"),
                form,
            )
            SESSION_RESPONSE
        }
        val rotated = auth.refresh("ghr_fixture", NOW)
        assertEquals("ghu_rotated", rotated.access)
        assertEquals("ghr_rotated", rotated.refresh)
        assertEquals(NOW.plusSeconds(28_800), rotated.accessExpiresAt)
        assertEquals(NOW.plusSeconds(15_897_600), rotated.refreshExpiresAt)
        val missingExpiry = auth { _, _ -> SESSION_RESPONSE.replace("\"expires_in\":28800,", "") }
        assertFailsWith<IOException> { missingExpiry.refresh("ghr_fixture", NOW) }
    }

    @Test
    fun successfulDevicePollingParsesTheSession() {
        val auth = auth { path, _ -> if (path.endsWith("/device/code")) DEVICE_RESPONSE else SESSION_RESPONSE }
        val granted = assertIs<LoopboundDevicePoll.Granted>(auth.poll(auth.start(), NOW))
        assertEquals("ghu_rotated", granted.session.access)
    }

    private fun auth(respond: (String, Map<String, String>) -> String): LoopboundGitHubDeviceAuth =
        LoopboundGitHubDeviceAuth(
            CLIENT_ID,
            OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                assertEquals("github.com", request.url.host)
                assertEquals("https", request.url.scheme)
                assertEquals("POST", request.method)
                val form = assertIs<FormBody>(request.body)
                val fields = (0 until form.size).associate { form.name(it) to form.value(it) }
                response(request, respond(request.url.encodedPath, fields))
            }.build(),
        )

    private fun response(request: Request, body: String): Response = Response.Builder()
        .request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
        .body(body.toResponseBody()).build()

    private companion object {
        const val CLIENT_ID = "public-client-fixture"
        val NOW: Instant = Instant.parse("2026-12-12T20:00:00Z")
        val DEVICE_RESPONSE = """
            {
              "device_code":"device-fixture",
              "user_code":"ABCD-1234",
              "verification_uri":"https://github.com/login/device",
              "expires_in":900,
              "interval":5
            }
        """.trimIndent()
        val SESSION_RESPONSE = """
            {
              "access_token":"ghu_rotated",
              "expires_in":28800,
              "refresh_token":"ghr_rotated",
              "refresh_token_expires_in":15897600,
              "token_type":"bearer"
            }
        """.trimIndent()
    }
}
