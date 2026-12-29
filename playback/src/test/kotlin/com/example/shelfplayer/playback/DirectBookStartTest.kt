package com.example.shelfplayer.playback

import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import com.example.shelfplayer.core.model.AppError
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.auth.SessionStatus
import com.example.shelfplayer.core.model.library.PlayableTrack
import com.example.shelfplayer.core.model.library.PlaybackSession
import com.example.shelfplayer.core.model.playback.PlaybackSettings
import com.example.shelfplayer.core.model.playback.PlaybackSpeed
import com.example.shelfplayer.domain.repository.AuthRepository
import com.example.shelfplayer.domain.repository.LibraryRepository
import com.example.shelfplayer.domain.repository.PlaybackHistoryRepository
import com.example.shelfplayer.domain.repository.PlaybackOpenOwner
import com.example.shelfplayer.domain.repository.PlaybackRepository
import com.example.shelfplayer.domain.repository.PlaybackSettingsRepository
import com.example.shelfplayer.domain.repository.ProfileRepository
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

/** PLAY-001. Book details and the shelf can start independent jobs against the same phone controller. */
@OptIn(ExperimentalCoroutinesApi::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class DirectBookStartTest {
    @Test
    fun `resume on open can start the remembered book when the player stays idle`() = runTest {
        Starts(this).use { starts ->
            starts.beginStartup()
            starts.finish(FIRST)
            starts.flushSessionCommands()
            assertEquals(FIRST, starts.controller.state.value.bookId)
        }
    }

    @Test
    fun `Open Player keeps a slower paused lookup silent when automatic startup finishes first`() = runTest {
        Starts(this).use { starts ->
            starts.beginStartup()
            val paused = async { starts.controller.system.open(SECOND, OWNER, startPlaying = false) { true } }
            runCurrent()
            assertEquals(listOf(FIRST, SECOND), starts.opened)
            starts.finish(FIRST)
            starts.flushSessionCommands()
            assertNull(starts.controller.state.value.bookId)
            starts.finish(SECOND)
            assertEquals(AppResult.Success(Unit), paused.await())
            starts.flushSessionCommands()
            assertEquals(listOf(SECOND), starts.accepted)
            assertEquals(SECOND, starts.controller.state.value.bookId)
            assertFalse(starts.media.playWhenReady)
        }
    }

    @Test
    fun `an unauthorized Open Player action cannot withdraw automatic startup`() = runTest {
        Starts(this).use { starts ->
            starts.beginStartup()
            assertEquals(AppResult.Success(Unit), starts.controller.system.open(SECOND, OWNER, false) { false })
            assertEquals(listOf(FIRST), starts.opened)
            starts.finish(FIRST)
            starts.flushSessionCommands()
            assertEquals(listOf(FIRST), starts.accepted)
            assertEquals(FIRST, starts.controller.state.value.bookId)
        }
    }

    @Test
    fun `a late startup response cannot replace the book the listener chose`() = runTest {
        Starts(this).use { starts ->
            starts.beginStartup()
            starts.tap(SECOND)
            starts.finish(SECOND)
            starts.flushSessionCommands()
            assertEquals(SECOND, starts.controller.state.value.bookId)
            starts.finish(FIRST)
            starts.flushSessionCommands()
            assertEquals(listOf(SECOND), starts.accepted)
            assertEquals(SECOND, starts.controller.state.value.bookId)
        }
    }

    @Test
    fun `a startup response arriving first cannot revoke a slower manual selection`() = runTest {
        Starts(this).use { starts ->
            starts.beginStartup()
            starts.tap(SECOND)
            starts.finish(FIRST)
            starts.flushSessionCommands()
            assertNull(starts.controller.state.value.bookId)
            assertEquals(SECOND, starts.controller.state.value.openingBookId)
            starts.finish(SECOND)
            starts.flushSessionCommands()
            assertEquals(SECOND, starts.controller.state.value.bookId)
        }
    }

    @Test
    fun `a failed tap before startup reconciliation finishes still suppresses resume on open`() = runTest {
        Starts(this).use { starts ->
            starts.bindEmptyService()
            starts.tap(SECOND)
            starts.finish(SECOND, fail = true)
            backgroundScope.launch { starts.controller.system.resumeOnOpen(FIRST) }
            runCurrent()
            assertEquals(listOf(SECOND), starts.opened)
            assertEquals(listOf(SECOND), starts.errors)
            assertNull(starts.controller.state.value.bookId)
        }
    }

    @Test
    fun `a failed selection while startup is preparing retires the automatic queue`() = runTest {
        Starts(this).use { starts ->
            starts.holdPreparation = true
            starts.beginStartup()
            starts.finish(FIRST)
            assertEquals(listOf(FIRST), starts.accepted)
            starts.tap(SECOND)
            starts.finish(SECOND, fail = true)
            starts.releasePreparation.complete(Unit)
            starts.flushSessionCommands()
            assertEquals(listOf(false), starts.installed)
            assertNull(starts.controller.state.value.bookId)
        }
    }

    @Test
    fun `a service Stop during startup lookup stays in effect`() = runTest {
        Starts(this).use { starts ->
            starts.beginStartup()
            starts.issueServiceCommand { assertNull(handleStop().get()) }
            starts.finish(FIRST)
            starts.flushSessionCommands()
            assertTrue(starts.accepted.isEmpty())
            assertNull(starts.controller.state.value.bookId)
        }
    }

    @Test
    fun `restore paused yields to a tap but a later profile restore remains independent`() = runTest {
        Starts(this).use { starts ->
            starts.beginStartup(play = false)
            starts.tap(SECOND)
            starts.finish(SECOND, fail = true)
            starts.finish(FIRST)
            starts.flushSessionCommands()
            assertTrue(starts.accepted.isEmpty())
            backgroundScope.launch { starts.controller.armForProfile(FIRST, PROFILE, OWNER.generation) }
            runCurrent()
            starts.finish(FIRST)
            starts.flushSessionCommands()
            assertEquals(FIRST, starts.controller.state.value.bookId)
            assertFalse(starts.media.playWhenReady)
        }
    }

    @Test
    fun `a phone start can complete before TV confirmation`() = startWhileAwaitingTv(acknowledge = false)

    @Test
    fun `a late TV confirmation cannot clear the source during a newer phone start`() =
        startWhileAwaitingTv(acknowledge = true)

    private fun startWhileAwaitingTv(acknowledge: Boolean) = runTest {
        Starts(this).use { starts ->
            starts.bindService()
            val checkpoint = requireNotNull(starts.controller.system.releaseForTv(OWNER, ORIGINAL) { true })
            starts.holdPreparation = true
            starts.tap(FIRST)
            starts.finish(FIRST)
            assertEquals(listOf(FIRST), starts.accepted)
            if (acknowledge) starts.controller.system.finishTvTransfer(checkpoint)
            starts.flushSessionCommands()
            assertEquals(ORIGINAL.value, starts.media.currentMediaItem?.mediaId)
            starts.releasePreparation.complete(Unit)
            runCurrent()
            assertEquals(listOf(FIRST), starts.successes)
            assertEquals(listOf(true), starts.installed)
            assertTrue(starts.errors.isEmpty())
        }
    }

    @Test
    fun `a TV checkpoint waiting for authorization cannot outlive a later failed phone tap`() = runTest {
        Starts(this).use { starts ->
            starts.bindService()
            val authorized = CompletableDeferred<Unit>()
            val checkpoint = async {
                starts.controller.system.releaseForTv(OWNER, ORIGINAL) {
                    authorized.await()
                    true
                }
            }
            runCurrent()
            starts.tap(FIRST)
            starts.finish(FIRST, fail = true)
            authorized.complete(Unit)
            assertNull(checkpoint.await())
            assertEquals(ORIGINAL, starts.controller.state.value.bookId)
            assertEquals(listOf(FIRST), starts.errors)
        }
    }

    @Test
    fun `a newer tap allows one started credential rotation to finish without retrying the stale book`() = runTest {
        Starts(this).use { starts ->
            starts.attach()
            starts.tap(FIRST)
            starts.challengeFirstOpen()
            starts.tap(SECOND)
            starts.finish(SECOND)
            assertEquals(listOf(SECOND), starts.successes)
            starts.releaseRenewal.complete(Unit)
            runCurrent()
            assertEquals(1, starts.savedRenewals)
            assertEquals(listOf(FIRST, SECOND), starts.opened)
            assertEquals(listOf(SECOND), starts.accepted)
            assertEquals(listOf(SECOND), starts.successes)
            assertTrue(starts.errors.isEmpty())
        }
    }

    @Test
    fun `a current phone request retries once after saving the renewed credentials`() = runTest {
        Starts(this).use { starts ->
            starts.attach()
            starts.tap(FIRST)
            starts.challengeFirstOpen()
            starts.releaseRenewal.complete(Unit)
            runCurrent()
            assertEquals(1, starts.savedRenewals)
            assertEquals(listOf(FIRST, FIRST), starts.opened)
            starts.finish(FIRST)
            assertEquals(listOf(FIRST), starts.successes)
            assertTrue(starts.errors.isEmpty())
        }
    }

    @Test
    fun `service Pause during lookup keeps the original book`() = runTest {
        supersedeStart(duringPreparation = false) { assertNull(handleSetPlayWhenReady(false).get()) }
    }

    @Test
    fun `service Pause during preparation silently discards the replacement`() = runTest {
        supersedeStart(duringPreparation = true) { assertNull(handleSetPlayWhenReady(false).get()) }
    }

    @Test
    fun `service Stop during lookup prevents a later start`() = runTest {
        supersedeStart(duringPreparation = false) { assertNull(handleStop().get()) }
    }

    @Test
    fun `service Stop during preparation silently discards the replacement`() = runTest {
        supersedeStart(duringPreparation = true) { assertNull(handleStop().get()) }
    }

    private fun TestScope.supersedeStart(duringPreparation: Boolean, command: ResumeFreshnessPlayer.() -> Unit) {
        Starts(this, playing = true).use { starts ->
            starts.bindService()
            assertTrue(starts.media.playWhenReady)
            starts.holdPreparation = duringPreparation
            starts.tap(FIRST)
            if (duringPreparation) starts.finish(FIRST)
            starts.issueServiceCommand(command)
            if (duringPreparation) {
                starts.releasePreparation.complete(Unit)
                runCurrent()
                assertEquals(listOf(false), starts.installed)
            } else {
                starts.finish(FIRST)
                assertTrue(starts.accepted.isEmpty())
            }
            starts.assertNoOpenResult()
        }
    }

    @Test
    fun `a service seek before UI attachment supersedes even a failed open`() = runTest {
        Starts(this).use { starts ->
            starts.tap(FIRST)
            starts.issueServiceCommand {
                assertNull(handleSeek(0, 5_000L, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM).get())
            }
            starts.finish(FIRST, fail = true)
            starts.assertNoOpenResult()
        }
    }

    @Test
    fun `a cold request survives first service attachment without a competing command`() = runTest {
        Starts(this).use { starts ->
            starts.hideService()
            starts.tap(FIRST)
            starts.bindService()
            starts.finish(FIRST)
            assertEquals(listOf(FIRST), starts.successes)
            assertEquals(listOf(true), starts.installed)
        }
    }

    @Test
    fun `a genuine preparation failure remains visible to the listener`() = runTest {
        Starts(this).use { starts ->
            starts.bindService()
            starts.failPreparation = true
            starts.tap(FIRST)
            starts.finish(FIRST)
            assertEquals(listOf(FIRST), starts.errors)
            assertTrue(starts.successes.isEmpty())
            assertEquals(ORIGINAL, starts.controller.state.value.bookId)
        }
    }

    @Test
    fun `a late first open cannot install over the newer book or expand its player`() = runTest {
        Starts(this).use { starts ->
            starts.tapBoth()
            starts.finish(SECOND)
            assertEquals(listOf(SECOND), starts.accepted)
            starts.finish(FIRST)
            assertEquals(listOf(SECOND), starts.accepted)
            assertEquals(listOf(SECOND), starts.successes)
            assertTrue(starts.errors.isEmpty())
        }
    }

    @Test
    fun `if the newer book fails the original queue survives even after the older open succeeds`() = runTest {
        Starts(this).use { starts ->
            starts.tapBoth()
            starts.finish(SECOND, fail = true)
            starts.finish(FIRST)
            assertTrue(starts.accepted.isEmpty())
            assertEquals(ORIGINAL, starts.controller.state.value.bookId)
            assertFalse(starts.controller.state.value.isLoading)
            assertTrue(starts.successes.isEmpty())
            assertEquals(listOf(SECOND), starts.errors)
        }
    }

    @Test
    fun `a superseded failure cannot clear the new loading state or reach the error callback`() = runTest {
        Starts(this).use { starts ->
            starts.tapBoth()
            starts.finish(FIRST, fail = true)
            assertTrue(starts.controller.state.value.isLoading)
            assertTrue(starts.errors.isEmpty())
            advanceTimeBy(1.seconds)
            assertTrue(starts.controller.state.value.isLoading, "the position ticker must preserve the pending open")
            assertEquals(SECOND, starts.controller.state.value.openingBookId)
            starts.finish(SECOND)
            assertEquals(listOf(SECOND), starts.successes)
            assertEquals(listOf(SECOND), starts.accepted)
        }
    }

    @Test
    fun `a later tap revokes a prepared book without cancelling the durable handoff`() = runTest {
        Starts(this).use { starts ->
            starts.attach()
            starts.holdPreparation = true
            starts.tap(FIRST)
            starts.finish(FIRST)
            assertEquals(listOf(FIRST), starts.accepted)
            starts.tap(SECOND)
            starts.finish(SECOND, fail = true)
            starts.releasePreparation.complete(Unit)
            runCurrent()
            assertEquals(listOf(false), starts.installed)
            assertEquals(ORIGINAL, starts.controller.state.value.bookId)
            assertTrue(starts.successes.isEmpty())
            assertEquals(listOf(SECOND), starts.errors)
            assertFalse(starts.controller.state.value.isLoading)
        }
    }

    @Test
    fun `resuming the loaded book supersedes a slower shelf request`() = resumeWhileOpening(guarded = false)

    @Test
    fun `a missing locked headset still prevents resume and withdraws the pending book`() =
        resumeWhileOpening(guarded = true)

    private fun resumeWhileOpening(guarded: Boolean) = runTest {
        Starts(this).use { starts ->
            if (!guarded) starts.useAutomaticOutput()
            starts.attach()
            starts.tap(FIRST)
            assertFalse(starts.media.isPlaying)
            starts.controller.togglePlayPause()
            starts.flushSessionCommands()
            starts.assertResume(expected = !guarded)
            starts.finish(FIRST)
            assertTrue(starts.accepted.isEmpty())
            assertEquals(ORIGINAL.value, starts.media.currentMediaItem?.mediaId)
            starts.assertNoOpenResult()
        }
    }

    @Test
    fun `pausing the loaded book revokes a prepared replacement without cancelling the handoff`() = runTest {
        Starts(this, playing = true).use { starts ->
            starts.attach()
            starts.holdPreparation = true
            starts.tap(FIRST)
            starts.finish(FIRST)
            assertEquals(listOf(FIRST), starts.accepted)
            assertTrue(starts.media.isPlaying)
            starts.controller.togglePlayPause()
            starts.flushSessionCommands()
            assertFalse(starts.media.playWhenReady)
            assertNull(starts.controller.state.value.openingBookId)
            assertFalse(starts.controller.state.value.isLoading)
            starts.releasePreparation.complete(Unit)
            runCurrent()
            assertEquals(listOf(false), starts.installed)
            assertEquals(ORIGINAL.value, starts.media.currentMediaItem?.mediaId)
            assertFalse(starts.media.playWhenReady)
            starts.assertNoOpenResult()
        }
    }

    @Test
    fun `retry on the current book suppresses a stale shelf error`() = runTest {
        Starts(this).use { starts ->
            starts.attach()
            starts.tap(FIRST)
            starts.controller.retry()
            runCurrent()
            assertTrue(starts.media.playWhenReady)
            starts.finish(FIRST, fail = true)
            assertEquals(ORIGINAL.value, starts.media.currentMediaItem?.mediaId)
            starts.assertNoOpenResult()
        }
    }

    @Test
    fun `Stop prevents the outstanding shelf request from rebuilding a cleared queue`() = runTest {
        Starts(this).use { starts ->
            starts.attach()
            starts.tap(FIRST)
            starts.controller.stop()
            runCurrent()
            starts.finish(FIRST)
            starts.flushSessionCommands()
            assertTrue(starts.accepted.isEmpty())
            assertNull(starts.media.currentMediaItem)
            starts.assertNoOpenResult()
        }
    }

    private class Starts(private val scope: TestScope, playing: Boolean = false) : AutoCloseable {
        private val fixture = PlaybackServiceCommandContinuityFixture(scope).apply {
            configurePostConnectRace()
            if (playing) {
                reportedIsPlaying = true
                player.playWhenReady = true
            }
        }
        private val service = fixture.service
        private val context = RuntimeEnvironment.getApplication()
        private val sessionPlayer = fixture.forwarding
        private val mediaSession = MediaSession.Builder(context, sessionPlayer).build()
        private val live = LivePlaybackSession().apply { publish(mediaSession, service.controllerQueueResolution) }
        private val pending = mutableMapOf<LibraryItemId, CompletableDeferred<AppResult<PlaybackSession>>>()
        val opened = mutableListOf<LibraryItemId>()
        val accepted = mutableListOf<LibraryItemId>()
        var holdPreparation = false
        var failPreparation = false
        val releasePreparation = CompletableDeferred<Unit>()
        val installed = mutableListOf<Boolean>()
        val successes = mutableListOf<LibraryItemId>()
        val errors = mutableListOf<LibraryItemId>()

        private val profiles = object : ProfileRepository by unusedPlaybackDependency<ProfileRepository>() {
            override suspend fun activeProfileId() = PROFILE
            override fun activeProfileGeneration() = 0L
            override fun stableActiveProfileGeneration() = 0L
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
                assertEquals(PROFILE, owner.profileId)
                opened += bookId
                val result = CompletableDeferred<AppResult<PlaybackSession>>()
                pending[bookId] = result
                return result.await()
            }
        }
        private val sessions = object : TestSessionSyncRepository() {
            override suspend fun openSession(session: PlaybackSession, startedAt: Instant): AppResult<String> {
                accepted += session.bookId
                if (holdPreparation) releasePreparation.await()
                if (failPreparation) return AppResult.Failure(AppError.Network())
                return AppResult.Success(session.id)
            }

            override suspend fun resolvePreparation(sessionId: String, installed: Boolean) {
                this@Starts.installed += installed
            }
        }
        private val unusedSettings = unusedPlaybackDependency<PlaybackSettingsRepository>()
        private val settings = object : PlaybackSettingsRepository by unusedSettings {
            override fun observeSettings() = flowOf(PlaybackSettings.Default)
            override suspend fun speedFor(bookId: LibraryItemId) = PlaybackSpeed.Normal
        }
        private val history = playbackDependencyProxy<PlaybackHistoryRepository> { method ->
            check(method.substringBefore('-') == "record")
            Unit
        }
        private val renewalBegan = CompletableDeferred<Unit>()
        val releaseRenewal = CompletableDeferred<Unit>()
        var savedRenewals = 0
            private set
        private val renewal = object : AuthRepository by unusedPlaybackDependency<AuthRepository>() {
            override suspend fun renewSession(profileId: ProfileId): AppResult<SessionStatus> {
                assertEquals(PROFILE, profileId)
                // The server already consumed the old refresh token. The response is still in flight.
                renewalBegan.complete(Unit)
                releaseRenewal.await()
                savedRenewals++
                return AppResult.Success(SessionStatus.Active)
            }
        }

        fun challengeFirstOpen() {
            pending.getValue(FIRST).complete(AppResult.Failure(AppError.Authentication()))
            scope.runCurrent()
            assertTrue(renewalBegan.isCompleted)
            assertEquals(0, savedRenewals)
        }

        fun hideService() {
            live.clear(mediaSession.token)
            service.audioOutputs.positions.clear()
        }

        fun bindService() {
            if (live.currentToken() == null) {
                service.installPositionCheckpointHandlers()
                live.publish(mediaSession, service.controllerQueueResolution)
            }
            val queue = MediaItems.queueFor(session(ORIGINAL), openProfileGeneration = OWNER.generation)
            fixture.player.setMediaItem(queue.item, 12_000L)
            sync.attach(fixture.player, fixture::commandGeneration) { it.bookPosition() }
            attach()
        }

        fun beginStartup(play: Boolean = true) {
            bindEmptyService()
            scope.backgroundScope.launch {
                if (play) controller.system.resumeOnOpen(FIRST) else controller.arm(FIRST)
            }
            scope.runCurrent()
            assertEquals(listOf(FIRST), opened)
        }

        fun bindEmptyService() {
            bindService()
            fixture.player.clearMediaItems()
            var attempts = MAX_PUMPS
            while (controller.state.value.bookId != null && attempts-- > 0) flushSessionCommands()
            assertNull(controller.state.value.bookId)
            assertNull(fixture.player.currentMediaItem)
        }

        fun issueServiceCommand(command: ResumeFreshnessPlayer.() -> Unit) {
            val previous = fixture.commandGeneration()
            fixture.forwarding.command()
            assertTrue(fixture.commandGeneration() > previous)
        }

        fun flushSessionCommands() {
            repeat(4) {
                shadowOf(Looper.getMainLooper()).idle()
                scope.runCurrent()
            }
        }

        private val opener = OpenPlaybackSessionUseCase(
            profiles,
            repository,
            playbackDependencyProxy<LibraryRepository> { flowOf(null) },
            RenewProfileSessionUseCase(renewal),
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
        init {
            service.sessionSync = sync
            service.bookChanges = changes
            service.playbackSettings = settings
            service.history = history
            service.resumeFreshness.attach(fixture.player)
        }

        val controller = PlaybackController(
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

        val media: MediaController get() = controller.playbackField("controller")

        fun useAutomaticOutput() = fixture.configureNoManualGuard()

        fun assertResume(expected: Boolean) {
            assertEquals(expected, fixture.player.playWhenReady)
            assertEquals(expected, media.playWhenReady)
        }

        fun assertNoOpenResult() {
            assertNull(controller.state.value.openingBookId)
            assertTrue(successes.isEmpty())
            assertTrue(errors.isEmpty())
        }

        fun tapBoth() {
            attach()
            tap(FIRST)
            tap(SECOND)
        }

        fun attach() {
            scope.backgroundScope.launch { controller.observeExistingSessions() }
            val looper = shadowOf(Looper.getMainLooper())
            var attempts = MAX_PUMPS
            while (controller.state.value.bookId == null && attempts-- > 0) {
                scope.runCurrent()
                looper.idle()
                Thread.yield()
            }
            assertEquals(ORIGINAL, controller.state.value.bookId)
        }

        fun tap(book: LibraryItemId) {
            // These callbacks represent the only two results the screen handles, expand or show an error.
            scope.backgroundScope.launch {
                when (controller.play(book)) {
                    is AppResult.Success -> successes += book
                    is AppResult.Failure -> errors += book
                }
            }
            scope.runCurrent()
            assertTrue(book in pending)
        }

        fun finish(book: LibraryItemId, fail: Boolean = false) {
            val result = if (fail) AppResult.Failure(AppError.Network()) else AppResult.Success(session(book))
            pending.getValue(book).complete(result)
            scope.runCurrent()
        }

        override fun close() {
            controller.playbackField<MediaController?>("controller")?.release()
            mediaSession.release()
            fixture.close()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private companion object {
        const val MAX_PUMPS = 10_000
        val PROFILE = ProfileId("post-connect-profile")
        val OWNER = PlaybackOpenOwner(PROFILE, 0L)
        val ORIGINAL = LibraryItemId("original")
        val FIRST = LibraryItemId("first")
        val SECOND = LibraryItemId("second")

        fun session(book: LibraryItemId) = PlaybackSession(
            id = "session-${book.value}",
            profileId = PROFILE,
            bookId = book,
            title = "Fixture",
            author = null,
            coverUrl = null,
            startAt = 30.seconds,
            duration = 1.hours,
            tracks = listOf(PlayableTrack(0, "file:///fixture", Duration.ZERO, 1.hours, "audio/mp4", false)),
            chapters = emptyList(),
        )
    }
}
