package com.example.shelfplayer.playback

import android.os.Looper
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.ServerId
import com.example.shelfplayer.core.model.library.Chapter
import com.example.shelfplayer.core.model.library.PlayableTrack
import com.example.shelfplayer.core.model.library.PlaybackSession
import com.example.shelfplayer.core.model.playback.PlaybackEvent
import com.example.shelfplayer.core.model.playback.PlaybackSettings
import com.example.shelfplayer.core.model.playback.PlaybackSpeed
import com.example.shelfplayer.core.model.playback.SessionProgress
import com.example.shelfplayer.core.model.playback.SyncOutcome
import com.example.shelfplayer.core.model.playback.SyncTrigger
import com.example.shelfplayer.domain.lock.ProfileActivationGuard
import com.example.shelfplayer.domain.lock.ProfileLockGate
import com.example.shelfplayer.domain.lock.ProfileLockGuard
import com.example.shelfplayer.domain.repository.BookChangeClose
import com.example.shelfplayer.domain.repository.LibraryRepository
import com.example.shelfplayer.domain.repository.PlaybackHistoryRepository
import com.example.shelfplayer.domain.repository.PlaybackOpenOwner
import com.example.shelfplayer.domain.repository.PlaybackRepository
import com.example.shelfplayer.domain.repository.PlaybackSettingsRepository
import com.example.shelfplayer.domain.repository.ProfileRepository
import com.example.shelfplayer.domain.usecase.ObserveHomeShelvesUseCase
import com.example.shelfplayer.domain.usecase.OpenPlaybackSessionUseCase
import com.example.shelfplayer.domain.usecase.RenewProfileSessionUseCase
import com.example.shelfplayer.domain.usecase.RequireProfileReauthenticationUseCase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

