package com.example.shelfplayer.playback

import android.os.Looper
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import com.example.shelfplayer.core.model.AppError
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.library.PlayableTrack
import com.example.shelfplayer.core.model.library.PlaybackSession
import com.example.shelfplayer.core.model.playback.PlaybackSettings
import com.example.shelfplayer.core.model.playback.PlaybackSpeed
import com.example.shelfplayer.domain.repository.LibraryRepository
import com.example.shelfplayer.domain.repository.PlaybackHistoryRepository
import com.example.shelfplayer.domain.repository.PlaybackOpenOwner
import com.example.shelfplayer.domain.repository.PlaybackRepository
import com.example.shelfplayer.domain.repository.PlaybackSettingsRepository
import com.example.shelfplayer.domain.repository.ProfileRepository
import com.example.shelfplayer.domain.repository.SessionSyncRepository
import com.example.shelfplayer.domain.usecase.OpenPlaybackSessionUseCase
import com.example.shelfplayer.domain.usecase.RenewProfileSessionUseCase
import com.example.shelfplayer.domain.usecase.RequireProfileReauthenticationUseCase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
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
            starts.finish(SECOND)
            assertEquals(listOf(SECOND), starts.successes)
            assertEquals(listOf(SECOND), starts.accepted)
        }
    }

    private class Starts(private val scope: TestScope) : AutoCloseable {
        private val fixture = PlaybackServiceCommandContinuityFixture(scope)
        private val service = fixture.service
        private val context = RuntimeEnvironment.getApplication()
        private val mediaSession = MediaSession.Builder(context, fixture.player).build()
        private val live = LivePlaybackSession().apply { publish(mediaSession.token) }
        private val pending = mutableMapOf<LibraryItemId, CompletableDeferred<AppResult<PlaybackSession>>>()
        val accepted = mutableListOf<LibraryItemId>()
        val successes = mutableListOf<LibraryItemId>()
        val errors = mutableListOf<LibraryItemId>()

        private val profiles = object : ProfileRepository by unusedPlaybackDependency<ProfileRepository>() {
            override suspend fun activeProfileId() = PROFILE
            override fun activeProfileGeneration() = 0L
            override fun stableActiveProfileGeneration() = 0L
        }
        private val repository = object : PlaybackRepository by unusedPlaybackDependency<PlaybackRepository>() {
            override suspend fun openSession(
                owner: PlaybackOpenOwner,
                bookId: LibraryItemId,
            ): AppResult<PlaybackSession> {
                assertEquals(PROFILE, owner.profileId)
                val result = CompletableDeferred<AppResult<PlaybackSession>>()
                pending[bookId] = result
                return result.await()
            }
        }
        private val sessions = object : SessionSyncRepository by unusedPlaybackDependency<SessionSyncRepository>() {
            override suspend fun openSession(session: PlaybackSession, startedAt: Instant): AppResult<String> {
                accepted += session.bookId
                return AppResult.Success(session.id)
            }
        }
        private val settings = object : PlaybackSettingsRepository by unusedPlaybackDependency<PlaybackSettingsRepository>() {
            override fun observeSettings() = flowOf(PlaybackSettings.Default)
            override suspend fun speedFor(bookId: LibraryItemId) = PlaybackSpeed.Normal
        }
        private val history = playbackDependencyProxy<PlaybackHistoryRepository> { method ->
            check(method.substringBefore('-') == "record")
            Unit
        }
        private val opener = OpenPlaybackSessionUseCase(
            profiles,
            repository,
            playbackDependencyProxy<LibraryRepository> { flowOf(null) },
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

        fun tapBoth() {
            scope.backgroundScope.launch { controller.observeExistingSessions() }
            val looper = shadowOf(Looper.getMainLooper())
            var attempts = MAX_PUMPS
            while (controller.state.value.bookId == null && attempts-- > 0) {
                scope.runCurrent()
                looper.idle()
                Thread.yield()
            }
            assertEquals(ORIGINAL, controller.state.value.bookId)
            for (book in listOf(FIRST, SECOND)) {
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
        val PROFILE = ProfileId("listener")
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
