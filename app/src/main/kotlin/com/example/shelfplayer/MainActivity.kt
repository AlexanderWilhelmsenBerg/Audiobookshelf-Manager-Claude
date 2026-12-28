package com.example.shelfplayer

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.compose.rememberNavController
import com.example.shelfplayer.companion.CompanionLinkClient
import com.example.shelfplayer.companion.CompanionLinkPhase
import com.example.shelfplayer.companion.CompanionSetup
import com.example.shelfplayer.core.designsystem.theme.ShelfPlayerTheme
import com.example.shelfplayer.core.model.settings.BackgroundTheme
import com.example.shelfplayer.feature.browse.LocalAuthorUrls
import com.example.shelfplayer.feature.browse.LocalCoverUrls
import com.example.shelfplayer.feature.browse.LocalPhoneCovers
import com.example.shelfplayer.feature.browse.authorUrlsFor
import com.example.shelfplayer.feature.browse.coverUrlsFor
import com.example.shelfplayer.feature.lock.LockCurtain
import com.example.shelfplayer.feature.lock.LockViewModel
import com.example.shelfplayer.feature.lock.RecentsPrivacy
import com.example.shelfplayer.feature.player.BookmarkAddedNotice
import com.example.shelfplayer.feature.player.BookmarkSheet
import com.example.shelfplayer.feature.player.CastViewModel
import com.example.shelfplayer.feature.player.ChapterSheet
import com.example.shelfplayer.feature.player.FullPlayer
import com.example.shelfplayer.feature.player.HistorySheet
import com.example.shelfplayer.feature.player.LocalPhoneOutputs
import com.example.shelfplayer.feature.player.LocalPlayerCoverArtwork
import com.example.shelfplayer.feature.player.LocalTvRemote
import com.example.shelfplayer.feature.player.MINI_PLAYER_MIN_HEIGHT
import com.example.shelfplayer.feature.player.MiniPlayer
import com.example.shelfplayer.feature.player.OutputControls
import com.example.shelfplayer.feature.player.PauseReviewControl
import com.example.shelfplayer.feature.player.PlayerActions
import com.example.shelfplayer.feature.player.PlayerMotion
import com.example.shelfplayer.feature.player.PlayerViewModel
import com.example.shelfplayer.feature.player.RewindNotice
import com.example.shelfplayer.feature.player.SkipControls
import com.example.shelfplayer.feature.player.SleepTimerSheet
import com.example.shelfplayer.feature.player.SpeedSheet
import com.example.shelfplayer.feature.player.playerCoverKey
import com.example.shelfplayer.feature.player.playerOverlayEnter
import com.example.shelfplayer.feature.player.playerOverlayExit
import com.example.shelfplayer.feature.player.rememberPlayerCoverHandoff
import com.example.shelfplayer.feature.player.seriesQueueTitle
import com.example.shelfplayer.feature.player.sharedPlayerCover
import com.example.shelfplayer.feature.settings.resolvedColor
import com.example.shelfplayer.feature.tv.TvPlayerOnPlay
import com.example.shelfplayer.feature.tvpairing.supportsTvPairingFrom
import com.example.shelfplayer.navigation.ShelfDestinations
import com.example.shelfplayer.navigation.ShelfPlayerNavHost
import com.example.shelfplayer.navigation.SystemActionNavigationEffect
import com.example.shelfplayer.playback.PlaybackController
import com.example.shelfplayer.systemactions.BookWaveShortcuts
import com.example.shelfplayer.systemactions.SystemActionPolicy
import com.example.shelfplayer.systemactions.SystemNavigation
import com.example.shelfplayer.ui.LocalSharedCoverAnimationEnabled
import com.example.shelfplayer.ui.LocalShelfCardAppearance
import com.example.shelfplayer.ui.glass.BackdropArtwork
import com.example.shelfplayer.ui.glass.BackdropScroll
import com.example.shelfplayer.ui.glass.GlassPreferences
import com.example.shelfplayer.ui.glass.LocalBackdropScroll
import com.example.shelfplayer.ui.glass.LocalCardHazeState
import com.example.shelfplayer.ui.glass.LocalGlassHazeState
import com.example.shelfplayer.ui.glass.LocalGlassPreferences
import com.example.shelfplayer.ui.glass.LocalPlayerChromeBottomInset
import com.example.shelfplayer.ui.glass.appBackdrop
import com.example.shelfplayer.ui.glass.toColorScheme
import com.example.shelfplayer.ui.visualStyle
import dagger.hilt.android.AndroidEntryPoint
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * PRODUCT_SPEC 4 — adaptive, never orientation-locked.
 *
 * The activity is a thin shell: it resolves the theme and hosts the navigation graph. PRODUCT_SPEC
 * PLAY-001 requires playback to survive this activity being destroyed, so nothing that outlives a
 * screen may be owned here — the mini player below reads the media session's state and owns none of it.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private val openDownloadsRequest = MutableStateFlow(0)

    @Inject
    lateinit var playbackController: PlaybackController

    @Inject internal lateinit var systemNavigation: SystemNavigation

    @Inject internal lateinit var systemActionPolicy: SystemActionPolicy

    @Inject internal lateinit var bookWaveShortcuts: BookWaveShortcuts

    @Inject internal lateinit var companionLink: CompanionLinkClient

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        /*
         * PRODUCT_SPEC AUTH-005 / §15 / 14.5, ADR-0026 decision 3 — keep the library out of Recents.
         *
         * The app-switcher thumbnail is a screenshot of whatever was last on screen, which for this app is
         * a list of book titles. Suppressing just that image is the narrow control; `FLAG_SECURE` is the
         * blunt one and ADR-0026 declined it, because it would also block every deliberate screenshot and
         * screen recording for every user. See [RecentsPrivacy] for the whole reasoning, including what
         * deliberately does not happen below API 33.
         */
        if (RecentsPrivacy.isSupported()) {
            setRecentsScreenshotEnabled(false)
        }
        super.onCreate(savedInstanceState)
        consumeDownloadsNavigation(intent)
        /*
         * Issue #75 — observe direct live-session availability only while this UI is STARTED.
         *
         * StateFlow replays the current direct token on every foreground entry and reports replacement while
         * the Activity remains visible. A null token is a no-op, so an ordinary idle launcher start still
         * cannot instantiate PlaybackService merely to discover whether a mini player should exist.
         */
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                playbackController.observeExistingSessions()
            }
        }
        setContent {
            val viewModel: AppViewModel = hiltViewModel()
            val appState by viewModel.state.collectAsStateWithLifecycle()
            val downloadsRequest by openDownloadsRequest.collectAsStateWithLifecycle()
            // PRODUCT_SPEC SET-002 — outside the theme, because it decides what every string below says
            // and the theme only decides what colour it is drawn in.
            AppLocale(language = appState.language) {
                AppAppearance(appState, window) { glass, flatBackdrop, background ->
                    if (BuildConfig.BOOKWAVE_COMPANION) {
                        val phase by companionLink.phase.collectAsStateWithLifecycle()
                        if (phase != CompanionLinkPhase.Linked) {
                            CompanionSetup(companionLink, phase)
                            return@AppAppearance
                        }
                    }
                    // The graph is not composed until the start destination is known. Composing it early
                    // and correcting it would show a flash of the wrong screen on every cold start, and
                    // would put a spurious entry in the back stack.
                    if (appState.isResolved) {
                        // PRODUCT_SPEC LIB-004 — provided once, here, because every shelf renders covers
                        // and the address they need belongs to the server row rather than to any one
                        // screen.
                        val remote = if (supportsTvPairingFrom(LocalConfiguration.current.uiMode)) {
                            hiltViewModel<CastViewModel>()
                        } else {
                            null
                        }
                        CompositionLocalProvider(
                            LocalTvRemote provides remote,
                            LocalCoverUrls provides coverUrlsFor(appState.serverBaseUrls),
                            LocalPhoneCovers provides viewModel.covers,
                            LocalAuthorUrls provides authorUrlsFor(appState.serverBaseUrls),
                        ) {
                            ShelfPlayerContent(
                                startDestination = if (BuildConfig.BOOKWAVE_COMPANION || appState.hasAnyProfile) {
                                    ShelfDestinations.HOME
                                } else {
                                    ShelfDestinations.SIGN_IN
                                },
                                glass = glass,
                                flatBackdrop = flatBackdrop,
                                backgroundTheme = background,
                                openDownloadsRequest = downloadsRequest,
                                systemNavigation = systemNavigation,
                                systemActionPolicy = systemActionPolicy,
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeDownloadsNavigation(intent)
    }

    override fun onResume() {
        super.onResume()
        bookWaveShortcuts.publish()
    }

    private fun consumeDownloadsNavigation(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_DOWNLOADS, false) == true) {
            openDownloadsRequest.value += 1
            intent.removeExtra(EXTRA_OPEN_DOWNLOADS)
        }
    }

    companion object {
        const val EXTRA_OPEN_DOWNLOADS = "bookwave.open_downloads"
    }
}

/** SET-002 — resolve the design and theme together above the navigation and playback surfaces. */
@Composable
private fun AppAppearance(
    state: AppUiState,
    window: Window,
    content: @Composable (glass: GlassPreferences, flatBackdrop: Boolean, background: BackgroundTheme?) -> Unit,
) {
    val design = state.design.visualStyle()
    val pack = state.backgroundTheme
    val isDark = pack?.isDark ?: state.resolveDarkTheme(systemInDarkTheme = isSystemInDarkTheme())
    SideEffect {
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = !isDark
    }
    val plainBackdrop = state.resolveTheme().prefersFlatBackdrop
    val artwork = pack?.takeIf { design.usesGlass }
    ShelfPlayerTheme(
        darkTheme = isDark,
        dynamicColor = state.dynamicColor,
        pureBlack = pack == null && plainBackdrop,
        accent = state.accentArgbFor(isDark)?.let(::Color),
        textContrast = state.textContrast.contrast,
        override = artwork?.toColorScheme(),
        design = design,
    ) {
        val glass = GlassPreferences(
            tint = state.glassTint.resolvedColor(
                activeAccent = MaterialTheme.colorScheme.primary,
                storedAccentArgb = state.accent.argbFor(isDark),
            ),
            cardTintEnabled = state.cardGlassTintEnabled,
            systemTintEnabled = state.systemGlassTintEnabled,
            blurRadius = state.glassBlurDp.dp,
        )
        CompositionLocalProvider(
            LocalShelfCardAppearance provides state.shelfCards,
            LocalSharedCoverAnimationEnabled provides state.sharedCoverAnimationEnabled,
        ) {
            content(glass, !design.usesGlass || plainBackdrop, artwork)
        }
    }
}

/**
 * The navigation graph with the mini player floating over it.
 *
 * The old column put the player in its own opaque strip, which meant there was literally nothing behind
 * the bar to frost. The graph now remains full-height as the Haze source and the player is an overlay; Home
 * receives the player's height separately so its floating axis bar still moves clear of the controls.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun ShelfPlayerContent(
    startDestination: String,
    /** PRODUCT_SPEC SET-002 — the reader's glass choices, resolved once for every frosted surface. */
    glass: GlassPreferences,
    /** Whether the backdrop is a flat ground rather than a gradient. True on AMOLED — see `appBackdrop`. */
    flatBackdrop: Boolean,
    /** PRODUCT_SPEC SET-002 — the chosen bundled pack, whose artwork becomes the backdrop. */
    backgroundTheme: BackgroundTheme?,
    openDownloadsRequest: Int,
    systemNavigation: SystemNavigation,
    systemActionPolicy: SystemActionPolicy,
    playerViewModel: PlayerViewModel = hiltViewModel(),
    lockViewModel: LockViewModel = hiltViewModel(),
) {
    val lockState by lockViewModel.state.collectAsStateWithLifecycle()

    // AUTH-005 — the curtain replaces the app rather than covering it.
    //
    // An overlay would leave `MiniPlayer`'s title in the semantics tree, where it is marked as a polite
    // live region — so TalkBack would read the locked account's book aloud over the passcode field, and its
    // stop button and tap-to-expand would stay reachable. A lock that announces what it protects is not a
    // lock. `Resolving` draws neither: showing the shelf for one frame before the curtain arrives is the
    // exact leak this exists to prevent, and showing a passcode field to the majority who have none is the
    // other way to be wrong.
    when {
        lockState.locked != null -> {
            LockCurtain()
            return
        }

        !lockState.isResolved -> return
    }

    val playback by playerViewModel.playback.collectAsStateWithLifecycle()
    TvPlayerOnPlay(playback, playerViewModel::onExpand)
    val timer by playerViewModel.timer.collectAsStateWithLifecycle()
    val isExpanded by playerViewModel.isExpanded.collectAsStateWithLifecycle()
    val isNotificationBlocked by playerViewModel.isNotificationBlocked.collectAsStateWithLifecycle()
    val playbackSettings by playerViewModel.settings.collectAsStateWithLifecycle()
    val rewind by playerViewModel.rewind.collectAsStateWithLifecycle()
    // PRODUCT_SPEC PLAY-002 — the outputs the book can be sent to, for the chooser in the player's top bar.
    val audioOutputs by playerViewModel.outputs.collectAsStateWithLifecycle()
    val headsetPlayAvailable by playerViewModel.headsetPlayAvailable.collectAsStateWithLifecycle()
    val selectedOutput by playerViewModel.selectedOutput.collectAsStateWithLifecycle()
    val outputPresentation by playerViewModel.outputPresentation.collectAsStateWithLifecycle()
    val outputIdentityCapability by playerViewModel.outputIdentityCapability.collectAsStateWithLifecycle()
    val outputLock by playerViewModel.outputLock.collectAsStateWithLifecycle()
    val canKeepAudioHere by playerViewModel.canKeepAudioHere.collectAsStateWithLifecycle()
    val outputs = OutputControls(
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
    val history by playerViewModel.history.collectAsStateWithLifecycle()
    val bookmarks by playerViewModel.bookmarkList.collectAsStateWithLifecycle()
    val bookmarkAdded by playerViewModel.bookmarkAdded.collectAsStateWithLifecycle()
    val playbackMessage by playerViewModel.message.collectAsStateWithLifecycle()
    val skipControls = SkipControls(
        intervals = playbackSettings.skips,
        onBack = playerViewModel::onSkipBack,
        onForward = playerViewModel::onSkipForward,
    )
    var isTimerSheetOpen by remember { mutableStateOf(false) }
    var isChapterSheetOpen by remember { mutableStateOf(false) }
    var isSpeedSheetOpen by remember { mutableStateOf(false) }
    var isHistorySheetOpen by remember { mutableStateOf(false) }
    var isBookmarkSheetOpen by remember { mutableStateOf(false) }
    val navController = rememberNavController()
    SystemActionNavigationEffect(
        navigation = systemNavigation,
        policy = systemActionPolicy,
        signedIn = startDestination == ShelfDestinations.HOME,
        navController = navController,
        openPlayer = playerViewModel::onExpand,
        openHistory = { isHistorySheetOpen = true },
        openSleepTimer = { isTimerSheetOpen = true },
    )
    val isPlayerModalOpen = isAnyPlayerModalOpen(
        isTimerSheetOpen = isTimerSheetOpen,
        isChapterSheetOpen = isChapterSheetOpen,
        isSpeedSheetOpen = isSpeedSheetOpen,
        isHistorySheetOpen = isHistorySheetOpen,
        isBookmarkSheetOpen = isBookmarkSheetOpen,
    )
    val isPlayerOverlayVisible = shouldShowPlayerOverlay(
        isExpanded = isExpanded,
        hasBook = playback.bookId != null,
    )
    val playerOverlayVisibility = remember { MutableTransitionState(false) }.apply {
        targetState = isPlayerOverlayVisible
    }
    val isPlayerOverlayComposed = isOverlayTransitionComposed(
        currentState = playerOverlayVisibility.currentState,
        targetState = playerOverlayVisibility.targetState,
    )
    val coverHandoff = rememberPlayerCoverHandoff(isPlayerOverlayComposed)
    val currentCoverKey = playback.playerCoverKey(LocalSharedCoverAnimationEnabled.current)
    val playerCoverKey = coverHandoff.matchingKey(currentCoverKey)
    val hazeState = remember { HazeState() }
    /*
     * What the mini player is actually covering, as the bar itself measured it.
     *
     * It was `MINI_PLAYER_HEIGHT`, a constant — which is correct until the bar grows, and at a large font
     * scale it does. Nothing measures an overlay the way `Scaffold` measures a bottom bar, so the bar
     * reports its own height and this holds the last answer.
     *
     * Seeded with the floor rather than zero. The alternative is one frame of nothing at all, and every
     * screen's scroll range snapping outwards a frame later.
     */
    var playerHeight by remember { mutableStateOf(MINI_PLAYER_MIN_HEIGHT) }
    val playerChromeInset by animateDpAsState(
        targetValue = playerChromeInset(hasBook = playback.bookId != null, playerHeight = playerHeight),
        animationSpec = PlayerMotion.standard(),
        label = "mini-player-inset",
    )
    NotificationPermission(hasPlayback = playback.bookId != null)
    SyncOnBackground(onBackgrounded = playerViewModel::onAppBackgrounded)

    /*
     * PRODUCT_SPEC SET-002 — what a **card** blurs, and why it is a second state.
     *
     * `hazeState` below has the navigation graph as its source, which is where the cards are. A card
     * blurring it would be an effect asked to blur itself. This one's source is the backdrop drawn
     * beneath the graph, which is genuinely behind every card on every screen.
     */
    val backdropHaze = remember { HazeState() }
    // PRODUCT_SPEC SET-002 — how far the foreground has scrolled, so the artwork can lag behind it.
    // Owned here because the backdrop is drawn here and the scrolling happens inside the graph.
    val backdropScroll = remember { BackdropScroll() }

    SharedTransitionLayout(Modifier.fillMaxSize()) {
        CompositionLocalProvider(
            LocalGlassHazeState provides hazeState,
            LocalCardHazeState provides backdropHaze,
            LocalGlassPreferences provides glass,
            LocalBackdropScroll provides backdropScroll,
            LocalPlayerChromeBottomInset provides playerChromeInset,
            LocalPhoneOutputs provides outputs,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .playerOverlaySemantics(isPlayerOverlayComposed),
            ) {
                /*
                 * Drawn first and measured to the window, so it is behind the graph rather than inside it.
                 *
                 * The haze source is on the **outer** box so that whichever ground is in use — a pack's
                 * artwork or the accent gradient — is what the glass refracts. Putting it on the artwork
                 * alone would leave the gradient case with nothing behind the cards again.
                 */
                PlayerBackdrop(
                    flatBackdrop = flatBackdrop,
                    backgroundTheme = backgroundTheme,
                    backdropHaze = backdropHaze,
                )
                ShelfPlayerNavHost(
                    startDestination = startDestination,
                    onBookPlaySelected = playerViewModel::onPlayFromShelf,
                    playbackMessage = playbackMessage,
                    onPlaybackMessageShown = playerViewModel::onMessageShown,
                    openDownloadsRequest = openDownloadsRequest,
                    navController = navController,
                    modifier = Modifier
                        .fillMaxSize()
                        .hazeSource(state = hazeState),
                )
                CompositionLocalProvider(
                    LocalPlayerCoverArtwork provides Modifier.sharedPlayerCover(
                        this@SharedTransitionLayout,
                        currentCoverKey,
                        visible = coverHandoff.miniCoverVisible(currentCoverKey, isPlayerOverlayVisible),
                    ),
                ) {
                    MiniPlayer(
                        state = playback,
                        timer = timer,
                        onTogglePlayPause = playerViewModel::onTogglePlayPause,
                        onOpenSleepTimer = { isTimerSheetOpen = true },
                        onExpand = {
                            coverHandoff.origin = currentCoverKey
                            playerViewModel.onExpand()
                        },
                        onHeightMeasured = { measured -> playerHeight = measured },
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            }
        }

        // PRODUCT_SPEC PLAY-001 — the full player, over everything.
        //
        // Drawn after the chrome rather than instead of it, so collapsing reveals the screen the listener
        // was on with its scroll intact. A book that stopped while the player was open collapses it: an
        // expanded player showing nothing has no content and no obvious way out.
        AnimatedVisibility(
            visibleState = playerOverlayVisibility,
            modifier = Modifier.fillMaxSize(),
            enter = playerOverlayEnter(sharedCover = playerCoverKey != null),
            exit = playerOverlayExit(sharedCover = playerCoverKey != null),
        ) {
            CompositionLocalProvider(
                LocalPlayerCoverArtwork provides Modifier.sharedPlayerCover(
                    this@SharedTransitionLayout,
                    playerCoverKey,
                    isPlayerOverlayVisible,
                ),
            ) {
                FullPlayer(
                    state = playback,
                    upNext = seriesQueueTitle(playback),
                    timer = timer,
                    isNotificationBlocked = isNotificationBlocked,
                    pauseReview = {
                        playback.ownerProfileId?.let { PauseReviewControl(it) }
                    },
                    skips = skipControls,
                    // PRODUCT_SPEC PLAY-002 — collected here rather than inside the player, so the list and the
                    // callback that acts on it come from the one view model that owns the session.
                    outputs = outputs,
                    actions = PlayerActions(
                        onTogglePlayPause = playerViewModel::onTogglePlayPause,
                        onSeekTo = playerViewModel::onSeekTo,
                        onOpenSleepTimer = { isTimerSheetOpen = true },
                        onOpenChapters = { isChapterSheetOpen = true },
                        onOpenSpeed = { isSpeedSheetOpen = true },
                        onCollapse = playerViewModel::onCollapse,
                        onRetry = playerViewModel::onRetry,
                        onOpenHistory = {
                            isHistorySheetOpen = true
                            // PRODUCT_SPEC PLAY-003 — pull the server's own session records in as the pane opens.
                            // Persisted, so the pane fills from Room and the rows stay when the network does not.
                            playerViewModel.onOpenHistory()
                        },
                        onOpenBookmarks = { isBookmarkSheetOpen = true },
                        onAddBookmark = playerViewModel::onAddBookmark,
                    ),
                    backEnabled = isPlayerOverlayVisible && !isPlayerModalOpen,
                    onPredictiveCollapse = {
                        // The gesture already moved the artwork offscreen.
                        coverHandoff.origin = null
                        playerViewModel.onCollapse()
                    },
                )
            }
        }
    }

    // PRODUCT_SPEC PLAY-003 — the jumps this book has seen. Tapping one returns to where it started, which
    // is the only undo a seek has ever had.
    if (isHistorySheetOpen) {
        HistorySheet(
            entries = history,
            duration = playback.duration,
            // PRODUCT_SPEC PLAY-003 — so a row can say which chapter it happened in. The player already
            // holds the list; the history repository deliberately does not, because a chapter name stored
            // beside every event would be the same forty strings written down a hundred times.
            chapters = playback.chapters,
            onReturnTo = playerViewModel::onSeekTo,
            onDismiss = { isHistorySheetOpen = false },
        )
    }

    // PRODUCT_SPEC 11.1 — the places this listener kept in this book.
    if (isBookmarkSheetOpen) {
        BookmarkSheet(
            bookmarks = bookmarks,
            // The chapter a bookmark falls in, for the same reason the history pane gets it: the player
            // holds the chapter list and the bookmark table deliberately does not.
            chapters = playback.chapters,
            // PRODUCT_SPEC 11.1 — the sheet offers "New bookmark at …", so it needs to know where the book
            // is. Read from the same state the seek bar draws, so the label and the write agree.
            position = playback.position,
            actions = playerViewModel.bookmarkActions,
            onDismiss = { isBookmarkSheetOpen = false },
        )
    }

    // PRODUCT_SPEC 11.1 / 21 — a long press keeps a spot without opening anything, so something has to
    // say it worked. The position is in the message because that is what a listener would check.
    bookmarkAdded?.let { at ->
        BookmarkAddedNotice(at = at, onDismiss = playerViewModel::onBookmarkAddedShown)
    }

    if (isChapterSheetOpen) {
        ChapterSheet(
            chapters = playback.chapters,
            current = playback.currentChapter,
            onSelect = { chapter ->
                playerViewModel.onChapterSelected(chapter)
                isChapterSheetOpen = false
            },
            onDismiss = { isChapterSheetOpen = false },
        )
    }

    if (isSpeedSheetOpen) {
        SpeedSheet(
            speed = playback.speed,
            onSelect = { chosen ->
                playerViewModel.onSpeedSelected(chosen)
            },
            onReset = {
                playerViewModel.onSpeedCleared()
                isSpeedSheetOpen = false
            },
            onDismiss = { isSpeedSheetOpen = false },
        )
    }

    // PRODUCT_SPEC PLAY-009 — "applied rewind is visible briefly and can be undone".
    rewind?.let { applied ->
        RewindNotice(
            applied = applied,
            onUndo = playerViewModel::onUndoRewind,
            onDismiss = playerViewModel::onRewindNoticeShown,
        )
    }

    if (isTimerSheetOpen) {
        SleepTimerSheet(
            state = timer,
            canStart = playback.bookId != null && playback.isPlaying,
            onSelect = { mode ->
                playerViewModel.onSleepTimerSelected(mode)
                isTimerSheetOpen = false
            },
            onDismiss = { isTimerSheetOpen = false },
        )
    }
}

@Composable
private fun PlayerBackdrop(flatBackdrop: Boolean, backgroundTheme: BackgroundTheme?, backdropHaze: HazeState) {
    Box(
        modifier = Modifier
            .appBackdrop(flat = flatBackdrop, theme = backgroundTheme)
            .hazeSource(state = backdropHaze),
    ) {
        if (backgroundTheme != null) BackdropArtwork(theme = backgroundTheme)
    }
}

private fun isAnyPlayerModalOpen(
    isTimerSheetOpen: Boolean,
    isChapterSheetOpen: Boolean,
    isSpeedSheetOpen: Boolean,
    isHistorySheetOpen: Boolean,
    isBookmarkSheetOpen: Boolean,
): Boolean = isTimerSheetOpen ||
    isChapterSheetOpen ||
    isSpeedSheetOpen ||
    isHistorySheetOpen ||
    isBookmarkSheetOpen

private fun shouldShowPlayerOverlay(isExpanded: Boolean, hasBook: Boolean): Boolean = isExpanded && hasBook

private fun isOverlayTransitionComposed(currentState: Boolean, targetState: Boolean): Boolean =
    currentState || targetState

private fun playerChromeInset(hasBook: Boolean, playerHeight: Dp): Dp = if (hasBook) playerHeight else 0.dp

private fun Modifier.playerOverlaySemantics(isPlayerOverlayComposed: Boolean): Modifier =
    if (isPlayerOverlayComposed) this.clearAndSetSemantics { }.focusProperties { canFocus = false } else this

/**
 * PRODUCT_SPEC PLAY-004 — "app background transition when possible".
 *
 * `ON_STOP` rather than `ON_PAUSE`: pausing happens for a dialog too, and a sync per dialog is a lot of
 * requests for no new information. Stopping is the app actually leaving the foreground.
 *
 * The observer is removed in `onDispose`, which is what stops a recomposition from leaving a second one
 * registered — the classic version of this bug syncs twice per background transition after a rotation.
 */
@Composable
private fun SyncOnBackground(onBackgrounded: () -> Unit) {
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) onBackgrounded()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
}

/**
 * PRODUCT_SPEC PLAY-001 / 15 — asks for the notification permission the first time a book plays.
 *
 * Not at launch. A permission prompt on a screen with no audio on it is a prompt with no context, and
 * the honest answer to "why does this want notifications" is "so you can pause the book from your lock
 * screen" — which is only true once there is a book. Playback itself does not depend on the grant: the
 * foreground service starts either way, and a refusal costs the notification, not the audio.
 *
 * Below API 33 the permission does not exist and nothing is asked.
 */
@Composable
private fun NotificationPermission(hasPlayback: Boolean) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(hasPlayback) {
        if (hasPlayback) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}
