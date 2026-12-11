package com.example.shelfplayer.feature.loopbound

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.shelfplayer.BuildConfig
import com.example.shelfplayer.core.common.dispatcher.Dispatcher
import com.example.shelfplayer.core.common.dispatcher.ShelfDispatcher
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import org.json.JSONException
import java.io.IOException
import javax.inject.Inject

@HiltViewModel
internal class LoopboundUpdateViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:Dispatcher(ShelfDispatcher.Io) private val io: CoroutineDispatcher,
) : ViewModel() {
    private val github = LoopboundGitHub()
    private val packages = LoopboundPackages(context)
    private val mutableState = MutableStateFlow<LoopboundUpdateState>(LoopboundUpdateState.Idle)
    val state = mutableState.asStateFlow()

    fun find(token: String, pr: Int?) = runOperation(token) {
        val source = if (BuildConfig.DEBUG) pr else null
        val downloaded = packages.active()
        val installed = context.loopboundBundleVersion(downloaded).takeIf(LOOPBOUND_REVISION::matches)
        val switchFromPr = BuildConfig.DEBUG && downloaded?.isDownloadedPrBuild() == true
        github.find(token, source, installed, allowMainSwitch = switchFromPr)?.let(LoopboundUpdateState::Ready)
            ?: LoopboundUpdateState.NoBuild(source)
    }

    fun listPullRequests(token: String) {
        if (BuildConfig.DEBUG) runOperation(token) { LoopboundUpdateState.PullRequests(github.openPullRequests(token)) }
    }

    fun requestBuild(token: String, pr: Int) {
        if (!BuildConfig.DEBUG || pr <= 0) return
        runOperation(token) {
            github.requestPrBuild(token, pr)
            LoopboundUpdateState.Requested
        }
    }

    fun install(token: String) {
        val candidate = (state.value as? LoopboundUpdateState.Ready)?.build ?: return
        runOperation(token) {
            val revision = packages.install(candidate) { receive -> github.download(token, candidate, receive) }
            LoopboundUpdateState.Installed(revision)
        }
    }

    fun clearResult() {
        if (state.value != LoopboundUpdateState.Busy) mutableState.value = LoopboundUpdateState.Idle
    }

    private fun runOperation(token: String, operation: () -> LoopboundUpdateState) {
        if (state.value == LoopboundUpdateState.Busy || !validLoopboundToken(token)) return
        mutableState.value = LoopboundUpdateState.Busy
        viewModelScope.launch {
            mutableState.value = try {
                runInterruptible(io, operation)
            } catch (_: LoopboundAccessDenied) {
                LoopboundUpdateState.AccessDenied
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
    data object Requested : LoopboundUpdateState
    data object AccessDenied : LoopboundUpdateState
    data object Unavailable : LoopboundUpdateState
    data class Ready(val build: LoopboundBuild) : LoopboundUpdateState
    data class NoBuild(val pr: Int?) : LoopboundUpdateState
    data class Installed(val revision: String) : LoopboundUpdateState
    data class PullRequests(val entries: List<LoopboundPullRequest>) : LoopboundUpdateState
}
