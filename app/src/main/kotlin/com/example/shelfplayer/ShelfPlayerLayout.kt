package com.example.shelfplayer

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.shelfplayer.feature.player.FullPlayer
import com.example.shelfplayer.feature.player.LocalPhoneOutputs
import com.example.shelfplayer.feature.player.LocalPlayerCoverArtwork
import com.example.shelfplayer.feature.player.MINI_PLAYER_MIN_HEIGHT
import com.example.shelfplayer.feature.player.MiniPlayer
import com.example.shelfplayer.feature.player.OutputControls
import com.example.shelfplayer.feature.player.PauseReviewControl
import com.example.shelfplayer.feature.player.PlayerActions
import com.example.shelfplayer.feature.player.PlayerLayers
import com.example.shelfplayer.feature.player.PlayerMotion
import com.example.shelfplayer.feature.player.PlayerSheet
import com.example.shelfplayer.feature.player.PlayerSheetState
import com.example.shelfplayer.feature.player.PlayerSheets
import com.example.shelfplayer.feature.player.PlayerViewModel
import com.example.shelfplayer.feature.player.SkipControls
import com.example.shelfplayer.feature.player.playerCoverKey
import com.example.shelfplayer.feature.player.seriesQueueTitle
import com.example.shelfplayer.playback.PlaybackUiState
import com.example.shelfplayer.ui.LocalSharedCoverAnimationEnabled
import com.example.shelfplayer.ui.glass.BackdropArtwork
import com.example.shelfplayer.ui.glass.BackdropScroll
import com.example.shelfplayer.ui.glass.LocalBackdropScroll
import com.example.shelfplayer.ui.glass.LocalCardHazeState
import com.example.shelfplayer.ui.glass.LocalGlassHazeState
import com.example.shelfplayer.ui.glass.LocalGlassPreferences
import com.example.shelfplayer.ui.glass.LocalPlayerChromeBottomInset
import com.example.shelfplayer.ui.glass.appBackdrop
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

