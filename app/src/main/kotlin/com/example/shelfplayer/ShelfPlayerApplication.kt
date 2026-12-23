package com.example.shelfplayer

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.example.shelfplayer.companion.CompanionLinkClient
import com.example.shelfplayer.core.common.dispatcher.ApplicationScope
import com.example.shelfplayer.core.common.log.LogCategory
import com.example.shelfplayer.core.common.log.Logger
import com.example.shelfplayer.core.common.log.info
import com.example.shelfplayer.data.auth.SessionRestorer
import com.example.shelfplayer.diagnostics.CrashReporter
import com.example.shelfplayer.domain.download.DownloadLocations
import com.example.shelfplayer.domain.download.OfflineFiles
import com.example.shelfplayer.domain.download.OfflineVerification
import com.example.shelfplayer.domain.repository.SleepTimerRepository
import com.example.shelfplayer.domain.usecase.ApplyStartupModeUseCase
import com.example.shelfplayer.domain.usecase.CleanUpDownloadsUseCase
import com.example.shelfplayer.domain.usecase.SyncAccountUseCase
import com.example.shelfplayer.download.DownloadNotificationCoordinator
import com.example.shelfplayer.feature.tvpairing.SavedTvLinks
import com.example.shelfplayer.feature.tvpairing.TvRemoteHost
import com.example.shelfplayer.garmin.GarminBridge
import com.example.shelfplayer.lock.ProcessLockWatcher
import com.example.shelfplayer.playback.AutoLibrary
import com.example.shelfplayer.playback.UnifiedDiagnosticsCapture
import com.example.shelfplayer.sync.ProcessRealtimeSyncWatcher
import com.example.shelfplayer.widget.WidgetUpdates
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import javax.inject.Inject
import android.content.res.Configuration as DeviceConfiguration

/**
 * PRODUCT_SPEC 9.4 — `:app` performs the final dependency-injection wiring.
 *
 * The session restore is launched into the injected [ApplicationScope] rather than `GlobalScope`
 * (PRODUCT_SPEC 22.10) and is deliberately not awaited: `Application.onCreate` runs on the main thread
 * and blocking it on a Keystore decryption is how an app earns a cold-start ANR. Screens observe Room and
 * the active profile, so they render as soon as there is anything to render.
 *
 * This used to seed the bundled demo library. It does not any more — the app talks to a real server now,
 * and a fixture library written into the same tables as real content would be indistinguishable from it.
 */
