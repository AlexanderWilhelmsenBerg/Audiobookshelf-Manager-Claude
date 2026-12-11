package com.example.shelfplayer.updates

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
import kotlinx.coroutines.withContext
import org.json.JSONException
import java.io.File
import java.io.IOException
import javax.inject.Inject

@HiltViewModel
internal class AppUpdateViewModel @Inject constructor(
    @ApplicationContext context: Context,
    @param:Dispatcher(ShelfDispatcher.Io) private val io: CoroutineDispatcher,
    clock: AppClock,
) : ViewModel() {
    private val client = githubUpdateClient()
    private val feed = GitHubUpdateFeed(client)
    private val installer = UpdateApkInstaller(context, client, clock)
    private val channel = if (BuildConfig.DEBUG) UpdateChannel.Debug else UpdateChannel.Release
    private val mutableState = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state = mutableState.asStateFlow()
    private val mutableLoopbound = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val loopbound = mutableLoopbound.asStateFlow()

    fun check() {
        if (state.value == UpdateState.Checking || state.value == UpdateState.Downloading) return
        mutableState.value = UpdateState.Checking
        viewModelScope.launch {
            mutableState.value = try {
                val update = withContext(io) { feed.newerThan(channel, BuildConfig.VERSION_CODE.toLong()) }
                if (update == null) UpdateState.Current else UpdateState.Available(update)
            } catch (_: IOException) {
                UpdateState.Unavailable
            } catch (_: JSONException) {
                UpdateState.Unavailable
            }
        }
    }

    fun download() {
        val update = (state.value as? UpdateState.Available)?.update ?: return
        mutableState.value = UpdateState.Downloading
        viewModelScope.launch {
            mutableState.value = try {
                UpdateState.Ready(withContext(io) { installer.download(update) })
            } catch (_: InvalidUpdate) {
                UpdateState.Invalid
            } catch (_: IOException) {
                UpdateState.Unavailable
            }
        }
    }

    fun prepareLoopbound(uri: Uri) {
        if (mutableLoopbound.value == UpdateState.Checking) return
        mutableLoopbound.value = UpdateState.Checking
        viewModelScope.launch {
            mutableLoopbound.value = try {
                UpdateState.Ready(withContext(io) { installer.prepareLoopboundApk(uri) })
            } catch (_: IOException) {
                UpdateState.Invalid
            } catch (_: SecurityException) {
                UpdateState.Unavailable
            }
        }
    }

    fun loopboundInstallUnavailable() {
        mutableLoopbound.value = UpdateState.Unavailable
    }

    fun installIntent(file: File) = installer.installIntent(file)

    fun installUnavailable() {
        mutableState.value = UpdateState.Unavailable
    }
}

internal sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object Current : UpdateState
    data object Downloading : UpdateState
    data object Unavailable : UpdateState
    data object Invalid : UpdateState
    data class Available(val update: PublishedUpdate) : UpdateState
    data class Ready(val apk: File) : UpdateState
}
