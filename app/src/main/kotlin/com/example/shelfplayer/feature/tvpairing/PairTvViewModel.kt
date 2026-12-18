package com.example.shelfplayer.feature.tvpairing

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.shelfplayer.R
import com.example.shelfplayer.core.model.AppError
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.ServerCandidate
import com.example.shelfplayer.domain.lock.ProfileActivationGuard
import com.example.shelfplayer.domain.lock.ProfileLockGuard
import com.example.shelfplayer.domain.repository.ProfileRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** AUTH-001/002 — setup issues a separate TV session. The password travels directly from the form to send. */
@HiltViewModel
internal class PairTvViewModel @Inject constructor(
    profiles: ProfileRepository,
    private val coordinator: TvPairingCoordinator,
    private val profileAccess: ProfileActivationGuard,
    private val activeProfileLock: ProfileLockGuard,
) : ViewModel() {
    private val state = MutableStateFlow(PairTvState())
    val uiState = state.asStateFlow()

    private var pairingQr: String? = null

    val savedServers = combine(
        profiles.observeServers(),
        profiles.observeProfiles(),
        profiles.observeActiveProfile(),
    ) { servers, accounts, active ->
        val accountsByServer = accounts.filterNot { it.isFixture }.groupBy { it.serverId }
        servers.filterNot { it.isFixture }.map { server ->
            val savedAccounts = accountsByServer[server.id].orEmpty().map { account ->
                PairTvSavedAccount(account.id, server.baseUrl, account.username, account.id == active?.id)
            }
            PairTvSavedServer(server.baseUrl, savedAccounts)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), emptyList())

    fun startScan(): Boolean {
        val current = state.value
        if (current.step != PairTvStep.Scan || current.isBusy) return false
        state.value = current.copy(isBusy = true, message = null)
        return true
    }

    fun onScanned(raw: String?) {
        if (!isScanning()) return
        acceptOffer(raw)
    }

    fun openLink(offer: String) {
        if (state.value.step == PairTvStep.Scan && !state.value.isBusy) acceptOffer(offer)
    }

    private fun acceptOffer(raw: String?) {
        val code = raw?.let(::readTvPairingCode)
        if (code == null) {
            state.value = PairTvState(message = PairTvMessage.InvalidQr)
        } else {
            pairingQr = raw
            state.value = PairTvState(step = PairTvStep.Confirm, code = code)
        }
    }

    fun onScanClosed(message: PairTvMessage? = null) {
        if (isScanning()) state.value = PairTvState(message = message)
    }

    private fun isScanning() = state.value.step == PairTvStep.Scan && state.value.isBusy

    fun confirmCode() = state.update {
        if (it.step == PairTvStep.Confirm) it.copy(step = PairTvStep.Server, code = null) else it
    }

    fun reset() {
        if (state.value.isBusy) return
        pairingQr = null
        state.value = PairTvState()
    }

    fun changeAddress(address: String) = state.update {
        if (it.step == PairTvStep.Server && !it.isBusy) it.copy(address = address, message = null) else it
    }

    fun checkAddress(address: String = state.value.address) {
        checkAddress(address) { acceptServer(it) }
    }

    fun useSavedAccount(account: PairTvSavedAccount, lookup: suspend (String, String) -> String?) {
        checkAddress(account.address) { candidate ->
            lookupPassword(candidate, account.username, account.id, lookup)
        }
    }

    fun useSavedPassword(lookup: suspend (String, String) -> String?) {
        val current = state.value
        val candidate = current.candidate ?: return
        if (current.step != PairTvStep.SignIn || current.isBusy || current.username.isBlank()) return
        val username = current.username.trim()
        val profileId = savedServers.value.firstOrNull { it.address == candidate.serverUrl }?.accounts
            ?.firstOrNull { it.username.equals(username, ignoreCase = true) }?.id
        state.value = current.copy(isBusy = true, message = null)
        viewModelScope.launch { lookupPassword(candidate, username, profileId, lookup) }
    }

    private suspend fun lookupPassword(
        candidate: ServerCandidate,
        username: String,
        profileId: ProfileId?,
        lookup: suspend (String, String) -> String?,
    ) {
        if (!mayUseAccount(profileId)) {
            showLockedAccount()
            return
        }
        val password = lookup(candidate.serverUrl, username)
        if (mayUseAccount(profileId)) {
            useAccountCredential(candidate, username, password)
        } else {
            showLockedAccount()
        }
    }

    private suspend fun mayUseAccount(profileId: ProfileId?): Boolean =
        !activeProfileLock.isActiveProfileLocked() && (profileId == null || profileAccess.mayActivate(profileId))

    private fun showLockedAccount() = state.update { it.copy(isBusy = false, message = PairTvMessage.ProfileLocked) }

    private suspend fun useAccountCredential(candidate: ServerCandidate, username: String, password: String?) {
        if (password.isNullOrEmpty()) {
            acceptServer(candidate, username, PairTvMessage.PasswordNeeded)
            return
        }
        acceptServer(candidate, username, isBusy = true)
        sendConfirmed(password)
    }

    private fun checkAddress(address: String, onServer: suspend (ServerCandidate) -> Unit) {
        val current = state.value
        if (current.step != PairTvStep.Server || current.isBusy || address.isBlank()) return
        state.value = current.copy(address = address, isBusy = true, message = null)
        viewModelScope.launch {
            when (val result = coordinator.probeServer(address.trim())) {
                is AppResult.Failure -> state.update { it.copy(isBusy = false, message = addressError(result.error)) }
                is AppResult.Success -> onServer(result.value)
            }
        }
    }

    private fun addressError(error: AppError): PairTvMessage = when (error) {
        is AppError.Security -> PairTvMessage.SecureAddressRequired

        is AppError.ApiCompatibility -> PairTvMessage.CompatibleServerRequired

        is AppError.Network, is AppError.Timeout -> PairTvMessage.AddressUnavailable

        is AppError.Authentication, is AppError.Authorization, is AppError.Validation,
        is AppError.Server, is AppError.Storage, is AppError.Download, is AppError.Playback,
        is AppError.Conflict, is AppError.Canceled, is AppError.Unknown,
        -> PairTvMessage.InvalidAddress
    }

    private fun acceptServer(
        candidate: ServerCandidate,
        username: String? = null,
        message: PairTvMessage? = null,
        isBusy: Boolean = false,
    ) {
        val known = savedServers.value.firstOrNull { it.address == candidate.serverUrl }
        state.update {
            it.copy(
                step = PairTvStep.SignIn,
                address = candidate.serverUrl,
                username = username ?: known?.accounts?.singleOrNull()?.username.orEmpty(),
                candidate = candidate,
                isBusy = isBusy,
                message = message,
            )
        }
    }

    fun changeServer() = state.update {
        if (it.step == PairTvStep.SignIn && !it.isBusy) {
            it.copy(step = PairTvStep.Server, candidate = null, username = "", message = null)
        } else {
            it
        }
    }

    fun changeUsername(username: String) = state.update {
        if (it.step == PairTvStep.SignIn && !it.isBusy) it.copy(username = username, message = null) else it
    }

    fun pair(password: String, save: (suspend (String, String, String) -> Unit)? = null) {
        val current = state.value
        if (current.step != PairTvStep.SignIn || current.isBusy) return
        if (current.username.isBlank() || password.isEmpty()) return
        state.value = current.copy(isBusy = true, message = null)
        viewModelScope.launch { sendConfirmed(password, save) }
    }

    private suspend fun sendConfirmed(password: String, save: (suspend (String, String, String) -> Unit)? = null) {
        val current = state.value
        val qr = checkNotNull(pairingQr)
        val address = checkNotNull(current.candidate).serverUrl
        val username = current.username.trim()
        if (activeProfileLock.isActiveProfileLocked()) {
            showLockedAccount()
            return
        }
        when (val result = coordinator.send(qr, address, username, password)) {
            is AppResult.Success -> {
                save?.invoke(address, username, password)
                finishPairing(PairTvState(step = PairTvStep.Complete))
            }

            is AppResult.Failure -> handlePairingFailure(result.error)
        }
    }

    private fun handlePairingFailure(error: AppError) {
        when (error) {
            is AppError.Authentication -> state.update {
                it.copy(isBusy = false, message = PairTvMessage.Authentication)
            }

            is AppError.Network, is AppError.Timeout ->
                finishPairing(PairTvState(message = PairTvMessage.ConnectionLost))

            is AppError.Authorization, is AppError.Validation, is AppError.Server,
            is AppError.ApiCompatibility, is AppError.Storage, is AppError.Download, is AppError.Playback,
            is AppError.Security, is AppError.Conflict, is AppError.Canceled, is AppError.Unknown,
            -> finishPairing(PairTvState(message = PairTvMessage.Restart))
        }
    }

    private fun finishPairing(finalState: PairTvState) {
        pairingQr = null
        state.value = finalState
    }
}