@HiltAndroidApp
class ShelfPlayerApplication :
    Application(),
    ImageLoaderFactory,
    Configuration.Provider {
    // LIB-004 — Coil's default Compose requests and Android Auto must use the same authenticated cache.
    @Inject
    lateinit var coverImages: dagger.Lazy<ImageLoader>

    override fun newImageLoader(): ImageLoader = coverImages.get()

    /**
     * PRODUCT_SPEC SYNC-003 — WorkManager builds our workers, so it needs a factory that can inject
     * them. The manifest removes the default initializer, because two initialisations race.
     */
    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(workerFactory).build()

    @Inject
    lateinit var sessionRestorer: SessionRestorer

    @Inject internal lateinit var companionLink: CompanionLinkClient

    @Inject internal lateinit var tvRemote: dagger.Lazy<TvRemoteHost>

    @Inject internal lateinit var tvLinks: dagger.Lazy<SavedTvLinks>

    @Inject
    @ApplicationScope
    lateinit var applicationScope: CoroutineScope

    /**
     * PRODUCT_SPEC PLAY-008 — closes sleep timers a previous process left running.
     *
     * A timer running when the app died has no recorded end, and leaving it open would make the history
     * show a timer that is not running for as long as the install lives.
     */
    @Inject
    lateinit var sleepTimers: SleepTimerRepository

    /**
     * PRODUCT_SPEC DL-001 — removes downloaded files that no manifest claims any more.
     *
     * At start-up, once, because that is the only moment at which nothing is writing to the download
     * directory. A `.part` is deliberately kept after a failure — it is what a retry resumes from — and
     * that stops being true when the manifest goes: an item deleted upstream, or a crash between the bytes
     * and the row, leaves files nothing will ever ask for and nothing else would ever find.
     */
    @Inject
    lateinit var offlineFiles: OfflineFiles

    /**
     * PRODUCT_SPEC DL-002 — the incremental verifier, and DL-006's retention pass.
     *
     * Both at start-up, in that order, and both are no-ops until they have something to do: the verifier
     * `stat`s the files a manifest claims, and the cleanup returns immediately unless the user turned a
     * retention on. Verifying first matters — a book whose files went missing must be marked incomplete
     * before anything considers deleting it, or the cleanup would remove a manifest for files that are
     * already gone and lose the record that they ever existed.
     */
    @Inject
    lateinit var verification: OfflineVerification

    @Inject
    lateinit var downloadLocations: DownloadLocations

    @Inject
    lateinit var cleanUpDownloads: CleanUpDownloadsUseCase

    @Inject
    lateinit var downloadNotifications: DownloadNotificationCoordinator

    /**
     * PRODUCT_SPEC ROUTE-003 — what opening the app does to the player.
     *
     * Here rather than in an activity or a ViewModel because "opening the app" means *this process
     * starting*. `onCreate` runs once; a ViewModel is rebuilt on every rotation and an activity's
     * `onResume` fires every time somebody comes back from a message — and a listener who paused, checked
     * a notification and returned must not find their book restarted.
     */
    @Inject
    lateinit var applyStartupMode: ApplyStartupModeUseCase

    @Inject
    lateinit var auto: AutoLibrary

    /** Issue #88 — hydrates server progress only when no local/cached startup resume candidate exists. */
    @Inject
    lateinit var syncAccount: SyncAccountUseCase

    /**
     * AUTH-005 — stamps the lock gate when the app leaves the foreground.
     *
     * Registered here because the gate follows the *process*, not any one screen, and because without it
     * the relock delay never fires at all — see `ProcessLockWatcher`.
     */
    @Inject
    lateinit var lockWatcher: ProcessLockWatcher

    /**
     * PRODUCT_SPEC LIB-001 / SYNC-002 — owns one realtime progress connection for the active profile
     * while the application process is foregrounded, independent of any screen/ViewModel lifetime.
     */
    @Inject
    lateinit var realtimeSyncWatcher: ProcessRealtimeSyncWatcher

    /**
     * Phase 2 Garmin transport is process-scoped infrastructure. It observes the existing playback/profile
     * owners and never becomes another owner of either state.
     */
    @Inject
    lateinit var garminBridge: GarminBridge

    @Inject
    internal lateinit var garminDevices: com.example.shelfplayer.garmin.GarminDeviceRepository

    /** PRODUCT_SPEC 14.4 — persists one sanitized fatal-process envelope before Android terminates us. */
    @Inject
    lateinit var crashReporter: CrashReporter

    @Inject
    lateinit var logger: Logger

    @Inject
    lateinit var unifiedDiagnostics: UnifiedDiagnosticsCapture

    override fun onCreate() {
        super.onCreate()
        widgetUpdates.startIfInstalled()
        unifiedDiagnostics.restoreOptInAfterProcessRestart()
        crashReporter.install()
        logger.info(LogCategory.App, "Application started")
        lockWatcher.attach(this)
        if (!BuildConfig.BOOKWAVE_COMPANION) {
            applicationScope.launch { tvLinks.get().pruneRemovedProfiles() }
            val mode = resources.configuration.uiMode and DeviceConfiguration.UI_MODE_TYPE_MASK
            if (mode == DeviceConfiguration.UI_MODE_TYPE_TELEVISION) tvRemote.get().start()
        }
        realtimeSyncWatcher.attach(this)
        garminBridge.start()
        garminDevices.start()
        downloadNotifications.start(applicationScope)
        // ApplicationExitInfo is a system-service read, so it does not belong on Application.onCreate's
        // main thread. The uncaught-exception handler above is already active while this runs.
        applicationScope.launch {
            crashReporter.capturePreviousExit()
        }
        applicationScope.launch {
            if (BuildConfig.BOOKWAVE_COMPANION) companionLink.start()
            sessionRestorer.restoreActiveSession()
            // PRODUCT_SPEC ROUTE-003 / Issue #88 — a valid local remembered book stays authoritative. Only a
            // cache miss pays for the cheap account reconcile that can hydrate another-device/server progress.
            val lastPlayed = auto.lastPlayedAfter {
                syncAccount()
                Unit
            }
            applyStartupMode(lastPlayed?.id)
        }
        applicationScope.launch {
            sleepTimers.closeOrphanedSessions()
        }
        applicationScope.launch {
            offlineFiles.sweepOrphans()
            verification.verifyManifests()
            // No book id: nothing is playing at process start, so the "never the playing book" rule has
            // nothing to exclude. A cleanup that ran mid-session would need one.
            cleanUpDownloads()
        }
        applicationScope.launch {
            // #20: mount/unmount changes are transient storage facts. Re-run the cheap manifest verifier
            // after each change; unavailable known owners are skipped, while a reinserted card becomes
            // eligible for verification immediately without changing the durable manifest first.
            downloadLocations.observeAvailableVolumeUuids().drop(1).collect {
                verification.verifyManifests()
            }
        }
    }

    @Inject internal lateinit var widgetUpdates: WidgetUpdates
}
