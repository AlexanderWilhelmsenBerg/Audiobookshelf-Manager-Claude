package com.example.shelfplayer.feature.tvpairing

import com.example.shelfplayer.core.model.AppError
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.ServerCandidate
import com.example.shelfplayer.core.model.asFailure
import com.example.shelfplayer.core.model.auth.SessionStatus
import com.example.shelfplayer.core.model.flatMap
import com.example.shelfplayer.data.auth.TvPairingSessionIssuer
import com.example.shelfplayer.domain.repository.AuthRepository
import com.example.shelfplayer.domain.repository.CapabilityRepository
import com.example.shelfplayer.domain.usecase.SignedInProfileActivation
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/** Connects the two local screens to the normal profile and credential owners. */
internal class TvPairingCoordinator @Inject constructor(
    private val sessions: TvPairingSessionIssuer,
    private val auth: AuthRepository,
    private val activation: SignedInProfileActivation,
    private val capabilities: CapabilityRepository,
    private val transport: TvPairingTransport,
) {
    suspend fun probeServer(serverUrl: String): AppResult<ServerCandidate> = sessions.probeServer(serverUrl)

    suspend fun send(qrValue: String, serverUrl: String, username: String, password: String): AppResult<Unit> {
        if (readTvPairingCode(qrValue) == null) {
            return AppError.Validation(summary = "Scan the QR code on the BookWave TV screen.").asFailure()
        }
        return sessions.issue(serverUrl, username, password) { address, token, onTransferStarted ->
            transport.send(qrValue, address, token, onTransferStarted)
        }
    }

    suspend fun listen(onReady: suspend (TvPairingOffer) -> Unit): AppResult<Unit> =
        transport.listen(onReady) { address, token ->
            auth.importTvPairingSession(address, token).flatMap { profile ->
                activation.activateAfterSignIn(profile.id).flatMap { status ->
                    if (status == SessionStatus.Active) {
                        // Capability discovery is best-effort after sign-in, with a bound for the phone's reply.
                        withTimeoutOrNull(HANDSHAKE_TIMEOUT_MILLIS) { capabilities.handshake(profile.id) }
                        AppResult.Success(Unit)
                    } else {
                        AppError.Authentication(summary = "The TV could not open the new session.").asFailure()
                    }
                }
            }
        }

    private companion object {
        const val HANDSHAKE_TIMEOUT_MILLIS = 3_000L
    }
}