internal enum class PairTvStep { Scan, Confirm, Server, SignIn, Complete }

internal data class PairTvState(
    val step: PairTvStep = PairTvStep.Scan,
    val code: String? = null,
    val address: String = "",
    val candidate: ServerCandidate? = null,
    val username: String = "",
    val isBusy: Boolean = false,
    val message: PairTvMessage? = null,
)

internal data class PairTvSavedServer(val address: String, val accounts: List<PairTvSavedAccount>)

internal data class PairTvSavedAccount(
    val id: ProfileId,
    val address: String,
    val username: String,
    val isActive: Boolean,
)

internal enum class PairTvMessage(@param:StringRes val label: Int) {
    ScannerUnavailable(R.string.pair_tv_scanner_unavailable),
    InvalidQr(R.string.pair_tv_invalid_qr),
    SecureAddressRequired(R.string.pair_tv_https_required),
    CompatibleServerRequired(R.string.pair_tv_compatible_server_required),
    AddressUnavailable(R.string.pair_tv_address_unavailable),
    InvalidAddress(R.string.pair_tv_invalid_address),
    Authentication(R.string.pair_tv_credentials_rejected),
    PasswordNeeded(R.string.pair_tv_password_needed),
    ProfileLocked(R.string.pair_tv_profile_locked),
    ConnectionLost(R.string.pair_tv_connection_lost),
    Restart(R.string.pair_tv_restart),
}
