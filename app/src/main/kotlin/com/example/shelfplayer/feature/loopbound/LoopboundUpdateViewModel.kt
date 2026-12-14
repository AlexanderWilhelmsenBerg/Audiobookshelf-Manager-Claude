package com.example.shelfplayer.feature.loopbound

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.shelfplayer.BuildConfig
import com.example.shelfplayer.core.common.dispatcher.Dispatcher
import com.example.shelfplayer.core.common.dispatcher.ShelfDispatcher
import com.example.shelfplayer.core.common.time.AppClock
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
import javax.inject.Inject

@HiltViewModel
internal class LoopboundUpdateViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:Dispatcher(ShelfDispatcher.Io) private val io: CoroutineDispatcher,
    @Dispatcher(ShelfDispatcher.MainImmediate) main: CoroutineDispatcher,
    private val clock: AppClock,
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
    private val mutablePullRequests = MutableStateFlow<LoopboundPullRequestList>(LoopboundPullRequestList.Loading)
    val pullRequests = mutablePullRequests.asStateFlow()
    private var listingPullRequests = false

    init {
        viewModelScope.launch(io) { mutableBackups.value = backupStore.list() }
    }

    fun check(pr: Int?) = launchOperation {
        runInterruptible(io) {
            val source = if (BuildConfig.DEBUG) pr else null
            val installed = context.loopboundBundleVersion(packages.active()).takeIf(LOOPBOUND_REVISION::matches)
            LoopboundUpdateState.Checked(github.check(source, installed, allowVersionSwitch = BuildConfig.DEBUG))
        }
    }

    fun listPullRequests() {
        if (!BuildConfig.DEBUG || listingPullRequests) return
        listingPullRequests = true
        mutablePullRequests.value = LoopboundPullRequestList.Loading
        viewModelScope.launch {
            try {
                val entries = runInterruptible(io, github::openPullRequests)
                mutablePullRequests.value = LoopboundPullRequestList.Loaded(entries)
            } catch (_: IOException) {
                mutablePullRequests.value = LoopboundPullRequestList.Unavailable
            } catch (_: JSONException) {
                mutablePullRequests.value = LoopboundPullRequestList.Unavailable
            } finally {
                listingPullRequests = false
            }
        }
    }

    fun install() {
        val check = (state.value as? LoopboundUpdateState.Checked)?.result ?: return
        val candidate = check.update ?: return
        launchOperation {
            val revision = withContext(io) {
                packages.install(candidate, checkpoint = ::backupBeforeSwitch) { receive ->
                    github.download(candidate, receive)
                }
            }
            LoopboundUpdateState.Installed(revision, check)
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

    private fun launchOperation(operation: suspend () -> LoopboundUpdateState) {
        if (state.value == LoopboundUpdateState.Busy) return
        mutableState.value = LoopboundUpdateState.Busy
        viewModelScope.launch {
            mutableState.value = try {
                operation()
            } catch (_: LoopboundCheckpointFailed) {
                LoopboundUpdateState.CheckpointFailed
            } catch (_: LoopboundRateLimited) {
                LoopboundUpdateState.RateLimited
            } catch (_: IOException) {
                LoopboundUpdateState.Unavailable
            } catch (_: JSONException) {
                LoopboundUpdateState.Unavailable
            }
        }
    }
}

internal sealed interface LoopboundUpdateState {
    data object Idle : LoopboundUpdateState
    data object Busy : LoopboundUpdateState
    data object CheckpointFailed : LoopboundUpdateState
    data object RateLimited : LoopboundUpdateState
    data object Unavailable : LoopboundUpdateState
    data class Checked(val result: LoopboundUpdateCheck) : LoopboundUpdateState
    data class Installed(val revision: String, val result: LoopboundUpdateCheck) : LoopboundUpdateState
}

internal sealed interface LoopboundPullRequestList {
    data object Loading : LoopboundPullRequestList
    data object Unavailable : LoopboundPullRequestList
    data class Loaded(val entries: List<LoopboundPullRequest>) : LoopboundPullRequestList
}
