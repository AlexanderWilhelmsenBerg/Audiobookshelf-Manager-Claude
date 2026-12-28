package com.example.shelfplayer.playback

import androidx.media3.common.Player
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.library.PlayableTrack
import com.example.shelfplayer.core.model.library.PlaybackSession
import com.example.shelfplayer.core.model.playback.SessionProgress
import com.example.shelfplayer.core.model.playback.SyncOutcome
import com.example.shelfplayer.core.model.playback.SyncTrigger
import com.example.shelfplayer.domain.repository.BookChangeClose
import com.example.shelfplayer.domain.repository.PlaybackRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Real selection, journal and Pause callbacks. Repository boundaries record the completed writes. */
@OptIn(ExperimentalCoroutinesApi::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SlowCloseProbeTest {
    @Test
    fun interruptedBeforeOldCloseReturns() = runTest { exercise(interrupt = true) }

    @Test
    fun controlOldCloseReturns() = runTest { exercise(interrupt = false) }

    private suspend fun TestScope.exercise(interrupt: Boolean) {
        PlaybackServiceCommandContinuityFixture(this).use { fixture ->
            val player = fixture.player
            val service = fixture.service
            val store = Store()
            val sync = SessionSyncCoordinator(
                repository = store,
                baseline = service.resumeBaseline,
                clock = service.clock,
                logger = service.logger,
                volumeEffects = service.volumeEffects,
                applicationScope = backgroundScope,
                mainDispatcher = service.mainDispatcher,
            )
            service.sessionSync = sync
            service.metrics = PlaybackMetricsRecorder(service.clock)
            service.playbackRepository = store.journal
            val old = session("a", 42.minutes)
            val next = session("b", 10.minutes)
            player.setMediaItem(MediaItems.queueFor(old).item, old.startAt.inWholeMilliseconds)
            fixture.configureNoManualGuard()
            sync.attach(player, { fixture.commandGeneration() }) { it.bookPosition() }
            assertTrue(sync.acceptSession(old, { true }) {})
            fixture.installServiceContinuityCallbacks()
            assertTrue(sync.acceptSession(next, { true }) {
                player.setMediaItem(MediaItems.queueFor(next).item, next.startAt.inWholeMilliseconds)
            })
            runCurrent()
            assertTrue(store.closing, store.trace.toString())
            assertEquals(10.minutes, store.published["b"])
            assertEquals(10.minutes, player.bookPosition())
            assertTrue(service.playbackCommandEffects.play(player, { true }) {})
            val events = fixture.playbackField<Player.Listener>("servicePlayerEvents")
            fixture.reportedIsPlaying = true
            events.onIsPlayingChanged(true)
            assertTrue(player.playWhenReady && player.isPlaying)
            fixture.advanceElapsedClock(2.seconds)
            fixture.forwarding.handleSeek(
                0,
                5.minutes.inWholeMilliseconds,
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            ).get()
            runCurrent()
            assertEquals(5.minutes, player.bookPosition())
            assertEquals(5.minutes, store.journalPositions.last())
            val writesBeforePause = store.journalPositions.size
            fixture.forwarding.handleSetPlayWhenReady(false).get()
            fixture.reportedIsPlaying = false
            events.onIsPlayingChanged(false)
            runCurrent()
            assertFalse(player.playWhenReady)
            assertTrue(store.journalPositions.size > writesBeforePause, store.trace.toString())
            assertEquals(5.minutes, store.journalPositions.last())
            assertTrue(store.closing, store.trace.toString())
            println("before interruption or release: " + store.trace)
            if (interrupt) {
                backgroundScope.cancel()
            } else {
                store.release.complete(Unit)
            }
            runCurrent()
            sync.detach()
            println("after interruption or release: " + store.trace)
            assertEquals(5.minutes, store.journalPositions.last())
            if (!interrupt) assertTrue(SyncTrigger.Paused in store.sends, store.trace.toString())
            assertEquals(5.minutes, store.published["b"], store.trace.toString())
        }
    }

    private class Store : TestSessionSyncRepository() {
        val release = CompletableDeferred<Unit>()
        val trace = mutableListOf<String>()
        val published = mutableMapOf<String, Duration>()
        val journalPositions = mutableListOf<Duration>()
        val sends = mutableListOf<SyncTrigger>()
        private val prepared = mutableMapOf<String, Duration>()
        var closing = false
        val journal = object : PlaybackRepository by unusedPlaybackDependency<PlaybackRepository>() {
            override suspend fun recordPosition(
                bookId: LibraryItemId,
                position: Duration,
                duration: Duration,
                owner: ProfileId?,
            ): AppResult<Unit> {
                assertEquals("b", bookId.value)
                assertEquals(ProfileId("profile-a"), owner)
                journalPositions += position
                trace += "journal b $position"
                return AppResult.Success(Unit)
            }
        }

        override suspend fun prepareSession(session: PlaybackSession, startedAt: Instant): AppResult<String> {
            val key = session.bookId.value
            prepared[key] = session.startAt
            trace += "prepared $key ${session.startAt}"
            return AppResult.Success(key)
        }

        override suspend fun resolvePreparation(sessionId: String, installed: Boolean) {
            val start = prepared.remove(sessionId)!!
            if (installed) published[sessionId] = start
            trace += "installed $sessionId $installed $start"
        }

        override suspend fun checkpointForChange(
            sessionId: String,
            progress: SessionProgress,
            updatedAt: Instant,
        ): AppResult<BookChangeClose> {
            assertEquals("a", sessionId)
            published[sessionId] = progress.position
            trace += "checkpoint a ${progress.position}"
            return AppResult.Success(BookChangeClose {
                trace += "closing a"
                closing = true
                release.await()
                trace += "closed a"
                closing = false
                AppResult.Success(SyncOutcome.Accepted)
            })
        }

        override suspend fun syncOpenSession(
            sessionId: String,
            progress: SessionProgress,
            updatedAt: Instant,
            trigger: SyncTrigger,
        ): AppResult<SyncOutcome> {
            published[sessionId] = progress.position
            sends += trigger
            trace += "outbox $sessionId $trigger ${progress.position}"
            return AppResult.Success(SyncOutcome.Accepted)
        }
    }

    private fun session(id: String, start: Duration) = PlaybackSession(
        id = "remote-$id",
        profileId = ProfileId("profile-a"),
        bookId = LibraryItemId(id),
        title = "Synthetic",
        author = null,
        coverUrl = null,
        startAt = start,
        duration = 2.hours,
        tracks = listOf(PlayableTrack(0, "file:///test.m4b", Duration.ZERO, 2.hours, "audio/mp4", false)),
        chapters = emptyList(),
    )
}