/** PLAY-001 / PLAY-005 / AUTH-002. A PIN relock does not change the active profile generation. */
@OptIn(ExperimentalCoroutinesApi::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class PhoneBookRelockTest {
    @Test
    fun `immediate speed selection is saved for the newly installed book`() = runTest {
        Phone(this).use { phone ->
            phone.attachOriginal()
            phone.changeSpeed(refresh = false)
        }
    }

    @Test
    fun `speed selection after controller refresh still targets the installed book`() = runTest {
        Phone(this).use { phone ->
            phone.attachOriginal()
            phone.changeSpeed(refresh = true)
        }
    }

    @Test
    fun `Open Player keeps an explicitly paused book paused after Stop`() = runTest {
        Phone(this).use { phone ->
            phone.attachOriginal()
            phone.stopThenOpenPlayer(pauseFirst = true)
        }
    }

    @Test
    fun `a replacement survives a settled Stop on the previous book`() = runTest {
        Phone(this).use { phone ->
            phone.attachOriginal()
            phone.queuedStop(settled = true)
        }
    }

    @Test
    fun `a new shelf tap on the same book waits for the rewind to sync`() = runTest {
        Phone(this).use { phone ->
            phone.attachOriginal()
            phone.repeatBookDuringClose()
        }
    }

    @Test
    fun `a controller browse request waits for the same book pause before preparing its queue`() = runTest {
        Phone(this).use { phone ->
            phone.attachOriginal()
            phone.repeatBookDuringClose(browse = true)
        }
    }

    @Test
    fun `Open Player immediately after Stop restores a paused book before controller refresh`() = runTest {
        Phone(this).use { phone ->
            phone.attachOriginal()
            phone.stopThenOpenPlayer(refresh = false)
        }
    }

    @Test
    fun `Open Player after Stop cannot inherit Play from the empty queue`() = runTest {
        Phone(this).use { phone ->
            phone.attachOriginal()
            phone.stopThenOpenPlayer()
        }
    }

    @Test
    fun `a named Stop finishes before a replacement can start on the same player`() = runTest {
        Phone(this).use { phone ->
            phone.attachOriginal()
            phone.queuedStop()
        }
    }

    @Test
    fun `immediate skip starts at the new position and records history for the installed book`() = runTest {
        Phone(this, seekable = true).use { phone ->
            phone.attachOriginal()
            phone.immediateSkip(refresh = false)
        }
    }

    @Test
    fun `skip after controller refresh uses the same position and history owner`() = runTest {
        Phone(this, seekable = true).use { phone ->
            phone.attachOriginal()
            phone.immediateSkip(refresh = true)
        }
    }

    @Test
    fun `an unlocked start moves both the player and the next interval write to the new book`() = runTest {
        Phone(this).use { phone ->
            phone.attachOriginal()
            assertIs<AppResult.Success<Unit>>(phone.selectReplacement())
            phone.assertCurrent(REPLACEMENT)
            assertEquals(listOf(ORIGINAL.id), phone.closed)
            assertEquals(listOf(REPLACEMENT.id to true), phone.resolutions)
        }
    }

    @Test
    fun `a PIN relock during lookup keeps the original session open and syncing`() = runTest {
        Phone(this, Relock.DuringLookup).use { phone ->
            phone.assertRefusedReplacement()
        }
    }

    @Test
    fun `a PIN relock during the final profile read discards the prepared replacement`() = runTest {
        Phone(this, Relock.AfterCheckpoint).use { phone ->
            phone.assertRefusedReplacement()
            assertEquals(listOf(REPLACEMENT.id to false), phone.resolutions)
        }
    }

    @Test
    fun `TV status sees the accepted transfer before the controller receives its next event`() = runTest {
        Phone(this).use { phone ->
            phone.attachOriginal()
            phone.checkImmediateTransferStatus()
        }
    }

    @Test
    fun `a command for the previous book cannot stop its replacement before controller refresh`() = runTest {
        Phone(this).use { phone ->
            phone.attachOriginal()
            phone.rejectStaleStop()
        }
    }

    @Test
    fun `a profile switch installs its requested book paused when the player is empty`() = runTest {
        Phone(this).use { phone ->
            phone.armEmptyPlayer()
        }
    }

    @Test
    fun `a paused startup arm cannot displace a book the controller has yet to observe`() = runTest {
        Phone(this).use { phone ->
            phone.attachOriginal()
            phone.armBeforeRefresh()
        }
    }

    @Test
    fun `an earlier speed reset cannot change the new book after the repository resumes`() = runTest {
        Phone(this).use { phone ->
            phone.attachOriginal()
            phone.delayedSpeedReset()
        }
    }

    @Test
    fun `chapter commands use the installed book and ignore a selection from the old book`() = runTest {
        Phone(this, seekable = true).use { phone ->
            phone.attachOriginal()
            phone.checkChapters()
        }
    }

    @Test
    fun `named Pause and local toggle pause the installed book before controller refresh`() = runTest {
        Phone(this).use { phone ->
            phone.attachOriginal()
            phone.pauseInstalled()
        }
        Phone(this).use { phone ->
            phone.attachOriginal()
            phone.toggleInstalled()
        }
    }

    private enum class Relock { DuringLookup, AfterCheckpoint }

    private class Phone(private val scope: TestScope, private val relock: Relock? = null, seekable: Boolean = false) :
        AutoCloseable {
        private val service = Robolectric.buildService(PlaybackService::class.java).get()
        private val fixture = PlaybackServiceCommandContinuityFixture(scope, service = service).apply {
            seekableTestSource = seekable
        }
        private val context = RuntimeEnvironment.getApplication()
        private val gate = ProfileLockGate(service.clock)
        private val live = LivePlaybackSession()
        private val mediaSession: MediaLibrarySession
        private val reached = CompletableDeferred<Unit>()
        private val resume = CompletableDeferred<Unit>()
        private var holdFirstClose = false
        private val releaseClose = CompletableDeferred<Unit>()
        private var opens = 0
        private var checkpointStored = false
        private val sent = mutableListOf<Pair<String, Duration>>()
        val closed = mutableListOf<String>()
        val resolutions = mutableListOf<Pair<String, Boolean>>()

        private suspend fun waitForRelock(point: Relock) {
            if (point != relock || reached.isCompleted) return
            reached.complete(Unit)
            resume.await()
        }

        private val profiles = object : ProfileRepository by unusedPlaybackDependency<ProfileRepository>() {
            override suspend fun activeProfileId(): ProfileId {
                if (checkpointStored) {
                    waitForRelock(Relock.AfterCheckpoint)
                }
                return OWNER.profileId
            }

            override fun activeProfileGeneration() = OWNER.generation
            override fun stableActiveProfileGeneration() = OWNER.generation
        }
        private val repository = object : PlaybackRepository by unusedPlaybackDependency<PlaybackRepository>() {
            override suspend fun recordPosition(
                bookId: LibraryItemId,
                position: Duration,
                duration: Duration,
                owner: ProfileId?,
            ) = AppResult.Success(Unit)

            override suspend fun openSession(
                owner: PlaybackOpenOwner,
                bookId: LibraryItemId,
            ): AppResult<PlaybackSession> {
                assertEquals(OWNER, owner)
                assertEquals(REPLACEMENT.bookId, bookId)
                waitForRelock(Relock.DuringLookup)
                opens++
                if (opens == 1) {
                    return AppResult.Success(REPLACEMENT)
                }
                val latest = sent.lastOrNull { it.first == REPLACEMENT.id }?.second ?: REPLACEMENT.startAt
                return AppResult.Success(REPLACEMENT.copy(id = "reopened", startAt = latest))
            }
        }
        private val sessions = object : TestSessionSyncRepository() {
            override suspend fun openSession(session: PlaybackSession, startedAt: Instant) =
                AppResult.Success(session.id)

            override suspend fun checkpointForChange(
                sessionId: String,
                progress: SessionProgress,
                updatedAt: Instant,
            ): AppResult<BookChangeClose> {
                if (!holdFirstClose) {
                    assertEquals(ORIGINAL.id, sessionId)
                }
                val checkpoint = super.checkpointForChange(sessionId, progress, updatedAt)
                checkpointStored = true
                return checkpoint
            }

            override suspend fun resolvePreparation(sessionId: String, installed: Boolean) {
                resolutions += sessionId to installed
            }

            override suspend fun closeSession(
                sessionId: String,
                progress: SessionProgress,
                updatedAt: Instant,
                trigger: SyncTrigger,
            ): AppResult<SyncOutcome> {
                closed += sessionId
                if (holdFirstClose && sessionId == ORIGINAL.id) releaseClose.await()
                return AppResult.Success(SyncOutcome.Accepted)
            }

            override suspend fun syncOpenSession(
                sessionId: String,
                progress: SessionProgress,
                updatedAt: Instant,
                trigger: SyncTrigger,
            ): AppResult<SyncOutcome> {
                sent += sessionId to progress.position
                return AppResult.Success(SyncOutcome.Accepted)
            }
        }
        private val library = playbackDependencyProxy<LibraryRepository> { flowOf(null) }
        private var savedSpeedBook: LibraryItemId? = null
        private val resetting = CompletableDeferred<Unit>()
        private val allowReset = CompletableDeferred<Unit>()
        private val jumps = mutableListOf<Jump>()
        private val unusedSettings = unusedPlaybackDependency<PlaybackSettingsRepository>()
        private val settings = object : PlaybackSettingsRepository by unusedSettings {
            override fun observeSettings() = flowOf(PlaybackSettings.Default)
            override suspend fun speedFor(bookId: LibraryItemId): PlaybackSpeed {
                if (bookId != ORIGINAL.bookId) return PlaybackSpeed.Normal
                resetting.complete(Unit)
                allowReset.await()
                return PlaybackSpeed.of(1.75f)
            }
            override suspend fun setSpeedFor(bookId: LibraryItemId, speed: PlaybackSpeed?): AppResult<Unit> {
                savedSpeedBook = bookId
                return AppResult.Success(Unit)
            }
        }
        private val unusedHistory = unusedPlaybackDependency<PlaybackHistoryRepository>()
        private val history = object : PlaybackHistoryRepository by unusedHistory {
            override suspend fun record(
                bookId: LibraryItemId,
                event: PlaybackEvent,
                from: Duration?,
                to: Duration,
                detail: Duration?,
                at: Instant?,
                owner: ProfileId?,
            ) {
                if (from != null) jumps += Jump(bookId, owner, event, from, to)
            }
        }
        private val opener = OpenPlaybackSessionUseCase(
            profiles,
            repository,
            library,
            RenewProfileSessionUseCase(unusedPlaybackDependency()),
            RequireProfileReauthenticationUseCase(unusedPlaybackDependency()),
        )
        private val sync = SessionSyncCoordinator(
            sessions,
            service.resumeBaseline,
            service.clock,
            service.logger,
            volumeEffects = service.volumeEffects,
            applicationScope = scope.backgroundScope,
            mainDispatcher = service.mainDispatcher,
        )
        private val changes = BookChanges(
            service.sleepTimer,
            sync,
            AutoRewindController(settings, service.clock, history, service.logger, scope.backgroundScope),
            service.resumeBaseline,
            service.resumeFreshness,
            ListeningHistoryRecorder(history),
        )
        private val controller = PlaybackController(
            SessionConnector(context, service.logger, live),
            live,
            repository,
            opener,
            profiles,
            changes,
            settings,
            history,
            service.audioOutputs,
            service.logger,
            scope.backgroundScope,
            service.mainDispatcher,
        )

        init {
            // LibraryCallback captures the guard when it is constructed, just as it does in onCreate.
            service.lock = ProfileLockGuard { !gate.isUnlocked(OWNER.profileId) }
            service.auto = AutoLibrary(
                context = context,
                profiles = profiles,
                library = library,
                downloads = unusedPlaybackDependency(),
                rememberedBooks = unusedPlaybackDependency(),
                homeShelves = ObserveHomeShelvesUseCase(profiles, library, service.mainDispatcher),
                activation = ProfileActivationGuard { true },
                artwork = AutoArtwork.None,
                preferences = AutoTestPreferences(),
            )
            service.coldResumeStartPosition = ColdResumeStartPosition(DisabledColdResumeDiagnostic())
            service.sessionSync = sync
            service.bookChanges = changes
            service.playbackRepository = repository
            service.openPlaybackSession = opener
            service.playbackSettings = settings
            service.history = history
            service.resumeFreshness.attach(fixture.player)
            mediaSession = MediaLibrarySession.Builder(context, fixture.forwarding, fixture.libraryCallback()).build()
            service.setPlaybackField("session", mediaSession)
            live.publish(mediaSession, service.controllerQueueResolution)
        }

        suspend fun attachOriginal() {
            gate.grant(OWNER.profileId, Duration.ZERO)
            val queue = MediaItems.queueFor(ORIGINAL, OWNER.generation)
            fixture.player.setMediaItem(queue.item, queue.startPositionMs)
            // Use Automatic here. The continuity fixture otherwise simulates an unavailable locked headset.
            fixture.configureNoManualGuard()
            sync.attach(fixture.player, fixture::commandGeneration) { it.bookPosition() }
            sync.onSessionOpened(ORIGINAL)
            scope.backgroundScope.launch { controller.observeExistingSessions() }
            pumpUntil { controller.state.value.bookId == ORIGINAL.bookId }
            assertCurrent(ORIGINAL)
        }

        suspend fun checkImmediateTransferStatus() {
            val transfer = controller.system.receiveFromPhone(OWNER, REPLACEMENT.bookId, { true }) {
                REPLACEMENT.startAt
            }
            assertIs<AppResult.Success<Unit>>(transfer)
            val status = controller.system.existingPlayback()
            assertEquals(REPLACEMENT.bookId, status.bookId)
            assertEquals(REPLACEMENT.startAt, status.position)
            assertTrue(status.playWhenReady)
        }

        suspend fun changeSpeed(refresh: Boolean) {
            assertIs<AppResult.Success<Unit>>(controller.play(REPLACEMENT.bookId))
            if (refresh) pumpUntil { controller.state.value.bookId == REPLACEMENT.bookId }
            controller.setSpeed(PlaybackSpeed.of(1.5f))
            pumpUntil { fixture.player.playbackParameters.speed == 1.5f }
            assertEquals(REPLACEMENT.bookId.value, fixture.player.currentMediaItem?.mediaId)
            assertEquals(REPLACEMENT.bookId, savedSpeedBook)
        }

        suspend fun delayedSpeedReset() {
            controller.clearSpeedOverride()
            pumpUntil { resetting.isCompleted }
            assertEquals(ORIGINAL.bookId, savedSpeedBook)
            assertIs<AppResult.Success<Unit>>(controller.play(REPLACEMENT.bookId))
            pumpUntil { controller.state.value.bookId == REPLACEMENT.bookId }
            allowReset.complete(Unit)
            scope.runCurrent()
            shadowOf(Looper.getMainLooper()).idle()
            scope.runCurrent()
            assertEquals(1f, fixture.player.playbackParameters.speed)
            assertEquals(PlaybackSpeed.Normal, controller.state.value.speed)
        }

        suspend fun checkChapters() {
            assertIs<AppResult.Success<Unit>>(controller.play(REPLACEMENT.bookId))
            controller.skipToNextChapter()
            scope.runCurrent()
            assertEquals(60.seconds, fixture.player.bookPosition())
            controller.seekToChapter(ORIGINAL.chapters.first())
            scope.runCurrent()
            assertEquals(60.seconds, fixture.player.bookPosition())
            val expected = Jump(REPLACEMENT.bookId, OWNER.profileId, PlaybackEvent.Chapter, 30.seconds, 60.seconds)
            assertEquals(listOf(expected), jumps)
        }

        suspend fun immediateSkip(refresh: Boolean) {
            assertIs<AppResult.Success<Unit>>(controller.play(REPLACEMENT.bookId))
            if (refresh) pumpUntil { controller.state.value.bookId == REPLACEMENT.bookId }
            assertEquals(REPLACEMENT.bookId.value, fixture.player.currentMediaItem?.mediaId)
            assertEquals(30.seconds, fixture.player.bookPosition())
            val media = controller.playbackField<androidx.media3.session.MediaController>("controller")
            assertTrue(media.isCommandAvailable(androidx.media3.common.Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
            val before = controller.state.value.position
            val generation = fixture.commandGeneration()
            controller.skipBy(10.seconds)
            pumpUntil { fixture.commandGeneration() != generation }
            assertEquals(REPLACEMENT.bookId.value, fixture.player.currentMediaItem?.mediaId)
            assertEquals(40.seconds, fixture.player.bookPosition(), "controller started at $before")
            pumpUntil { jumps.isNotEmpty() }
            val expected = Jump(REPLACEMENT.bookId, OWNER.profileId, PlaybackEvent.Skip, 30.seconds, 40.seconds)
            assertEquals(listOf(expected), jumps)
        }

        suspend fun stopThenOpenPlayer(pauseFirst: Boolean = false, refresh: Boolean = true) {
            service.metrics = PlaybackMetricsRecorder(service.clock)
            fixture.installServiceContinuityCallbacks()
            fixture.player.playWhenReady = true
            pumpUntil { controller.state.value.playWhenReady }
            if (pauseFirst) {
                fixture.player.pause()
                pumpUntil { !controller.state.value.playWhenReady }
            }
            controller.stop()
            if (refresh) {
                pumpUntil { controller.state.value.bookId == null && fixture.player.currentMediaItem == null }
            } else {
                scope.runCurrent()
                val media = controller.playbackField<androidx.media3.session.MediaController>("controller")
                assertEquals(ORIGINAL.bookId.value, media.currentMediaItem?.mediaId)
                assertEquals(null, fixture.player.currentMediaItem)
            }
            assertEquals(null, controller.system.existingPlayback().bookId)
            val prepares = fixture.rawPrepareCalls
            fixture.queueMutationIntents.clear()
            val result = controller.system.open(REPLACEMENT.bookId, OWNER, startPlaying = false) { true }
            assertIs<AppResult.Success<Unit>>(result)
            assertEquals(REPLACEMENT.bookId.value, fixture.player.currentMediaItem?.mediaId)
            pumpUntil { controller.state.value.bookId == REPLACEMENT.bookId }
            assertEquals(listOf(false), fixture.queueMutationIntents, "Pause must precede the raw queue write")
            assertTrue(fixture.rawPrepareCalls > prepares)
            assertFalse(fixture.player.playWhenReady, "Open Player prepared a book with Play still requested")
        }

        suspend fun toggleInstalled() {
            assertIs<AppResult.Success<Unit>>(controller.play(REPLACEMENT.bookId))
            assertTrue(fixture.player.playWhenReady)
            // The fixture has no audio file. Report READY while the real controller still shows paused A.
            fixture.reportedIsPlaying = true
            scope.advanceTimeBy(1.seconds)
            val media = controller.playbackField<androidx.media3.session.MediaController>("controller")
            assertEquals(ORIGINAL.bookId.value, media.currentMediaItem?.mediaId)
            assertFalse(media.isPlaying)
            assertEquals(REPLACEMENT.bookId, controller.state.value.bookId)
            assertTrue(controller.state.value.isPlaying)
            assertFalse(controller.state.value.isLoading)

            controller.togglePlayPause()
            scope.runCurrent()
            shadowOf(Looper.getMainLooper()).idle()
            scope.runCurrent()
            assertFalse(fixture.player.playWhenReady, "Tapping the visible Pause button must pause the new book")
            assertEquals(REPLACEMENT.bookId.value, fixture.player.currentMediaItem?.mediaId)
        }

        suspend fun pauseInstalled() {
            assertIs<AppResult.Success<Unit>>(controller.play(REPLACEMENT.bookId))
            assertTrue(fixture.player.playWhenReady)
            val paused = controller.system.controlExistingBook(
                OWNER,
                REPLACEMENT.bookId,
                ExistingPlaybackAction.Pause,
            ) {
                true
            }
            assertTrue(paused)
            assertFalse(fixture.player.playWhenReady)
            assertEquals(REPLACEMENT.bookId.value, fixture.player.currentMediaItem?.mediaId)
        }

        suspend fun queuedStop(settled: Boolean = false) {
            val stopped = controller.system.controlExistingBook(OWNER, ORIGINAL.bookId, ExistingPlaybackAction.Stop) {
                true
            }
            assertTrue(stopped)
            assertEquals(null, fixture.player.currentMediaItem, "The named Stop must clear its own queue immediately")
            if (settled) pumpUntil { controller.state.value.bookId == null }
            // The TV UI opens the next book through SystemAccess. Authorization succeeds in this fixture.
            val result = controller.system.open(REPLACEMENT.bookId, OWNER, startPlaying = true) { true }
            assertIs<AppResult.Success<Unit>>(result)
            assertEquals(REPLACEMENT.bookId.value, fixture.player.currentMediaItem?.mediaId)
            pumpUntil { controller.state.value.bookId == REPLACEMENT.bookId }
            // Drain the earlier command callbacks after the new installation has become visible.
            shadowOf(Looper.getMainLooper()).idle()
            scope.runCurrent()
            assertEquals(REPLACEMENT.bookId.value, fixture.player.currentMediaItem?.mediaId)
            assertTrue(fixture.player.playWhenReady)
        }

        suspend fun repeatBookDuringClose(browse: Boolean = false) {
            holdFirstClose = true
            assertIs<AppResult.Success<Unit>>(selectReplacement())
            pumpUntil { closed.contains(ORIGINAL.id) && controller.state.value.bookId == REPLACEMENT.bookId }
            fixture.player.pause()
            fixture.player.seekTo(15_000L)
            pumpUntil { controller.state.value.position == 15.seconds }
            val pause = scope.backgroundScope.async { sync.sync(SyncTrigger.Paused) }
            scope.runCurrent()
            if (browse) {
                val resolver = service.controllerQueueResolution
                val claim = resolver.capture()
                val prepared = scope.backgroundScope.async {
                    resolver.prepareForRequest(claim, REPLACEMENT.bookId, startAt = null)
                }
                scope.runCurrent()
                val earlyLookups = opens
                releaseClose.complete(Unit)
                pumpUntil { pause.isCompleted && prepared.isCompleted }
                assertTrue(pause.await())
                assertEquals(1, earlyLookups)
                assertEquals(15_000L, prepared.await()?.queue?.startPositionMs)
                return
            }
            val reopen = scope.backgroundScope.async { controller.play(REPLACEMENT.bookId) }
            scope.runCurrent()
            assertFalse(reopen.isCompleted)
            releaseClose.complete(Unit)
            pumpUntil { pause.isCompleted && reopen.isCompleted }
            assertTrue(pause.await())
            assertEquals(2, opens)
            assertTrue(sent.contains(REPLACEMENT.id to 15.seconds))
            assertIs<AppResult.Success<Unit>>(reopen.await())
            assertEquals(15.seconds, fixture.player.bookPosition())
        }

        suspend fun rejectStaleStop() {
            assertIs<AppResult.Success<Unit>>(controller.play(REPLACEMENT.bookId))
            val stopped = controller.system.controlExistingBook(OWNER, ORIGINAL.bookId, ExistingPlaybackAction.Stop) {
                true
            }
            assertFalse(stopped)
            assertEquals(REPLACEMENT.bookId.value, fixture.player.currentMediaItem?.mediaId)
        }

        suspend fun armEmptyPlayer() {
            attachOriginal()
            fixture.player.clearMediaItems()
            pumpUntil { controller.state.value.bookId == null }
            val result = controller.armForProfile(REPLACEMENT.bookId, OWNER.profileId, OWNER.generation)
            assertIs<AppResult.Success<Unit>>(result)
            pumpUntil { resolutions.isNotEmpty() || fixture.player.currentMediaItem != null }
            assertEquals(REPLACEMENT.bookId.value, fixture.player.currentMediaItem?.mediaId)
            assertEquals(REPLACEMENT.startAt, fixture.player.bookPosition())
            assertFalse(fixture.player.playWhenReady)
            assertEquals(0, fixture.rawPlayCalls)
            assertEquals(listOf(REPLACEMENT.id to true), resolutions)
        }

        suspend fun armBeforeRefresh() {
            fixture.player.clearMediaItems()
            pumpUntil { controller.state.value.bookId == null }
            val queue = MediaItems.queueFor(ORIGINAL, OWNER.generation)
            fixture.player.setMediaItem(queue.item, queue.startPositionMs)
            controller.arm(REPLACEMENT.bookId)
            assertTrue(closed.isEmpty())
            assertCurrent(ORIGINAL)
        }

        suspend fun selectReplacement(): AppResult<Unit> {
            assertTrue(gate.isUnlocked(OWNER.profileId))
            val result = scope.backgroundScope.async { controller.play(REPLACEMENT.bookId) }
            scope.runCurrent()
            if (relock != null) {
                assertTrue(reached.isCompleted, "The phone request never reached $relock")
                gate.onBackgrounded()
                assertFalse(gate.isUnlocked(OWNER.profileId))
                resume.complete(Unit)
            }
            pumpUntil { result.isCompleted }
            return result.await()
        }

        suspend fun assertRefusedReplacement() {
            attachOriginal()
            assertIs<AppResult.Failure>(selectReplacement())
            assertTrue(OWNER.isCurrent(profiles))
            assertTrue(closed.isEmpty())
            assertTrue(resolutions.none { it.second })
            assertCurrent(ORIGINAL)
        }

        suspend fun assertCurrent(expected: PlaybackSession) {
            // MediaController may report a masked queue while Media3 is still processing a command.
            assertEquals(expected.bookId.value, fixture.player.currentMediaItem?.mediaId)
            assertEquals(expected.startAt, fixture.player.bookPosition())
            assertEquals(if (expected == REPLACEMENT) 1 else 0, fixture.rawPlayCalls, "Unexpected Play commands")
            sent.clear()
            assertTrue(sync.sync(SyncTrigger.Interval))
            assertEquals(listOf(expected.id to expected.startAt), sent)
        }

        private fun pumpUntil(complete: () -> Boolean) {
            val looper = shadowOf(Looper.getMainLooper())
            repeat(MAX_PUMPS) {
                scope.runCurrent()
                looper.idle()
                scope.runCurrent()
                if (complete()) return
                Thread.yield()
            }
            error("Media3 did not settle")
        }

        override fun close() {
            controller.release()
            live.clear(mediaSession.token)
            sync.detach()
            service.resumeFreshness.attach(null)
            mediaSession.release()
            fixture.close()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private data class Jump(
        val book: LibraryItemId,
        val owner: ProfileId?,
        val event: PlaybackEvent,
        val from: Duration,
        val to: Duration,
    )

    private companion object {
        const val MAX_PUMPS = 10_000
        val OWNER = PlaybackOpenOwner(ProfileId("listener"), 0L)
        val ORIGINAL = session("original", 12.seconds)
        val REPLACEMENT = session("replacement", 30.seconds)

        fun session(book: String, position: Duration) = PlaybackSession(
            id = "session-$book",
            profileId = OWNER.profileId,
            bookId = LibraryItemId(book),
            title = "Fixture",
            author = null,
            coverUrl = null,
            startAt = position,
            duration = 1.hours,
            tracks = listOf(PlayableTrack(0, "file:///fixture", Duration.ZERO, 1.hours, "audio/mp4", false)),
            chapters = listOf(
                Chapter(ServerId("server"), LibraryItemId(book), 0, "One", Duration.ZERO, 60.seconds),
                Chapter(ServerId("server"), LibraryItemId(book), 1, "Two", 60.seconds, 1.hours),
            ),
        )
    }
}
