package com.example.shelfplayer

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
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
import com.example.shelfplayer.feature.browse.LocalAuthorUrls
import com.example.shelfplayer.feature.browse.LocalCoverUrls
import com.example.shelfplayer.feature.browse.LocalPhoneCovers
import com.example.shelfplayer.feature.browse.authorUrlsFor
import com.example.shelfplayer.feature.browse.coverUrlsFor
import com.example.shelfplayer.feature.lock.LockCurtain
import com.example.shelfplayer.feature.lock.LockViewModel
import com.example.shelfplayer.feature.lock.RecentsPrivacy
import com.example.shelfplayer.feature.player.CastViewModel
import com.example.shelfplayer.feature.player.LocalTvRemote
import com.example.shelfplayer.feature.player.PlayerSheet
import com.example.shelfplayer.feature.player.PlayerSheetState
import com.example.shelfplayer.feature.player.PlayerViewModel
import com.example.shelfplayer.feature.tv.TvPlayerOnPlay
import com.example.shelfplayer.feature.tvpairing.supportsTvPairingFrom
import com.example.shelfplayer.navigation.ShelfDestinations
import com.example.shelfplayer.navigation.ShelfPlayerNavHost
import com.example.shelfplayer.navigation.SystemActionNavigationEffect
import com.example.shelfplayer.playback.PlaybackController
import com.example.shelfplayer.systemactions.BookWaveShortcuts
import com.example.shelfplayer.systemactions.SystemActionPolicy
import com.example.shelfplayer.systemactions.SystemNavigation
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * PRODUCT_SPEC 4 — adaptive, never orientation-locked.
 *
 * The activity is a thin shell: it resolves the theme and hosts the navigation graph. PRODUCT_SPEC
 * PLAY-001 requires playback to survive this activity being destroyed, so nothing that outlives a
 * screen may be owned here — the mini player reads the media session's state and owns none of it.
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
                AppAppearance(appState, window) { appearance ->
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
                                appearance = appearance,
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

/** AUTH-005. Only the unlocked composition owns navigation, sheets and player effects. */
@Composable
private fun ShelfPlayerContent(
    startDestination: String,
    appearance: ShelfAppearance,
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
    val playbackMessage by playerViewModel.message.collectAsStateWithLifecycle()
    val sheets = remember { PlayerSheetState() }
    val navController = rememberNavController()
    SystemActionNavigationEffect(
        navigation = systemNavigation,
        policy = systemActionPolicy,
        signedIn = startDestination == ShelfDestinations.HOME,
        navController = navController,
        openPlayer = playerViewModel::onExpand,
        openHistory = { sheets.open(PlayerSheet.History) },
        openSleepTimer = { sheets.open(PlayerSheet.SleepTimer) },
    )
    NotificationPermission(hasPlayback = playback.bookId != null)
    SyncOnBackground(onBackgrounded = playerViewModel::onAppBackgrounded)

    ShelfPlayerLayout(appearance, playback, playerViewModel, sheets) { modifier ->
        ShelfPlayerNavHost(
            startDestination = startDestination,
            onBookPlaySelected = playerViewModel::onPlayFromShelf,
            playbackMessage = playbackMessage,
            onPlaybackMessageShown = playerViewModel::onMessageShown,
            openDownloadsRequest = openDownloadsRequest,
            navController = navController,
            modifier = modifier,
        )
    }
}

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
