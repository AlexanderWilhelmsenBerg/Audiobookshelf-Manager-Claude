package com.example.shelfplayer.loopbound

import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import java.util.concurrent.TimeUnit

internal const val GITHUB_DEVICE_PAGE = "https://github.com/login/device"

// The public identifier for the GitHub App installed on Loopbound.
internal const val LOOPBOUND_GITHUB_APP_CLIENT_ID = ""

internal class LoopboundDeviceCode(
    val userCode: String,
    val deviceCode: String,
    val intervalSeconds: Int,
    val expiresInSeconds: Int,
)

internal class LoopboundGitHubSession(
    val access: String,
    val refresh: String,
    val accessExpiresAt: Instant,
    val refreshExpiresAt: Instant,
)

internal sealed interface LoopboundDevicePoll {
    data object Pending : LoopboundDevicePoll
    data object SlowDown : LoopboundDevicePoll
    data object Expired : LoopboundDevicePoll
    data object Denied : LoopboundDevicePoll
    class Granted(val session: LoopboundGitHubSession) : LoopboundDevicePoll
}

internal class LoopboundGitHubReauthorization : IOException()

internal class LoopboundGitHubDeviceAuth(
    private val clientId: String,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build(),
) {
    fun start(): LoopboundDeviceCode {
        val body = post("device/code", "scope" to "offline_access")
        val userCode = body.optString("user_code")
        val deviceCode = body.optString("device_code")
        val interval = body.optInt("interval")
        val expires = body.optInt("expires_in")
        val validCode = USER_CODE.matches(userCode) && validLoopboundToken(deviceCode)
        val validTiming = interval in 1..MAX_DEVICE_SECONDS && expires in 1..MAX_DEVICE_SECONDS
        if (body.optString("verification_uri") != GITHUB_DEVICE_PAGE || !validCode || !validTiming) {
            throw IOException("Invalid GitHub device authorization")
        }
        return LoopboundDeviceCode(userCode, deviceCode, interval, expires)
    }

    fun poll(code: LoopboundDeviceCode, now: Instant): LoopboundDevicePoll {
        val body = post(
            "oauth/access_token",
            "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
            "device_code" to code.deviceCode,
        )
        return when (body.optString("error")) {
            "" -> LoopboundDevicePoll.Granted(session(body, now))
            "authorization_pending" -> LoopboundDevicePoll.Pending
            "slow_down" -> LoopboundDevicePoll.SlowDown
            "expired_token" -> LoopboundDevicePoll.Expired
            "access_denied" -> LoopboundDevicePoll.Denied
            else -> throw IOException("GitHub device authorization failed")
        }
    }

    fun refresh(refresh: String, now: Instant): LoopboundGitHubSession {
        val body = post("oauth/access_token", "grant_type" to "refresh_token", "refresh_token" to refresh)
        return when (body.optString("error")) {
            "" -> session(body, now)
            "bad_refresh_token", "expired_token", "invalid_grant" -> throw LoopboundGitHubReauthorization()
            else -> throw IOException("GitHub authorization renewal failed")
        }
    }

    private fun post(path: String, vararg fields: Pair<String, String>): JSONObject {
        val form = FormBody.Builder().add("client_id", clientId)
        fields.forEach { (name, value) -> form.add(name, value) }
        val request = Request.Builder().url("https://github.com/login/$path")
            .header("Accept", "application/json")
            .post(form.build())
            .build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("GitHub authorization endpoint unavailable")
            JSONObject(response.peekBody(MAX_RESPONSE_BYTES).string())
        }
    }

    private fun session(body: JSONObject, now: Instant): LoopboundGitHubSession {
        val access = body.optString("access_token")
        val refresh = body.optString("refresh_token")
        val expires = body.optLong("expires_in")
        val refreshExpires = body.optLong("refresh_token_expires_in")
        val validTiming = expires in 1..MAX_ACCESS_SECONDS && refreshExpires in 1..MAX_REFRESH_SECONDS
        if (!body.optString("token_type").equals("bearer", ignoreCase = true) ||
            !validGitHubSessionTokens(access, refresh) || !validTiming
        ) {
            throw IOException("Invalid expiring GitHub authorization")
        }
        return LoopboundGitHubSession(access, refresh, now.plusSeconds(expires), now.plusSeconds(refreshExpires))
    }

    private companion object {
        val USER_CODE = Regex("[A-Z0-9]{4}-[A-Z0-9]{4}")
        const val MAX_DEVICE_SECONDS = 900
        const val MAX_ACCESS_SECONDS = 28_800L
        const val MAX_REFRESH_SECONDS = 15_897_600L
        const val MAX_RESPONSE_BYTES = 16_384L
        const val REQUEST_TIMEOUT_SECONDS = 20L
    }
}

internal fun validGitHubSessionTokens(access: String, refresh: String): Boolean =
    access.startsWith("ghu_") && refresh.startsWith("ghr_") &&
        validLoopboundToken(access) && validLoopboundToken(refresh)

internal fun validLoopboundToken(token: String): Boolean = token.isNotEmpty() && token.all { it in '!'..'~' }