/** PLAY-001 / PLAY-002. The shelf and the player share one session and one set of output controls. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun ShelfPlayerLayout(
    appearance: ShelfAppearance,
    playback: PlaybackUiState,
    playerViewModel: PlayerViewModel,
    sheets: PlayerSheetState,
    content: @Composable (Modifier) -> Unit,
) {
    val timer by playerViewModel.timer.collectAsStateWithLifecycle()
    val isExpanded by playerViewModel.isExpanded.collectAsStateWithLifecycle()
    val isNotificationBlocked by playerViewModel.isNotificationBlocked.collectAsStateWithLifecycle()
    val playbackSettings by playerViewModel.settings.collectAsStateWithLifecycle()
    val outputs = playerOutputControls(playerViewModel)
    val visible = isExpanded && playback.bookId != null
    val skipControls = SkipControls(
        intervals = playbackSettings.skips,
        onBack = playerViewModel::onSkipBack,
        onForward = playerViewModel::onSkipForward,
    )
    SharedTransitionLayout(Modifier.fillMaxSize()) {
        PlayerLayers(
            visible = visible,
            coverKey = playback.playerCoverKey(LocalSharedCoverAnimationEnabled.current),
            onExpand = playerViewModel::onExpand,
            onCollapse = playerViewModel::onCollapse,
            shelf = { miniCover, expand ->
                ShelfSurface(appearance, outputs, playback.bookId != null, content) { measure ->
                    CompositionLocalProvider(LocalPlayerCoverArtwork provides miniCover) {
                        MiniPlayer(
                            state = playback,
                            timer = timer,
                            onTogglePlayPause = playerViewModel::onTogglePlayPause,
                            onOpenSleepTimer = { sheets.open(PlayerSheet.SleepTimer) },
                            onExpand = expand,
                            onHeightMeasured = measure,
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }
                }
            },
            fullPlayer = { collapse ->
                FullPlayer(
                    state = playback,
                    upNext = seriesQueueTitle(playback),
                    timer = timer,
                    isNotificationBlocked = isNotificationBlocked,
                    pauseReview = {
                        playback.ownerProfileId?.let { PauseReviewControl(it) }
                    },
                    skips = skipControls,
                    outputs = outputs,
                    actions = playerActions(playerViewModel, sheets),
                    backEnabled = sheets.playerBackEnabled(visible),
                    onPredictiveCollapse = collapse,
                )
            },
        )
    }
    PlayerSheets(sheets, playback, timer, playerViewModel)
}

@Composable
private fun ShelfSurface(
    appearance: ShelfAppearance,
    outputs: OutputControls,
    hasBook: Boolean,
    content: @Composable (Modifier) -> Unit,
    miniPlayer: @Composable (onHeightMeasured: (Dp) -> Unit) -> Unit,
) {
    // Large text can increase the bar height. Reserve its minimum before the first measurement.
    var playerHeight by remember { mutableStateOf(MINI_PLAYER_MIN_HEIGHT) }
    val playerChromeInset by animateDpAsState(
        targetValue = if (hasBook) playerHeight else 0.dp,
        animationSpec = PlayerMotion.standard(),
        label = "mini-player-inset",
    )
    // The mini player blurs the graph. Cards in the graph sample only the underlying backdrop.
    val hazeState = remember { HazeState() }
    val backdropHaze = remember { HazeState() }
    val backdropScroll = remember { BackdropScroll() }
    CompositionLocalProvider(
        LocalGlassHazeState provides hazeState,
        LocalCardHazeState provides backdropHaze,
        LocalGlassPreferences provides appearance.glass,
        LocalBackdropScroll provides backdropScroll,
        LocalPlayerChromeBottomInset provides playerChromeInset,
        LocalPhoneOutputs provides outputs,
    ) {
        Box(
            modifier = Modifier.appBackdrop(flat = appearance.flatBackdrop, theme = appearance.background)
                .hazeSource(state = backdropHaze),
        ) {
            appearance.background?.let { BackdropArtwork(theme = it) }
        }
        content(Modifier.fillMaxSize().hazeSource(state = hazeState))
        miniPlayer { playerHeight = it }
    }
}

@Composable
private fun playerOutputControls(playerViewModel: PlayerViewModel): OutputControls {
    val audioOutputs by playerViewModel.outputs.collectAsStateWithLifecycle()
    val headsetPlayAvailable by playerViewModel.headsetPlayAvailable.collectAsStateWithLifecycle()
    val selectedOutput by playerViewModel.selectedOutput.collectAsStateWithLifecycle()
    val outputPresentation by playerViewModel.outputPresentation.collectAsStateWithLifecycle()
    val outputIdentityCapability by playerViewModel.outputIdentityCapability.collectAsStateWithLifecycle()
    val outputLock by playerViewModel.outputLock.collectAsStateWithLifecycle()
    val canKeepAudioHere by playerViewModel.canKeepAudioHere.collectAsStateWithLifecycle()
    return OutputControls(
        outputs = audioOutputs,
        headsetPlayAvailable = headsetPlayAvailable,
        onPlayInHeadset = playerViewModel::onPlayInHeadset,
        presentation = outputPresentation,
        identityCapability = outputIdentityCapability,
        onRefreshIdentityAccess = playerViewModel::refreshOutputIdentityAccess,
        selectedId = selectedOutput,
        onSelect = playerViewModel::onOutputSelected,
        onSelectCar = playerViewModel::onCarOutputSelected,
        lockStatus = outputLock,
        canKeepAudioHere = canKeepAudioHere,
        onKeepAudioHere = playerViewModel::onKeepAudioHere,
        onReleaseLock = playerViewModel::onReleaseOutputLock,
    )
}

private fun playerActions(playerViewModel: PlayerViewModel, sheets: PlayerSheetState) = PlayerActions(
    onTogglePlayPause = playerViewModel::onTogglePlayPause,
    onSeekTo = playerViewModel::onSeekTo,
    onOpenSleepTimer = { sheets.open(PlayerSheet.SleepTimer) },
    onOpenChapters = { sheets.open(PlayerSheet.Chapters) },
    onOpenSpeed = { sheets.open(PlayerSheet.Speed) },
    onCollapse = playerViewModel::onCollapse,
    onRetry = playerViewModel::onRetry,
    onOpenHistory = {
        sheets.open(PlayerSheet.History)
        // PLAY-003. Opening History from the player also refreshes the persisted server sessions.
        playerViewModel.onOpenHistory()
    },
    onOpenBookmarks = { sheets.open(PlayerSheet.Bookmarks) },
    onAddBookmark = playerViewModel::onAddBookmark,
)
