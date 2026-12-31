package com.example.shelfplayer.feature.settings

import android.content.Intent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.shelfplayer.R
import com.example.shelfplayer.companion.CompanionLinkSetting
import com.example.shelfplayer.core.designsystem.layout.READING_WIDTH
import com.example.shelfplayer.core.designsystem.layout.hasRoomForTwoPanes
import com.example.shelfplayer.core.designsystem.layout.windowSize
import com.example.shelfplayer.core.designsystem.layout.windowWidth
import com.example.shelfplayer.core.model.LibraryId
import com.example.shelfplayer.core.model.Profile
import com.example.shelfplayer.core.model.library.Library
import com.example.shelfplayer.core.model.playback.DevicePolicy
import com.example.shelfplayer.core.model.playback.KnownDevice
import com.example.shelfplayer.feature.lock.LockPreferencesUi
import com.example.shelfplayer.feature.lock.LockSettingsMessage
import com.example.shelfplayer.feature.lock.LockSettingsUiState
import com.example.shelfplayer.feature.lock.ProfileLockActions
import com.example.shelfplayer.feature.lock.ProfileLockViewModel
import com.example.shelfplayer.feature.lock.profileLockSection
import com.example.shelfplayer.feature.loopbound.LoopboundUpdateSettings
import com.example.shelfplayer.feature.tvpairing.PairTvActivity
import com.example.shelfplayer.feature.tvpairing.supportsTvPairingFrom
import com.example.shelfplayer.launcher.LauncherIcon
import com.example.shelfplayer.ui.gesture.PAGE_EDGE_INSET
import com.example.shelfplayer.ui.gesture.offscreenPage
import com.example.shelfplayer.ui.gesture.rememberEdgeOverspill
import com.example.shelfplayer.ui.glass.glassContentColor
import com.example.shelfplayer.ui.glass.playerChromeClearance
import com.example.shelfplayer.ui.glass.reportsBackdropScroll
import com.example.shelfplayer.ui.glass.systemGlass
import com.example.shelfplayer.updates.AppUpdateRow
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlin.math.roundToInt

