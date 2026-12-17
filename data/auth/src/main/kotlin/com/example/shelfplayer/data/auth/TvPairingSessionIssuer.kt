package com.example.shelfplayer.data.auth

import com.example.shelfplayer.core.model.AppError
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.ServerCandidate
import com.example.shelfplayer.core.model.ServerVersion
import com.example.shelfplayer.core.model.asFailure
import com.example.shelfplayer.core.model.auth.AuthToken
import com.example.shelfplayer.core.model.flatMap
import com.example.shelfplayer.core.network.gateway.AudiobookshelfGateway
import com.example.shelfplayer.domain.repository.AuthRepository
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/** Issues a renewable Audiobookshelf session for the TV while leaving the phone profile untouched. */
class TvPairingSessionIssuer @Inject constructor(
    private val gateway: AudiobookshelfGateway,
    private val auth: AuthRepository,
) {
    suspend fun probeServer(serverUrl: String): AppResult<ServerCandidate> =
        auth.probeServer(serverUrl).flatMap(::validateTvPairingServer)

    suspend fun issue(
        serverUrl: String,
        username: String,
        password: String,
        deliver: suspend (String, AuthToken, () -> Unit) -> AppResult<Unit>,
    ): AppResult<Unit> = probeServer(serverUrl).flatMap { candidate ->
        gateway.auth.signIn(candidate.serverUrl, username, password).flatMap { session ->
            val refresh = session.refreshToken
            if (refresh == null) unrenewableTvPairingSession() else transfer(candidate.serverUrl, refresh, deliver)
        }
    }

    private suspend fun transfer(
        serverUrl: String,
        refreshToken: AuthToken,
        deliver: suspend (String, AuthToken, () -> Unit) -> AppResult<Unit>,
    ): AppResult<Unit> {
        var transferStarted = false
        return try {
            deliver(serverUrl, refreshToken) { transferStarted = true }
        } finally {
            // After sending any bytes, the TV may have exchanged the credential even if its reply was lost.
            if (!transferStarted) {
                withContext(NonCancellable) {
                    withTimeoutOrNull(REVOKE_TIMEOUT_MS) { gateway.auth.revokePairingSession(serverUrl, refreshToken) }
                }
            }
        }
    }

    private companion object {
        const val REVOKE_TIMEOUT_MS = 5_000L
    }
}

// Audiobookshelf 2.35.1 fixed duplicate refresh tokens for independent sessions.
private val minimumPairingVersion = ServerVersion(2, 35, 1)

internal fun validateTvPairingServer(candidate: ServerCandidate): AppResult<ServerCandidate> {
    val version = ServerVersion.parse(candidate.probe.serverVersion)
    return when {
        candidate.isCleartext -> AppError.Security(summary = "TV pairing requires an HTTPS server address.").asFailure()

        version == null || version < minimumPairingVersion -> AppError.ApiCompatibility(
            summary = "TV pairing requires Audiobookshelf $minimumPairingVersion or newer.",
        ).asFailure()

        else -> AppResult.Success(candidate)
    }
}

internal fun <T> unrenewableTvPairingSession(): AppResult<T> =
    AppError.ApiCompatibility(summary = "The server did not issue a renewable TV session.").asFailure()
