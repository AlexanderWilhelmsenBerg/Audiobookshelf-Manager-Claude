package com.example.shelfplayer.systemactions

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.StringRes
import com.example.shelfplayer.R
import com.example.shelfplayer.core.common.dispatcher.Dispatcher
import com.example.shelfplayer.core.common.dispatcher.ShelfDispatcher
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.lock.ProfileLockState
import com.example.shelfplayer.domain.repository.ProfileLockRepository
import com.example.shelfplayer.domain.repository.ProfileRepository
import com.example.shelfplayer.domain.repository.RememberedBookRepository
import com.example.shelfplayer.playback.PlaybackController
import com.example.shelfplayer.playback.PlaybackUiState
import com.example.shelfplayer.systemactions.BookWaveAction.Command
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

/** BW-QS-01. Observe existing playback while the panel is visible. Taps use the shared app-owned action. */
@AndroidEntryPoint
internal class BookWaveTileService : TileService() {
    @Inject lateinit var playback: PlaybackController

    @Inject lateinit var profiles: ProfileRepository

    @Inject lateinit var profileLocks: ProfileLockRepository

    @Inject lateinit var remembered: RememberedBookRepository

    @Inject
    @Dispatcher(ShelfDispatcher.MainImmediate)
    lateinit var mainDispatcher: CoroutineDispatcher

    private val scope by lazy { CoroutineScope(SupervisorJob() + mainDispatcher) }
    private var listening: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        listening?.cancel()
        listening = scope.launch {
            launch { playback.observeExistingSessions() }
            observeModes().collect(::render)
        }
    }

    override fun onStopListening() {
        listening?.cancel()
        listening = null
        super.onStopListening()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) unlockAndRun(::launchAction) else launchAction()
    }

    // TileService's PendingIntent overload starts at API 34. Older Android uses the Intent overload.
    @SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    private fun launchAction() {
        val intent = SystemActionIntents.trusted(this, Command.TogglePlayback)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            startActivityAndCollapse(intent)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeModes() = profiles.observeActiveProfile().map { it?.id }.distinctUntilChanged()
        .flatMapLatest { profileId ->
            if (profileId == null) return@flatMapLatest flowOf(TileMode.Unavailable)
            combine(
                profileLocks.observeLockState(),
                playback.state,
                remembered.observeRememberedBook(profileId),
            ) { lock, nowPlaying, saved ->
                tileMode(profileId, lock, nowPlaying, saved != null)
            }
        }.distinctUntilChanged()

    private fun render(mode: TileMode) {
        val tile = qsTile ?: return
        val action = getString(mode.label)
        tile.state = if (mode == TileMode.Pause) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) getString(R.string.app_name) else action
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.subtitle = action
        tile.contentDescription = getString(R.string.tile_bookwave_action, action)
        tile.updateTile()
    }
}

internal enum class TileMode(@param:StringRes val label: Int) {
    Continue(R.string.system_actions_continue),
    Play(R.string.tile_play),
    Pause(R.string.widget_pause),
    Locked(R.string.tile_locked),
    Unavailable(R.string.widget_no_book),
}

internal fun tileMode(
    profile: ProfileId,
    lock: ProfileLockState,
    playback: PlaybackUiState,
    hasRememberedBook: Boolean,
): TileMode = when {
    lock != ProfileLockState.Unlocked -> TileMode.Locked

    playback.ownerProfileId != profile || playback.bookId == null ->
        if (hasRememberedBook) TileMode.Continue else TileMode.Unavailable

    playback.playWhenReady -> TileMode.Pause

    else -> TileMode.Play
}