@Composable
fun SettingsRoute(
    onNavigateUp: () -> Unit,
    onManageDownloads: () -> Unit,
    onManageServerUsers: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = hiltViewModel(),
    // PRODUCT_SPEC SET-002 — its own ViewModel, for the reason `AppearanceViewModel` records: the theme and
    // the language are read by the activity long before this screen exists, so the screen is their writer
    // and not their owner.
    appearanceViewModel: AppearanceViewModel = hiltViewModel(),
    // AUTH-005 — its own ViewModel for the same reason: `MainActivity` reads the lock to decide
    // whether to draw the app at all, so this screen is its writer rather than its owner.
    lockViewModel: ProfileLockViewModel = hiltViewModel(),
    openPlayback: Boolean = false,
    onOpenPlaybackHandled: () -> Unit = {},
) {
    val garminViewModel: GarminDeviceViewModel = hiltViewModel()
    val watch by garminViewModel.state.collectAsStateWithLifecycle()
    val watchMessage by garminViewModel.message.collectAsStateWithLifecycle()
    val watchBusy by garminViewModel.busy.collectAsStateWithLifecycle()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val launcherIcon by viewModel.launcherIcon.collectAsStateWithLifecycle()
    val account by viewModel.account.collectAsStateWithLifecycle()
    val knownDevices by viewModel.knownDevices.collectAsStateWithLifecycle()
    val appearance by appearanceViewModel.state.collectAsStateWithLifecycle()
    val lock by lockViewModel.state.collectAsStateWithLifecycle()
    val lockPreferences by lockViewModel.preferences.collectAsStateWithLifecycle()
    val lockMessage by lockViewModel.message.collectAsStateWithLifecycle()
    val debugMessage by viewModel.debugMessage.collectAsStateWithLifecycle()
    SettingsScreen(
        uiState = uiState,
        launcherIcon = launcherIcon,
        onLauncherIconChanged = viewModel::onLauncherIconChanged,
        devices = DeviceSettingsActions(
            watch = GarminDeviceActions(
                watch,
                watchMessage,
                garminViewModel::pair,
                garminViewModel::forceSync,
                garminViewModel::refresh,
                garminViewModel::download,
                garminViewModel::dismissMessage,
                onCancelPairing = garminViewModel::cancelPairing,
                onConfigure = { url ->
                    garminViewModel.configure(watch.profileId, watch.deviceId, url)
                },
                onResume = { id -> garminViewModel.resume(watch.profileId, watch.deviceId, id) },
                busy = watchBusy,
            ),
            known = knownDevices,
            onPolicyChanged = viewModel::onDevicePolicyChanged,
            onForget = viewModel::onDeviceForgotten,
        ),
        serverTab = ServerTabInputs(
            onDefaultLibraryChanged = viewModel::onDefaultLibraryChanged,
            account = account,
            onManageServerUsers = onManageServerUsers,
            lock = lock,
            lockPreferences = lockPreferences,
            lockActions = ProfileLockActions(
                onPasscodeSet = lockViewModel::onPasscodeSet,
                onPasscodeRemoved = lockViewModel::onPasscodeRemoved,
                onBiometricToggled = lockViewModel::onBiometricToggled,
                onRelockDelayChanged = lockViewModel::onRelockDelayChanged,
                onLockNow = lockViewModel::onLockNow,
            ),
            lockMessage = lockMessage,
        ),
        appearance = appearance,
        recovery = RecoveryTestInputs(
            onExpireAccessToken = viewModel::onExpireAccessToken,
            message = debugMessage,
            onMessageShown = viewModel::onDebugMessageShown,
        ),
        appearanceActions = AppearanceActions(
            onDesignChanged = appearanceViewModel::onDesignChanged,
            onShelfCardTextBesideCoverChanged = appearanceViewModel::onShelfCardTextBesideCoverChanged,
            onShelfCardBordersVisibleChanged = appearanceViewModel::onShelfCardBordersVisibleChanged,
            onSharedCoverAnimationChanged = appearanceViewModel::onSharedCoverAnimationChanged,
            onChildCoverSizeChanged = appearanceViewModel::onChildCoverSizeChanged,
            onChildLabelChanged = appearanceViewModel::onChildLabelChanged,
            onThemeChoiceChanged = appearanceViewModel::onThemeChoiceChanged,
            onAccentChanged = appearanceViewModel::onAccentChanged,
            onGlassTintChanged = appearanceViewModel::onGlassTintChanged,
            onCardGlassTintChanged = appearanceViewModel::onCardGlassTintChanged,
            onSystemGlassTintChanged = appearanceViewModel::onSystemGlassTintChanged,
            onTextContrastChanged = appearanceViewModel::onTextContrastChanged,
            onGlassBlurChanged = appearanceViewModel::onGlassBlurChanged,
            onDynamicColorChanged = appearanceViewModel::onDynamicColorChanged,
            onLanguageChanged = appearanceViewModel::onLanguageChanged,
        ),
        sleepTimerActions = SleepTimerSettingsActions(
            onDefaultChanged = viewModel::onSleepTimerDefaultChanged,
            onFadeChanged = viewModel::onSleepTimerFadeChanged,
            onShakeChanged = viewModel::onShakeToRestartChanged,
            onShakeGraceChanged = viewModel.onShakeGraceChanged,
            onShakeSensitivityChanged = viewModel.onShakeSensitivityChanged,
            onRewindOnStopChanged = viewModel::onSleepTimerRewindChanged,
        ),
        sleepScheduleActions = SleepScheduleSettingsActions(
            onEnabledChanged = { enabled ->
                viewModel.onSleepScheduleChanged(uiState.sleepTimer.schedule.copy(enabled = enabled))
            },
            onStartChanged = { start ->
                viewModel.onSleepScheduleChanged(uiState.sleepTimer.schedule.copy(start = start))
            },
            onEndChanged = { end ->
                viewModel.onSleepScheduleChanged(uiState.sleepTimer.schedule.copy(end = end))
            },
        ),
        playbackActions = PlaybackSettingsActions(
            onSpeedChanged = viewModel::onDefaultSpeedChanged,
            onSkipsChanged = viewModel::onSkipIntervalsChanged,
            onAutoRewindChanged = viewModel::onAutoRewindChanged,
            onBufferChanged = viewModel::onBufferPresetChanged,
            onNetworkPolicyChanged = viewModel::onNetworkPolicyChanged,
            onHousekeepingChanged = viewModel::onHousekeepingChanged,
            onFocusBehaviourChanged = viewModel::onFocusBehaviourChanged,
            onEqualizerChanged = viewModel.onEqualizerChanged,
            onStartupModeChanged = viewModel::onStartupModeChanged,
            onAutoAdvanceSeriesChanged = viewModel::onAutoAdvanceSeriesChanged,
            onHeadsetButtonRoutingChanged = viewModel.onHeadsetButtonRoutingChanged,
            onLockPlayingHeadsetChanged = viewModel.onLockPlayingHeadsetChanged,
            onSonyTapDetectionChanged = viewModel.onSonyTapDetectionChanged,
            onManageDownloads = onManageDownloads,
        ),
        onNavigateUp = onNavigateUp,
        modifier = modifier,
        appUpdate = {
            AppUpdateRow()
            LoopboundUpdateSettings()
            CompanionLinkSetting()
        },
        externalActions = { ExternalPlaybackActionsSetting() },
        openPlayback = openPlayback,
        onOpenPlaybackHandled = onOpenPlaybackHandled,
    )
}

