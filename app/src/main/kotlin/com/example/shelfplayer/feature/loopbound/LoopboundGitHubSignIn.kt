package com.example.shelfplayer.feature.loopbound

import com.example.shelfplayer.core.common.time.AppClock
import com.example.shelfplayer.loopbound.LoopboundDeviceCode
import com.example.shelfplayer.loopbound.LoopboundDevicePoll
import com.example.shelfplayer.loopbound.LoopboundGitHubCredentials
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONException
import java.io.IOException
import java.security.GeneralSecurityException
import kotlin.time.Duration.Companion.seconds

internal sealed interface LoopboundGitHubSignInState {
    data object Busy : LoopboundGitHubSignInState
    data object SignedOut : LoopboundGitHubSignInState
    data object SignedIn : LoopboundGitHubSignInState
    data object Expired : LoopboundGitHubSignInState
    data object Failed : LoopboundGitHubSignInState
    data class Awaiting(val userCode: String) : LoopboundGitHubSignInState
}

internal class LoopboundGitHubSignIn(
    private val credentials: LoopboundGitHubCredentials,
    private val clock: AppClock,
    private val scope: CoroutineScope,
) {
    private val mutableState = MutableStateFlow<LoopboundGitHubSignInState>(LoopboundGitHubSignInState.Busy)
    val state = mutableState.asStateFlow()
    val available: Boolean get() = credentials.available
    private var attempt: Job? = null

    init {
        launch {
            if (available && credentials.hasSession()) {
                LoopboundGitHubSignInState.SignedIn
            } else {
                LoopboundGitHubSignInState.SignedOut
            }
        }
    }

    fun start() {
        if (!available || attempt?.isActive == true || state.value == LoopboundGitHubSignInState.SignedIn) return
        launch {
            val device = credentials.start()
            mutableState.value = LoopboundGitHubSignInState.Awaiting(device.userCode)
            waitForAuthorization(device)
        }
    }

    fun cancel() {
        if (state.value !is LoopboundGitHubSignInState.Awaiting) return
        attempt?.cancel()
        mutableState.value = LoopboundGitHubSignInState.SignedOut
    }

    fun signOut() {
        if (state.value != LoopboundGitHubSignInState.SignedIn) return
        launch {
            credentials.signOut()
            LoopboundGitHubSignInState.SignedOut
        }
    }

    fun requireSignIn() {
        mutableState.value = LoopboundGitHubSignInState.Expired
    }

    private fun launch(action: suspend () -> LoopboundGitHubSignInState) {
        mutableState.value = LoopboundGitHubSignInState.Busy
        attempt = scope.launch {
            mutableState.value = try {
                action()
            } catch (_: IOException) {
                LoopboundGitHubSignInState.Failed
            } catch (_: JSONException) {
                LoopboundGitHubSignInState.Failed
            } catch (_: GeneralSecurityException) {
                LoopboundGitHubSignInState.Failed
            }
        }
    }

    private suspend fun waitForAuthorization(device: LoopboundDeviceCode): LoopboundGitHubSignInState {
        val deadline = clock.elapsed() + device.expiresInSeconds.seconds
        var interval = device.intervalSeconds.seconds
        while (clock.elapsed() < deadline) {
            delay(minOf(interval, deadline - clock.elapsed()))
            val result = if (clock.elapsed() < deadline) credentials.poll(device) else LoopboundDevicePoll.Expired
            when (result) {
                LoopboundDevicePoll.Pending -> Unit

                LoopboundDevicePoll.SlowDown -> interval += 5.seconds

                LoopboundDevicePoll.Expired -> return LoopboundGitHubSignInState.Expired

                LoopboundDevicePoll.Denied -> return LoopboundGitHubSignInState.SignedOut

                is LoopboundDevicePoll.Granted -> {
                    mutableState.value = LoopboundGitHubSignInState.Busy
                    credentials.save(result.session)
                    return LoopboundGitHubSignInState.SignedIn
                }
            }
        }
        return LoopboundGitHubSignInState.Expired
    }
}
