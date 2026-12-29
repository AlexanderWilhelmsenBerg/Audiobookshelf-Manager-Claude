package com.example.shelfplayer.playback

import androidx.media3.common.Player
import com.example.shelfplayer.core.model.AppError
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
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** PLAY-004 / PLAY-005. Exercise actual service journal callbacks while the previous remote close waits. */
@OptIn(ExperimentalCoroutinesApi::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SlowCloseRecoveryTest {
    @Test
    fun `a pause sent after a slow close keeps the time of the rewind`() = runTest {
        exercise(this, Store(offline = true)) { store, fixture ->
            val rewindAt = store.savedAt.last()
            fixture.advanceElapsedClock(20.seconds)
            store.release.complete(Unit)
            runCurrent()
            store.assertPauseSent()
            assertEquals(setOf(rewindAt), store.sentAt.toSet())
        }
    }

    @Test
    fun `a shutdown waiting on the previous close keeps the last movement time after detach`() = runTest {
        exercise(this, Store(offline = true)) { store, fixture ->
            val rewindAt = store.savedAt.last()
            fixture.advanceElapsedClock(5.seconds)
            fixture.service.sessionSync.onShutdown()
            fixture.service.sessionSync.detach()
            fixture.advanceElapsedClock(20.seconds)
            store.release.complete(Unit)
            runCurrent()

            assertEquals(listOf(SyncTrigger.ServiceShutdown), store.sends)
            assertEquals(listOf(rewindAt), store.sentAt)
            assertEquals(2.seconds, store.listened)
        }
    }

    @Test
    fun `reopening the outgoing book also waits for its final position but unrelated lookups proceed`() = runTest {
        exercise(this, Store()) { store, fixture ->
            val sync = fixture.service.sessionSync
            val owner = ProfileId("profile-a")
            val previous = backgroundScope.async { sync.awaitPendingSync(owner, LibraryItemId("a")) }
            val other = backgroundScope.async { sync.awaitPendingSync(owner, LibraryItemId("c")) }
            val separate = backgroundScope.async { sync.awaitPendingSync(ProfileId("other"), LibraryItemId("a")) }
            runCurrent()
            assertTrue(other.isCompleted && separate.isCompleted)
            assertFalse(previous.isCompleted)
            store.release.complete(Unit)
            runCurrent()
            assertTrue(previous.isCompleted)
        }
    }

    @Test
    fun `the rewind is journaled and recoverable before an interrupted close returns`() = runTest {
        exercise(this, Store()) { store, _ ->
            assertEquals(5.minutes, store.published["b"])
            backgroundScope.cancel()
            runCurrent()
            assertEquals(5.minutes, store.published["b"])
            assertTrue(store.sends.isEmpty())
        }
    }

    @Test
    fun `a seek during the last storage write supersedes the earlier rewind before network sync`() = runTest {
        exercise(this, Store(holdFirstWrite = true)) { store, fixture ->
            assertTrue(store.firstWriteStarted)
            store.release.complete(Unit)
            runCurrent()
            assertFalse(store.closing)
            assertTrue(store.reserved)
            assertTrue(store.sends.isEmpty())
            fixture.advanceElapsedClock(5.seconds)
            val secondSeekAt = fixture.service.clock.now()
            fixture.seek(4.minutes)
            runCurrent()
            assertEquals(4.minutes, store.journalPositions.last())
            fixture.advanceElapsedClock(5.seconds)
            store.releaseWrite.complete(Unit)
            runCurrent()
            assertEquals(listOf(10.minutes, 4.minutes), store.checkpoints)
            assertEquals(secondSeekAt, store.savedAt.last())
            assertEquals(secondSeekAt, store.sentAt.last())
            assertEquals(4.minutes, store.published["b"])
            assertTrue(SyncTrigger.SeekCompleted in store.sends)
            assertEquals(2.seconds, store.listened)
        }
    }

    @Test
    fun `a failed position checkpoint leaves the journal intact and permits the later pause sync`() = runTest {
        exercise(this, Store(failWrites = true)) { store, _ ->
            assertTrue(store.firstWriteStarted)
            assertEquals(10.minutes, store.published["b"])
            store.release.complete(Unit)
            runCurrent()
            store.assertPauseSent()
        }
    }

    @Test
    fun `a stationary start retains the published time across a slow installation`() = runTest {
        exercise(this, Store()) { store, _ ->
            assertEquals(store.openedAt, store.savedAt.first())
            store.release.complete(Unit)
            runCurrent()
        }
    }

    @Test
    fun `a paused tick cannot redate a rewind waiting behind a slow local write`() = runTest {
        exercise(this, Store(holdFirstWrite = true)) { store, fixture ->
            val rewindAt = fixture.service.clock.now()
            sampleWhilePaused(fixture, store)
            store.releaseWrite.complete(Unit)
            runCurrent()
            assertEquals(listOf(10.minutes, 5.minutes), store.checkpoints)
            assertEquals(rewindAt, store.savedAt.last())
            store.release.complete(Unit)
            runCurrent()
        }
    }

    @Test
    fun `a retry on the next paused tick keeps the original rewind time`() = runTest {
        exercise(this, Store(failWrites = true)) { store, fixture ->
            val rewindAt = fixture.service.clock.now()
            assertTrue(store.savedAt.isEmpty())
            store.failWrites = false
            sampleWhilePaused(fixture, store)
            assertEquals(5.minutes, store.published["b"])
            assertEquals(rewindAt, store.savedAt.single())
            store.release.complete(Unit)
            runCurrent()
        }
    }

    @Test
    fun `minor paused drift retains the rewind time but a deliberate short seek gets its own time`() = runTest {
        exercise(this, Store()) { store, fixture ->
            val rewindAt = fixture.service.clock.now()
            val drift = 5.minutes + 3.milliseconds
            fixture.setPlaybackField("reportedPositionMs", drift.inWholeMilliseconds)
            sampleWhilePaused(fixture, store, drift)
            assertEquals(rewindAt, store.savedAt.last())

            val seekAt = fixture.service.clock.now()
            val target = 5.minutes - 500.milliseconds
            fixture.seek(target)
            runCurrent()
            assertEquals(target, store.published["b"])
            assertEquals(seekAt, store.savedAt.last())
            store.release.complete(Unit)
            runCurrent()
        }
    }

    private fun PlaybackServiceCommandContinuityFixture.seek(position: Duration) {
        val request = forwarding.handleSeek(0, position.inWholeMilliseconds, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
        assertNull(request.get())
    }

    private fun TestScope.sampleWhilePaused(
        fixture: PlaybackServiceCommandContinuityFixture,
        store: Store,
        expected: Duration = 5.minutes,
    ) {
        val journalCount = store.journalPositions.size
        fixture.service.playbackCall("startJournal")
        runCurrent()
        fixture.advanceElapsedClock(5.seconds)
        advanceTimeBy(5.seconds.inWholeMilliseconds)
        runCurrent()
        assertEquals(journalCount + 1, store.journalPositions.size)
        assertEquals(expected, store.journalPositions.last())
    }

    private suspend fun exercise(
        scope: TestScope,
        store: Store,
        finish: (Store, PlaybackServiceCommandContinuityFixture) -> Unit,
    ) {
        PlaybackServiceCommandContinuityFixture(scope).use { fixture ->
            val player = fixture.player
            val service = fixture.service
            val sync = SessionSyncCoordinator(
                repository = store,
                baseline = service.resumeBaseline,
                clock = service.clock,
                logger = service.logger,
                volumeEffects = service.volumeEffects,
                applicationScope = scope.backgroundScope,
                mainDispatcher = service.mainDispatcher,
            )
            service.sessionSync = sync
            service.metrics = PlaybackMetricsRecorder(service.clock)
            service.playbackRepository = store.journal
            val old = session("a", 42.minutes)
            val next = session("b", 10.minutes).let { if (store.offline) it.copy(id = "") else it }
            player.setMediaItem(MediaItems.queueFor(old).item, old.startAt.inWholeMilliseconds)
            fixture.configureNoManualGuard()
            sync.attach(player, { fixture.commandGeneration() }) { it.bookPosition() }
            assertTrue(sync.acceptSession(old, { true }) {})
            fixture.installServiceContinuityCallbacks()
            assertTrue(
                sync.acceptSession(next, { true }) {
                    fixture.advanceElapsedClock(2.seconds)
                    player.setMediaItem(MediaItems.queueFor(next).item, next.startAt.inWholeMilliseconds)
                },
            )
            scope.runCurrent()
            assertTrue(store.closing)
            assertEquals(10.minutes, store.published["b"])
            assertEquals(10.minutes, player.bookPosition())
            scope.playRewindAndPause(fixture, store)
            assertTrue(store.closing)
            assertTrue(store.reserved)
            assertTrue(store.sends.isEmpty())
            finish(store, fixture)
            assertFalse(store.reserved)
            assertEquals(store.journalPositions.last(), store.published["b"])
            sync.detach()
        }
    }

    private fun TestScope.playRewindAndPause(fixture: PlaybackServiceCommandContinuityFixture, store: Store) {
        val player = fixture.player
        val service = fixture.service
        assertTrue(service.playbackCommandEffects.play(player, { true }) {})
        // Robolectric never renders the synthetic track. Deliver its playback edges to the real listener.
        val events = fixture.playbackField<Player.Listener>("servicePlayerEvents")
        fixture.reportedIsPlaying = true
        events.onIsPlayingChanged(true)
        assertTrue(player.playWhenReady && player.isPlaying)
        fixture.advanceElapsedClock(2.seconds)
        fixture.seek(5.minutes)
        runCurrent()
        assertEquals(5.minutes, player.bookPosition())
        assertEquals(5.minutes, store.journalPositions.last())
        val writesBeforePause = store.journalPositions.size
        assertNull(fixture.forwarding.handleSetPlayWhenReady(false).get())
        fixture.reportedIsPlaying = false
        events.onIsPlayingChanged(false)
        runCurrent()
        assertFalse(player.playWhenReady)
        assertTrue(store.journalPositions.size > writesBeforePause)
        assertEquals(5.minutes, store.journalPositions.last())
    }

    private class Store(
        private val holdFirstWrite: Boolean = false,
        var failWrites: Boolean = false,
        val offline: Boolean = false,
    ) : TestSessionSyncRepository() {
        val release = CompletableDeferred<Unit>()
        val releaseWrite = CompletableDeferred<Unit>()
        val checkpoints = mutableListOf<Duration>()
        val savedAt = mutableListOf<Instant>()
        lateinit var openedAt: Instant
        var firstWriteStarted = false
        var reserved = false
        var listened = Duration.ZERO
        val published = mutableMapOf<String, Duration>()
        val journalPositions = mutableListOf<Duration>()
        val sentAt = mutableListOf<Instant>()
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
                return AppResult.Success(Unit)
            }
        }

        override suspend fun prepareSession(session: PlaybackSession, startedAt: Instant): AppResult<String> {
            val key = session.bookId.value
            if (key == "b") openedAt = startedAt
            prepared[key] = session.startAt
            return AppResult.Success(key)
        }

        override suspend fun resolvePreparation(sessionId: String, installed: Boolean) {
            val start = checkNotNull(prepared.remove(sessionId))
            if (sessionId == "b") assertTrue(reserved)
            if (installed) published[sessionId] = start
        }

        override suspend fun checkpointPosition(
            sessionId: String,
            profileId: ProfileId,
            bookId: LibraryItemId,
            position: Duration,
            updatedAt: Instant,
        ): AppResult<Unit> {
            assertEquals("b", sessionId)
            assertEquals(ProfileId("profile-a"), profileId)
            assertEquals(LibraryItemId("b"), bookId)
            assertTrue(sessionId in published)
            assertTrue(reserved)
            firstWriteStarted = true
            if (holdFirstWrite) releaseWrite.await()
            if (failWrites) return AppResult.Failure(AppError.Storage("test write failed"))
            assertTrue(reserved)
            checkpoints += position
            savedAt += updatedAt
            published[sessionId] = position
            return AppResult.Success(Unit)
        }

        override suspend fun checkpointForChange(
            sessionId: String,
            progress: SessionProgress,
            updatedAt: Instant,
        ): AppResult<BookChangeClose> {
            assertEquals("a", sessionId)
            published[sessionId] = progress.position
            return AppResult.Success(object : BookChangeClose {
                override fun reserveSuccessor(sessionId: String) {
                    assertEquals("b", sessionId)
                    reserved = true
                }

                override suspend fun send(): AppResult<SyncOutcome> {
                    closing = true
                    this@Store.release.await()
                    closing = false
                    return AppResult.Success(SyncOutcome.Accepted)
                }

                override fun release() {
                    reserved = false
                }
            })
        }

        override suspend fun closeSession(
            sessionId: String,
            progress: SessionProgress,
            updatedAt: Instant,
            trigger: SyncTrigger,
        ) = syncOpenSession(sessionId, progress, updatedAt, trigger)

        override suspend fun syncOpenSession(
            sessionId: String,
            progress: SessionProgress,
            updatedAt: Instant,
            trigger: SyncTrigger,
        ): AppResult<SyncOutcome> {
            assertFalse(reserved || closing)
            published[sessionId] = progress.position
            sends += trigger
            sentAt += updatedAt
            listened += progress.timeListened
            return AppResult.Success(SyncOutcome.Accepted)
        }

        fun assertPauseSent() {
            assertTrue(SyncTrigger.Paused in sends)
            assertEquals(5.minutes, published["b"])
            assertEquals(2.seconds, listened)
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