/** SET-002: one saved category selection shared by touch and navigation controls. */
@Composable
fun SettingsScreen(
    uiState: SettingsUiState,
    serverTab: ServerTabInputs,
    sleepTimerActions: SleepTimerSettingsActions,
    playbackActions: PlaybackSettingsActions,
    onNavigateUp: () -> Unit,
    modifier: Modifier = Modifier,
    launcherIcon: LauncherIcon = LauncherIcon.Default,
    onLauncherIconChanged: (LauncherIcon) -> Unit = {},
    devices: DeviceSettingsActions = DeviceSettingsActions(),
    appearance: AppearanceUiState = AppearanceUiState(),
    appearanceActions: AppearanceActions = AppearanceActions(),
    sleepScheduleActions: SleepScheduleSettingsActions = SleepScheduleSettingsActions(),
    // AUTH-004 — debug only, and defaulted so `SettingsScreen` stays a pure function its tests can
    // render without a ViewModel (PRODUCT_SPEC 16.4).
    recovery: RecoveryTestInputs = RecoveryTestInputs(),
    appUpdate: @Composable () -> Unit = {},
    externalActions: @Composable () -> Unit = {},
    openPlayback: Boolean = false,
    onOpenPlaybackHandled: () -> Unit = {},
) {
    val pagerState = rememberPagerState(pageCount = { SettingsTab.entries.size })
    LaunchedEffect(openPlayback) {
        if (openPlayback) {
            pagerState.requestScrollToPage(SettingsTab.Playback.ordinal)
            onOpenPlaybackHandled()
        }
    }
    val selectCategory: (Int) -> Unit = { page -> pagerState.requestScrollToPage(page) }
    val wide = windowWidth().hasRoomForTwoPanes
    // Read here rather than in the tab: a `LazyListScope` builder is not a composable, and the swatches
    // need to know which ground they are previewing themselves against.
    val systemIsDark = isSystemInDarkTheme()
    val overspill = rememberEdgeOverspill(onPulledPastStart = onNavigateUp)
    // The header's own blur source, and it must be *this* one rather than the app-wide state the mini
    // player uses. A haze effect that is a descendant of its own source draws nothing, and the header is
    // inside the navigation graph the app-wide source covers — the trap that made the navigation capsule
    // invisible when it was first built.
    val headerHaze = remember { HazeState() }
    Scaffold(
        modifier = modifier.fillMaxSize(),
        /*
         * PRODUCT_SPEC SET-002 — transparent so the app's backdrop shows through.
         *
         * `Scaffold` paints its container over everything beneath it, so the gradient drawn behind the
         * navigation graph would be covered here and the glass cards would be frosting an opaque surface
         * — a blur of one flat colour, which is that same flat colour.
         */
        containerColor = Color.Transparent,
        // ...and the content colour said explicitly, because a transparent container has no
        // pair in the scheme and Material's fallback for that is literally black. See
        // `glassContentColor`, and the device report that found it.
        contentColor = glassContentColor(),
        topBar = {
            Column(
                modifier = Modifier
                    .systemGlass(
                        state = headerHaze,
                        backgroundColor = MaterialTheme.colorScheme.surface,
                        shape = RectangleShape,
                    )
                    .statusBarsPadding(),
            ) {
                SettingsTitleBar(onNavigateUp = onNavigateUp)
                if (!wide) {
                    SettingsCategoryTabs(
                        selectedPage = pagerState.currentPage,
                        position = pagerState.currentPage + pagerState.currentPageOffsetFraction,
                        onSelect = selectCategory,
                    )
                }
            }
        },
    ) { innerPadding ->
        val topInset = innerPadding.calculateTopPadding()
        val startInset = innerPadding.calculateStartPadding(LocalLayoutDirection.current)
        val endInset = innerPadding.calculateEndPadding(LocalLayoutDirection.current)
        val paneWidth = windowSize().width - startInset - endInset - if (wide) SettingsRailWidth else 0.dp
        val gutter = ((paneWidth - READING_WIDTH) / 2).coerceAtLeast(PAGE_EDGE_INSET)
        val gestureModifier = if (wide) Modifier else Modifier.nestedScroll(overspill.connection)
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = startInset, end = endInset, bottom = innerPadding.calculateBottomPadding())
                .then(gestureModifier)
                .reportsBackdropScroll()
                .hazeSource(state = headerHaze),
        ) {
            if (wide) {
                SettingsCategoryRail(
                    selectedPage = pagerState.currentPage,
                    onSelect = selectCategory,
                    topInset = topInset,
                )
            }
            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .offset { IntOffset(x = overspill.offsetPx.roundToInt(), y = 0) },
                userScrollEnabled = !wide,
                overscrollEffect = null,
                beyondViewportPageCount = 1,
                key = { page -> SettingsTab.entries[page].name },
            ) { page ->
                val tab = SettingsTab.entries[page]
                LazyColumn(
                    modifier = Modifier.fillMaxSize().offscreenPage(isCurrent = page == pagerState.currentPage),
                    // The list draws beneath the glass and can scroll clear of the mini player.
                    contentPadding = PaddingValues(
                        start = gutter,
                        top = topInset,
                        end = gutter,
                        bottom = 24.dp + playerChromeClearance(),
                    ),
                ) {
                    when (tab) {
                        SettingsTab.Appearance -> appearanceTab(
                            // The theme's own answer where it has one, and the device's where it does
                            // not. The swatches preview themselves against the ground the reader is
                            // actually on, and `AppTheme.System` cannot say which that is.
                            state = appearance.copy(isDark = appearance.theme.isDark ?: systemIsDark),
                            actions = appearanceActions,
                        )

                        SettingsTab.Playback -> {
                            item { TabHeading(text = stringResource(R.string.settings_tab_playback)) }
                            playbackTab(
                                settings = uiState.playback,
                                libraries = uiState.libraries,
                                actions = playbackActions,
                                networkPolicy = uiState.networkPolicy,
                                housekeeping = uiState.housekeeping,
                            )
                            // PRODUCT_SPEC PLAY-008 — the sleep timer's own tab is gone; this is it.
                            sleepTimerTab(
                                settings = uiState.sleepTimer,
                                history = uiState.sleepTimerHistory,
                                actions = sleepTimerActions,
                            )
                            sleepScheduleSection(
                                settings = uiState.sleepTimer.schedule,
                                actions = sleepScheduleActions,
                            )
                            devicesSection(devices)
                            item(key = "external-playback-actions") { externalActions() }
                        }

                        SettingsTab.Server -> {
                            item { TabHeading(text = stringResource(R.string.settings_tab_server)) }
                            serverTab(uiState, serverTab)
                        }

                        SettingsTab.About -> aboutTab(
                            uiState = uiState,
                            launcherIcon = launcherIcon,
                            onLauncherIconChanged = onLauncherIconChanged,
                            recovery = recovery,
                            appUpdate = appUpdate,
                        )
                    }
                }
            }
        }
    }
}

