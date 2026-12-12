package com.example.shelfplayer.feature.loopbound

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.shelfplayer.BuildConfig
import com.example.shelfplayer.core.common.dispatcher.Dispatcher
import com.example.shelfplayer.core.common.dispatcher.ShelfDispatcher
import com.example.shelfplayer.core.common.time.AppClock
import com.example.shelfplayer.loopbound.LoopboundGitHubCredentials
import com.example.shelfplayer.loopbound.LoopboundGitHubReauthorization
import com.example.shelfplayer.loopbound.validLoopboundToken
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.json.JSONException
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import javax.inject.Inject

@HiltViewModel
internal class LoopboundUpdateViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:Dispatcher(ShelfDispatcher.Io) private val io: CoroutineDispatcher,
    @Dispatcher(ShelfDispatcher.MainImmediate) main: CoroutineDispatcher,
    private val clock: AppClock,
    private val credentials: LoopboundGitHubCredentials,
) : ViewModel() {
    private val github = LoopboundGitHub()
    private val packages = LoopboundPackages(context)
    private val checkpoint = LoopboundSaveCheckpoint(context, main)
    private val backupStore = LoopboundSaveBackups(context)
    private val mutableBackups = MutableStateFlow<List<LoopboundSaveBackup>>(emptyList())
    val backups = mutableBackups.asStateFlow()
    private val mutableExportResult = MutableStateFlow<Boolean?>(null)
    val exportResult = mutableExportResult.asStateFlow()
    private val mutableState = MutableStateFlow<LoopboundUpdateState>(LoopboundUpdateState.Idle)
    val state = mutableState.asStateFlow()
    val signIn = LoopboundGitHubSignIn(credentials, clock, viewModelScope)

    init {
        viewModelScope.launch(io) { mutableBackups.value = backupStore.list() }
    }

    fun find(token: String, pr: Int?) = runOperation(token) { access ->
        val source = if (BuildConfig.DEBUG) pr else null
        val downloaded = packages.active()
        val installed = context.loopboundBundleVersion(downloaded).takeIf(LOOPBOUND_REVISION::matches)
        val switchFromPr = BuildConfig.DEBUG && downloaded?.isDownloadedPrBuild() == true
        github.find(access, source, installed, allowMainSwitch = switchFromPr)?.let(LoopboundUpdateState::Ready)
            ?: LoopboundUpdateState.NoBuild(source)
    }

    fun listPullRequests(token: String) {
        if (BuildConfig.DEBUG) runOperation(token) { LoopboundUpdateState.PullRequests(github.openPullRequests(it)) }
    }

    fun requestBuild(token: String, pr: Int) {
        if (!BuildConfig.DEBUG || pr <= 0 || !validLoopboundToken(token)) return
        runOperation(token) {
            github.requestPrBuild(it, pr)
            LoopboundUpdateState.Requested
        }
    }

    fun install(token: String) {
        val candidate = (state.value as? LoopboundUpdateState.Ready)?.build ?: return
        launchOperation(token) { access ->
            val revision = withContext(io) {
                packages.install(candidate, checkpoint = ::backupBeforeSwitch) { receive ->
                    github.download(access, candidate, receive)
                }
            }
            LoopboundUpdateState.Installed(revision)
        }
    }

    private suspend fun backupBeforeSwitch(source: File?) {
        try {
            val raw = checkpoint.read() ?: return
            backupStore.save(raw, context.loopboundBundleVersion(source), clock.now().toEpochMilli())
            mutableBackups.value = backupStore.list()
        } catch (error: IOException) {
            throw LoopboundCheckpointFailed(error)
        } catch (error: JSONException) {
            throw LoopboundCheckpointFailed(error)
        }
    }

    fun exportBackup(id: String, destination: Uri) {
        mutableExportResult.value = null
        viewModelScope.launch(io) {
            mutableExportResult.value = try {
                val output = context.contentResolver.openOutputStream(destination) ?: throw IOException()
                output.use { backupStore.export(id, it) }
                true
            } catch (_: IOException) {
                false
            } catch (_: SecurityException) {
                false
            }
        }
    }

    fun clearResult() {
        if (state.value != LoopboundUpdateState.Busy) mutableState.value = LoopboundUpdateState.Idle
    }

    private fun runOperation(token: String, operation: (String) -> LoopboundUpdateState) =
        launchOperation(token) { access -> runInterruptible(io) { operation(access) } }

    private fun launchOperation(token: String, operation: suspend (String) -> LoopboundUpdateState) {
        if (state.value == LoopboundUpdateState.Busy) return
        val signedIn = token.isEmpty() && signIn.state.value == LoopboundGitHubSignInState.SignedIn
        if (!signedIn && !validLoopboundToken(token)) return
        mutableState.value = LoopboundUpdateState.Busy
        viewModelScope.launch {
            mutableState.value = try {
                operation(if (signedIn) credentials.accessToken() else token)
            } catch (_: LoopboundGitHubReauthorization) {
                signIn.requireSignIn()
                LoopboundUpdateState.Idle
            } catch (_: LoopboundCheckpointFailed) {
                LoopboundUpdateState.CheckpointFailed
            } catch (_: LoopboundAccessDenied) {
                LoopboundUpdateState.AccessDenied
            } catch (_: IOException) {
                LoopboundUpdateState.Unavailable
            } catch (_: JSONException) {
                LoopboundUpdateState.Unavailable
            } catch (_: GeneralSecurityException) {
                LoopboundUpdateState.Unavailable
            }
        }
    }
}

internal sealed interface LoopboundUpdateState {
    data object Idle : LoopboundUpdateState
    data object Busy : LoopboundUpdateState
    data object Requested : LoopboundUpdateState
    data object CheckpointFailed : LoopboundUpdateState
    data object AccessDenied : LoopboundUpdateState
    data object Unavailable : LoopboundUpdateState
    data class Ready(val build: LoopboundBuild) : LoopboundUpdateState
    data class NoBuild(val pr: Int?) : LoopboundUpdateState
    data class Installed(val revision: String) : LoopboundUpdateState
    data class PullRequests(val entries: List<LoopboundPullRequest>) : LoopboundUpdateState
}
