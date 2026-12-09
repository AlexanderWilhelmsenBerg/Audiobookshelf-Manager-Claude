package com.example.shelfplayer.systemactions

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.StringRes
import com.example.shelfplayer.R
import com.example.shelfplayer.core.common.dispatcher.Dispatcher
import com.example.shelfplayer.core.common.dispatcher.ShelfDispatcher
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.lock.ProfileLockState
import com.example.shelfplayer.domain.repository.LibraryRepository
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
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import javax.inject.Inject

/** BW-QS-01. Observe existing playback while the panel is visible. Taps use the shared app-owned action. */
@AndroidEntryPoint
internal class BookWaveTileService : TileService() {
    @Inject lateinit var playback: PlaybackController

    @Inject lateinit var profiles: ProfileRepository

    @Inject lateinit var profileLocks: ProfileLockRepository

    @Inject lateinit var remembered: RememberedBookRepository

    @Inject lateinit var library: LibraryRepository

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
            observeTile().collect(::render)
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
    private fun observeTile() = profiles.observeActiveProfile().map { it?.id }.distinctUntilChanged()
        .flatMapLatest { profileId ->
            if (profileId == null) return@flatMapLatest flowOf(TileState(TileMode.Unavailable))
            combine(
                profileLocks.observeLockState(),
                profileLocks.observeProtectedProfiles(),
                playback.state,
                observeRememberedBook(profileId),
            ) { lock, protected, nowPlaying, saved ->
                tileState(profileId, lock, profileId in protected, nowPlaying, saved)
            }
        }.distinctUntilChanged()

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeRememberedBook(profile: ProfileId) =
        remembered.observeRememberedBook(profile).flatMapLatest { id ->
            if (id == null) return@flatMapLatest flowOf(null)
            library.observeBook(profile, id)
                .map { RememberedTileBook(id, it?.storedSystemProgress()?.percent) }
                .onStart { emit(RememberedTileBook(id, null)) }
        }

    private fun render(state: TileState) {
        val tile = qsTile ?: return
        val action = getString(state.mode.label)
        val progress = state.percent?.takeUnless { isLocked }?.let { getString(R.string.shelf_progress_percent, it) }
        val subtitle = if (progress == null) action else getString(R.string.tile_action_progress, action, progress)
        val icon = when (state.mode) {
            TileMode.Play -> R.drawable.ic_widget_play
            TileMode.Pause -> R.drawable.ic_widget_pause
            TileMode.Locked, TileMode.Unavailable -> R.drawable.ic_bookwave_tile
        }
        tile.icon = Icon.createWithResource(this, icon)
        tile.state = if (state.mode == TileMode.Pause) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) getString(R.string.app_name) else subtitle
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.subtitle = subtitle
        tile.contentDescription = getString(R.string.tile_bookwave_action, subtitle)
        tile.updateTile()
    }
}

internal enum class TileMode(@param:StringRes val label: Int) {
    Play(R.string.player_play),
    Pause(R.string.player_pause),
    Locked(R.string.tile_locked),
    Unavailable(R.string.widget_no_book),
}

internal data class TileState(val mode: TileMode, val percent: Int? = null)

internal data class RememberedTileBook(val id: LibraryItemId, val percent: Int?)

internal fun tileState(
    profile: ProfileId,
    lock: ProfileLockState,
    protected: Boolean,
    playback: PlaybackUiState,
    remembered: RememberedTileBook?,
): TileState {
    if (lock != ProfileLockState.Unlocked) return TileState(TileMode.Locked)
    val live = playback.loadedBookFor(profile)
    if (live == null) {
        return if (remembered == null) {
            TileState(TileMode.Unavailable)
        } else {
            TileState(TileMode.Play, remembered.percent.takeUnless { protected })
        }
    }
    val currentProgress = SystemBookProgress.from(playback.position, playback.duration)?.percent
    val progress = currentProgress ?: remembered?.takeIf { it.id == live }?.percent
    val mode = if (playback.playWhenReady) TileMode.Pause else TileMode.Play
    return TileState(mode, progress.takeUnless { protected })
}