/** PRODUCT_SPEC SET-002 — which server, and which of its libraries. */
private fun LazyListScope.serverTab(uiState: SettingsUiState, inputs: ServerTabInputs) {
    item { SectionHeader(text = stringResource(R.string.settings_section_server)) }
    uiState.server?.let { server -> serverInfoRows(server) }
    item(key = "server-pair-tv") {
        if (supportsTvPairingFrom(LocalConfiguration.current.uiMode)) {
            val context = LocalContext.current
            ActionRow(label = stringResource(R.string.pair_tv_title), onClick = {
                context.startActivity(Intent(context, PairTvActivity::class.java))
            })
        }
    }

    // PRODUCT_SPEC 5.1 / USER-001 — who is signed in, what they may do, and the administrators-only screen.
    accountSection(inputs.account, inputs.onManageServerUsers)

    // AUTH-005 / 3.3 — the passcode lock belongs to the **Profiles** group, beside the account
    // it protects rather than under Appearance with the things that only change how the app looks.
    profileLockSection(inputs.lock, inputs.lockPreferences, inputs.lockActions, inputs.lockMessage)

    item { SectionHeader(text = stringResource(R.string.settings_section_libraries)) }
    if (uiState.libraries.isEmpty()) {
        item { Hint(text = stringResource(R.string.settings_libraries_empty)) }
    } else {
        items(uiState.libraries, key = { it.id.value }) { library ->
            LibraryRow(
                library = library,
                isDefault = library.id == uiState.defaultLibraryId,
                onToggled = { isDefault -> inputs.onDefaultLibraryChanged(library.id.takeIf { isDefault }) },
            )
        }
        item { Hint(text = stringResource(R.string.settings_default_library_hint)) }
    }
}

/**
 * PRODUCT_SPEC SET-002 — BookWave identity and a focused Debug toolbox.
 *
 * Previous per-device acceptance readings remain in the copyable Debug Console,
 * rather than occupying the About page.
 */
private fun LazyListScope.aboutTab(
    uiState: SettingsUiState,
    launcherIcon: LauncherIcon,
    onLauncherIconChanged: (LauncherIcon) -> Unit,
    recovery: RecoveryTestInputs,
    appUpdate: @Composable () -> Unit,
) {
    item { SectionHeader(text = stringResource(R.string.about_section_app)) }
    item { TextRow(labelRes = R.string.about_version, value = uiState.versionLabel) }
    item(key = "about-app-update") { appUpdate() }
    // Which build this is, for a report filed against it. The commit pins it to one revision; the type
    // separates a debug APK from a release one on a device where both can be installed side by side.
    item { TextRow(labelRes = R.string.about_build, value = uiState.buildLabel) }
    // And which branch it came from. This row exists because the version no longer says: the code is a
    // build counter now, so a tester holding two APKs reads the branch here rather than decoding a number.
    item { TextRow(labelRes = R.string.about_source, value = uiState.sourceLabel) }

    // PRODUCT_SPEC SET-003 — on the About tab because it is about the app's own identity rather than
    // about a server, a book or how playback behaves.
    item { SectionHeader(text = stringResource(R.string.settings_section_icon)) }
    item { LauncherIconPicker(selected = launcherIcon, onSelected = onLauncherIconChanged) }
    item { Hint(text = stringResource(R.string.settings_icon_hint)) }

    item(key = "about-advanced-diagnostics") { SettingsAdvancedDiagnostics(recovery) }
}

/** The debug authentication recovery action and its temporary feedback. */
@Immutable
data class RecoveryTestInputs(
    val onExpireAccessToken: () -> Unit = {},
    val message: String? = null,
    val onMessageShown: () -> Unit = {},
)

/**
 * PRODUCT_SPEC 6.1 step 9 — a library row is a toggle, not a destination.
 *
 * There is no library screen to open: browsing happens on the shelf, and tapping here narrows it. The
 * star says which library the app opens on, and tapping the starred one again clears the choice.
 */
@Composable
private fun LibraryRow(
    library: Library,
    isDefault: Boolean,
    onToggled: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .toggleable(value = isDefault, role = Role.Checkbox, onValueChange = onToggled)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(text = library.name, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = pluralStringResource(R.plurals.home_library_books, library.bookCount, library.bookCount),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            imageVector = if (isDefault) Icons.Filled.Star else Icons.Outlined.StarBorder,
            contentDescription = null,
            tint = if (isDefault) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
    }
}

/*
 * The tabs, in the order they appear. `ordinal` is the selected index, so the order is the order.
 *
 * Sleep sits between them deliberately: it is the only tab with a preference somebody changes more than
 * once, and About is a place you arrive at rather than pass through.
 */

/**
 * PRODUCT_SPEC ROUTE-002 — what happens when each known device connects.
 *
 * On the Playback tab rather than a tab of its own: it is a question about how playback *starts*, and it
 * sits directly under the auto-play switch it supersedes for any device listed here.
 */
private fun LazyListScope.devicesSection(devices: DeviceSettingsActions) {
    item { SectionHeader(text = stringResource(R.string.settings_section_devices)) }
    item { Hint(text = stringResource(R.string.settings_devices_hint)) }
    item { GarminDeviceCard(devices.watch) }
    if (devices.known.isEmpty()) {
        item { Hint(text = stringResource(R.string.settings_devices_empty)) }
        return
    }
    items(devices.known, key = { device -> device.id }) { device ->
        DeviceRow(
            device = device,
            onPolicyChanged = { policy -> devices.onPolicyChanged(device.id, policy) },
            onForget = { devices.onForget(device.id) },
        )
        HorizontalDivider()
    }
    // ROUTE-002: "Auto-play is best-effort and the UI states that Android/OEM background rules may
    // prevent a cold-start connection trigger." Said once, under the list, rather than on every row.
    item { Hint(text = stringResource(R.string.settings_devices_background_hint)) }
}

/**
 * The device list and the two things that can be done to a row.
 *
 * A bundle because `SettingsScreen` is at detekt's parameter limit, and because these three always travel
 * together — a list with no way to change it would be a diagnostic, not a setting.
 */
data class DeviceSettingsActions(
    val watch: GarminDeviceActions = GarminDeviceActions(),
    val known: List<KnownDevice> = emptyList(),
    val onPolicyChanged: (String, DevicePolicy) -> Unit = { _, _ -> },
    val onForget: (String) -> Unit = {},
)

/**
 * PRODUCT_SPEC SET-002 / USER-001 — what the Server tab needs beyond [SettingsUiState].
 *
 * A bundle rather than three parameters, for the reason detekt's limit exists: `SettingsScreen` was already
 * at ten, and the eleventh is where an argument list stops being readable. The account travels with the two
 * callbacks because it decides whether one of them is reachable at all, and separating a permission from the
 * action it gates is how the two end up disagreeing.
 */
@Immutable
data class ServerTabInputs(
    val onDefaultLibraryChanged: (LibraryId?) -> Unit = {},
    /**
     * PRODUCT_SPEC 5.1 / 5.2 — the signed-in account, or `null` while none is active.
     *
     * The whole profile rather than an `isAdmin` boolean, which is what this used to be. The boolean could
     * only decide whether to draw a row; the profile can also say *why* the row is unusable, and a device
     * run proved that difference matters — an account with no administrator grant looked to its owner like
     * a feature that had never been built.
     */
    val account: Profile? = null,
    val onManageServerUsers: () -> Unit = {},
    /**
     * AUTH-005 — the passcode lock's state and controls.
     *
     * Carried in this bundle rather than added to `SettingsScreen`'s signature, which is already at
     * detekt's readable limit. They belong here on merit too: the lock is a property of the *account* the
     * Server tab is about.
     */
    val lock: LockSettingsUiState = LockSettingsUiState(),
    val lockPreferences: LockPreferencesUi = LockPreferencesUi(),
    val lockActions: ProfileLockActions = ProfileLockActions(),
    /** PRODUCT_SPEC 21 — what the last passcode write did, so a refusal is visible. */
    val lockMessage: LockSettingsMessage? = null,
)

/** BW-SLEEP-01 — settings writes only; playback owns eligibility and timer creation. */
data class SleepScheduleSettingsActions(
    val onEnabledChanged: (Boolean) -> Unit = {},
    val onStartChanged: (java.time.LocalTime) -> Unit = {},
    val onEndChanged: (java.time.LocalTime) -> Unit = {},
)

/**
 * BW-SLEEP-01 — the automatic window beside the existing timer defaults.
 *
 * The section deliberately offers no duration: automatic arming reuses the Default length immediately
 * above it. Compose owns no window policy and no countdown; it only projects and writes stored settings.
 */
private fun androidx.compose.foundation.lazy.LazyListScope.sleepScheduleSection(
    settings: com.example.shelfplayer.core.model.playback.SleepTimerScheduleSettings,
    actions: SleepScheduleSettingsActions,
) {
    item(key = "sleep-schedule") { SleepScheduleCard(settings, actions) }
}
