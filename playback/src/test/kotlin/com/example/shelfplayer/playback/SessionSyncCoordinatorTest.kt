package com.example.shelfplayer.playback

import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import com.example.shelfplayer.core.common.log.LogEvent
import com.example.shelfplayer.core.common.log.Logger
import com.example.shelfplayer.core.common.time.AppClock
import com.example.shelfplayer.core.model.AppError
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.library.PlaybackSession
import com.example.shelfplayer.core.model.playback.SessionProgress
import com.example.shelfplayer.core.model.playback.SessionSyncDiagnostics
import com.example.shelfplayer.core.model.playback.SyncOutcome
import com.example.shelfplayer.core.model.playback.SyncTrigger
import com.example.shelfplayer.core.testing.TestAppClock
import com.example.shelfplayer.domain.playback.ResumeBaseline
import com.example.shelfplayer.domain.repository.BookChangeClose
import com.example.shelfplayer.domain.repository.SessionSyncRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.lang.reflect.Proxy
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SessionSyncCoordinatorTest {

    @Test
    fun `retiring a rejected handoff without a player snapshot releases the held interval`() = runTest {
        val current = LibraryItemId("current")
        val records = RecordingSessionSyncRepository()
        var accepted = true
        var held = false
        val repository = object : SessionSyncRepository by records {
            override suspend fun checkpointForChange(
                sessionId: String,
                progress: SessionProgress,
                updatedAt: Instant,
            ): AppResult<BookChangeClose> {
                assertEquals(12.seconds, progress.timeListened)
                held = true
                accepted = false
                return AppResult.Success(object : BookChangeClose {
                    override suspend fun send(): AppResult<SyncOutcome> =
                        error("rejected switch closed the live session")

                    override fun release() {
                        held = false
                    }
                })
            }
        }
        val clock = TestAppClock()
        val coordinator = coordinator(repository, clock, PlaybackVolumeEffects(clock))
        var position = 42.minutes
        coordinator.attach(playerFor(current)) { position }
        assertTrue(coordinator.acceptSession(session(current), { true }) {})
        coordinator.onPlayingChanged(true)
        clock.advanceBy(12.seconds)
        assertFalse(coordinator.acceptSession(session(LibraryItemId("next")), { accepted }) {})
        assertTrue(held)
        position = Duration.ZERO
        coordinator.onShutdown()
        coordinator.detach()
        runCurrent()

        assertFalse(held, "the previous session has no owner left to send its checkpoint")
        assertEquals(0, records.closeCalls)
    }

    @Test
    fun `shutdown without a snapshot while a checkpoint commits releases its later reservation`() = runTest {
        val current = LibraryItemId("current")
        val records = RecordingSessionSyncRepository()
        var position = 42.minutes
        var released = false
        lateinit var subject: SessionSyncCoordinator
        subject = coordinator(object : SessionSyncRepository by records {
            override suspend fun checkpointForChange(
                sessionId: String,
                progress: SessionProgress,
                updatedAt: Instant,
            ): AppResult<BookChangeClose> {
                position = Duration.ZERO
                subject.onShutdown()
                subject.detach()
                return AppResult.Success(object : BookChangeClose {
                    override suspend fun send(): AppResult<SyncOutcome> = error("shutdown invalidated the switch")
                    override fun release() {
                        released = true
                    }
                })
            }
        })
        subject.attach(playerFor(current)) { position }
        assertTrue(subject.acceptSession(session(current), { true }) {})
        assertFalse(subject.acceptSession(session(LibraryItemId("next")), { true }) {})
        runCurrent()

        assertTrue(released)
        assertEquals(0, records.closeCalls)
    }

    @Test
    fun `an offline switch adds only the listening after the outgoing checkpoint`() = slowSwitch(offline = true)

    @Test
    fun `a live switch sends one close through the actual handoff position`() = slowSwitch(offline = false)

    @Test
    fun `a refused final checkpoint still delivers the durable outgoing interval`() =
        slowSwitch(offline = false, declineRefresh = true)

    @Test
    fun `a live session moved to batch delivery adds only audio since the checkpoint`() =
        slowSwitch(offline = false, deferred = true)

    private fun slowSwitch(offline: Boolean, declineRefresh: Boolean = false, deferred: Boolean = false) = runTest {
        val current = LibraryItemId("current")
        val next = LibraryItemId("next")
        val records = RecordingSessionSyncRepository()
        val store = DelayedSwitchStore(records, declineRefresh, deferred)
        val clock = TestAppClock()
        val coordinator = coordinator(store, clock, PlaybackVolumeEffects(clock))
        var position = 42.minutes
        coordinator.attach(playerFor(current)) { position }
        val first = session(current)
        val outgoing = if (offline) first.copy(id = "") else first
        assertTrue(coordinator.acceptSession(outgoing, { true }) {})
        coordinator.onPlayingChanged(true)
        clock.advanceBy(12.seconds)
        val opening = async {
            coordinator.acceptSession(session(next), { true }) {
                coordinator.attach(playerFor(next)) { 10.minutes }
            }
        }
        assertEquals(12.seconds, store.entered.await().timeListened)
        position += 3.seconds
        clock.advanceBy(3.seconds)
        store.resume.complete(Unit)
        assertTrue(opening.await())
        runCurrent()

        assertEquals(1, records.closeCalls)
        assertEquals(SyncTrigger.BookChanged, records.lastCloseTrigger)
        assertEquals(2, store.attempts)
        val expected = when {
            declineRefresh -> 12.seconds
            offline || deferred -> 3.seconds
            else -> 15.seconds
        }
        assertEquals(expected, records.lastClosedProgress?.timeListened)
        assertEquals(if (declineRefresh) 42.minutes else position, records.lastClosedProgress?.position)
        if (offline || deferred) assertEquals(15.seconds, store.committed)
        assertEquals(0, store.held)
        assertFalse(store.reserved)

        clock.advanceBy(2.seconds)
        assertTrue(coordinator.sync(SyncTrigger.Paused))
        assertEquals("local-next", records.lastSyncedSession)
        assertEquals(2.seconds, records.lastSyncedProgress?.timeListened)
        coordinator.detach()
    }

    @Test
    fun `cancellation during an offline checkpoint records the interval exactly once`() = runTest {
        val current = LibraryItemId("current")
        val records = RecordingSessionSyncRepository()
        val reached = CompletableDeferred<SessionProgress>()
        val store = CompletableDeferred<Unit>()
        var committed = Duration.ZERO
        val repository = object : SessionSyncRepository by records {
            override suspend fun checkpointForChange(
                sessionId: String,
                progress: SessionProgress,
                updatedAt: Instant,
            ): AppResult<BookChangeClose> {
                reached.complete(progress)
                store.await()
                committed += progress.timeListened
                return records.checkpointForChange(sessionId, progress, updatedAt)
            }
        }
        val clock = TestAppClock()
        val coordinator = coordinator(repository, clock, PlaybackVolumeEffects(clock))
        coordinator.attach(playerFor(current)) { 42.minutes }
        assertTrue(coordinator.acceptSession(session(current).copy(id = ""), { true }) {})
        coordinator.onPlayingChanged(true)
        clock.advanceBy(12.seconds)
        val opening = async {
            coordinator.acceptSession(session(LibraryItemId("next")), { true }) { error("cancelled book installed") }
        }
        assertEquals(12.seconds, reached.await().timeListened)
        opening.cancel()
        clock.advanceBy(3.seconds)
        store.complete(Unit)
        opening.join()
        assertTrue(opening.isCancelled)
        assertTrue(coordinator.sync(SyncTrigger.Paused))
        coordinator.detach()
        assertEquals(12.seconds, committed)
        assertEquals(3.seconds, records.lastSyncedProgress?.timeListened)
        assertEquals("local-current", records.lastSyncedSession)
    }

    @Test
    fun `an offline checkpoint refused before commit leaves the interval for the next pause`() = runTest {
        val current = LibraryItemId("current")
        val records = RecordingSessionSyncRepository()
        val repository = object : SessionSyncRepository by records {
            override suspend fun checkpointForChange(
                sessionId: String,
                progress: SessionProgress,
                updatedAt: Instant,
            ): AppResult<BookChangeClose> = AppResult.Failure(AppError.Conflict(summary = "missing row"))
        }
        val clock = TestAppClock()
        val coordinator = coordinator(repository, clock, PlaybackVolumeEffects(clock))
        coordinator.attach(playerFor(current)) { 42.minutes }
        assertTrue(coordinator.acceptSession(session(current).copy(id = ""), { true }) {})
        coordinator.onPlayingChanged(true)
        clock.advanceBy(12.seconds)
        assertFalse(coordinator.acceptSession(session(LibraryItemId("next")), { true }) {})
        assertTrue(coordinator.sync(SyncTrigger.Paused))
        assertEquals(12.seconds, records.lastSyncedProgress?.timeListened)
        coordinator.detach()
    }

    @Test
    fun `a ten second outbox drain does not move the next sync from sixty to seventy seconds`() = runTest {
        val records = RecordingSessionSyncRepository()
        val coordinator = withSlowDrain(records, 10.seconds)
        coordinator.onSessionOpened(session(INTERVAL_BOOK))
        advanceTimeBy(59_999)
        assertEquals(1, records.syncCalls)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, records.syncCalls)
        coordinator.detach()
        advanceTimeBy(60_000)
        assertEquals(2, records.syncCalls)
    }

    @Test
    fun `a long drain skips missed intervals without bursts or blocking manual pause sync`() = runTest {
        val records = RecordingSessionSyncRepository()
        val coordinator = withSlowDrain(records, 35.seconds)
        coordinator.onSessionOpened(session(INTERVAL_BOOK))
        advanceTimeBy(61_000)
        assertEquals(1, records.syncCalls)
        assertTrue(coordinator.sync(SyncTrigger.Paused))
        advanceTimeBy(29_000)
        assertEquals(2, records.syncCalls)
        runCurrent()
        assertEquals(3, records.syncCalls)
        coordinator.detach()
    }

    private fun kotlinx.coroutines.test.TestScope.withSlowDrain(
        records: RecordingSessionSyncRepository,
        latency: Duration,
    ): SessionSyncCoordinator {
        val clock = object : AppClock by TestAppClock() {
            override fun elapsed() = testScheduler.currentTime.milliseconds
        }
        val repository = object : SessionSyncRepository by records {
            override suspend fun drainOutbox(profileId: ProfileId?): AppResult<Int> {
                delay(latency.inWholeMilliseconds)
                return AppResult.Success(0)
            }
        }
        val coordinator = coordinator(repository, clock, PlaybackVolumeEffects(clock))
        coordinator.attach(playerFor(INTERVAL_BOOK, position = 12.minutes)) { it.bookPosition() }
        return coordinator
    }

    @Test
    fun `queued old pause cannot snapshot the successor after waiting for session ownership`() = runTest {
        val repository = BlockingSessionSyncRepository()
        val coordinator = coordinator(repository)
        val oldBook = LibraryItemId("old-pause")
        val newBook = LibraryItemId("new-session")
        coordinator.attach(playerFor(oldBook, position = 12.minutes)) { it.bookPosition() }
        repository.allowNextOpen()
        coordinator.onSessionOpened(session(oldBook))
        repository.started.receive()

        val opening = async(start = CoroutineStart.UNDISPATCHED) { coordinator.onSessionOpened(session(newBook)) }
        repository.started.receive()
        var oldCommandCurrent = true
        val queued = async(start = CoroutineStart.UNDISPATCHED) {
            coordinator.sync(SyncTrigger.Paused) { oldCommandCurrent }
        }
        assertFalse(queued.isCompleted)
        oldCommandCurrent = false
        coordinator.attach(playerFor(newBook, position = 44.minutes)) { it.bookPosition() }
        repository.allowNextOpen()
        opening.await()

        assertFalse(queued.await(), "authorization must be rechecked inside the serialized snapshot")
        assertEquals(null, repository.lastSyncedSession, "the old pause must not upload the successor")
        coordinator.detach()
    }

    @Test
    fun `a superseded prepared session does not open a row or publish bookkeeping`() = runTest {
        val repository = RecordingSessionSyncRepository()
        val coordinator = coordinator(repository)
        var published = false

        val accepted = coordinator.acceptSession(session(LibraryItemId("old")), { false }) { published = true }

        assertFalse(accepted)
        assertFalse(published)
        assertEquals(0, repository.openCalls)
    }

    @Test
    fun `supersession during durable open cannot publish or replace the live session`() = runTest {
        val repository = BlockingSessionSyncRepository()
        val coordinator = coordinator(repository)
        val book = LibraryItemId("book-a")
        coordinator.attach(playerFor(book, position = 42.minutes)) { it.bookPosition() }
        repository.allowNextOpen()
        coordinator.onSessionOpened(session(book))
        repository.started.receive()
        var current = true
        var published = false
        val accepting = async(start = CoroutineStart.UNDISPATCHED) {
            coordinator.acceptSession(session(LibraryItemId("book-b")), { current }) { published = true }
        }
        repository.started.receive()
        current = false
        repository.allowNextOpen()

        assertFalse(accepting.await())
        assertFalse(published)
        coordinator.sync(SyncTrigger.Paused)
        assertEquals("local-book-a", repository.lastSyncedSession)
        assertEquals(0, repository.closeCalls)
        coordinator.detach()
    }

    @Test
    fun `a failed newer book leaves the original owner live when superseding a delayed checkpoint`() = runTest {
        val current = LibraryItemId("current")
        val first = LibraryItemId("first")
        val latest = LibraryItemId("latest")
        val records = RecordingSessionSyncRepository()
        val checkpoint = CompletableDeferred<SessionProgress>()
        val release = CompletableDeferred<Unit>()
        val repository = object : SessionSyncRepository by records {
            override suspend fun prepareSession(session: PlaybackSession, startedAt: Instant): AppResult<String> =
                if (session.bookId == latest) {
                    AppResult.Failure(AppError.Network())
                } else {
                    records.openSession(session, startedAt)
                }

            override suspend fun checkpointForChange(
                sessionId: String,
                progress: SessionProgress,
                updatedAt: Instant,
            ): AppResult<BookChangeClose> {
                checkpoint.complete(progress)
                release.await()
                return records.checkpointForChange(sessionId, progress, updatedAt)
            }
        }
        val clock = TestAppClock()
        val coordinator = coordinator(repository, clock, PlaybackVolumeEffects(clock))
        var position = 42.minutes
        coordinator.attach(playerFor(current)) { position }
        val installed = mutableListOf<LibraryItemId>()
        assertTrue(coordinator.acceptSession(session(current), { true }) { installed += current })
        coordinator.onPlayingChanged(true)
        clock.advanceBy(12.seconds)
        var selected = first
        val opening = async(start = CoroutineStart.UNDISPATCHED) {
            coordinator.acceptSession(session(first), { selected == first }) { installed += first }
        }
        val captured = checkpoint.await()
        selected = latest
        val replacement = async(start = CoroutineStart.UNDISPATCHED) {
            coordinator.acceptSession(session(latest), { selected == latest }) { installed += latest }
        }
        release.complete(Unit)

        assertEquals(42.minutes, captured.position)
        assertFalse(opening.await())
        assertFalse(replacement.await())
        assertEquals(listOf(current), installed)
        position = 39.minutes
        assertTrue(coordinator.sync(SyncTrigger.Paused), "the audible book lost its sync owner")
        assertEquals("local-current", records.lastSyncedSession)
        assertEquals(position, records.lastSyncedProgress?.position)
        assertEquals(12.seconds, records.lastSyncedProgress?.timeListened, "the live interval was never sent")
        assertEquals(0, records.closeCalls, "the audible session must still accept future checkpoints")
        coordinator.detach()
    }

    @Test
    fun `a seek during the outgoing checkpoint revokes even an otherwise authorized replacement`() = runTest {
        val records = RecordingSessionSyncRepository()
        var generation = 0L
        var position = 42.minutes
        val resolutions = mutableListOf<Pair<String, Boolean>>()
        val coordinator = coordinator(object : SessionSyncRepository by records {
            override suspend fun checkpointForChange(
                sessionId: String,
                progress: SessionProgress,
                updatedAt: Instant,
            ): AppResult<BookChangeClose> {
                delay(1)
                generation++
                position = 39.minutes
                return records.checkpointForChange(sessionId, progress, updatedAt)
            }

            override suspend fun resolvePreparation(sessionId: String, installed: Boolean) {
                resolutions += sessionId to installed
            }
        })
        val original = LibraryItemId("original")
        coordinator.attach(playerFor(original), commandGeneration = { generation }) { position }
        assertTrue(coordinator.acceptSession(session(original), { true }) {})
        var installed = false
        assertFalse(coordinator.acceptSession(session(LibraryItemId("new")), { true }) { installed = true })
        assertFalse(installed)
        assertEquals(listOf("local-original" to true, "local-new" to false), resolutions)
        assertEquals(0, records.closeCalls)
        assertTrue(coordinator.sync(SyncTrigger.SeekCompleted))
        assertEquals("local-original", records.lastSyncedSession)
        assertEquals(position, records.lastSyncedProgress?.position)
        coordinator.detach()
    }

    @Test
    fun `app cancellation at handoff publishes locally and unlocks without a remote close`() = runTest {
        val records = RecordingSessionSyncRepository()
        val original = LibraryItemId("original")
        val next = LibraryItemId("next")
        val published = mutableListOf<String>()
        var released = false
        val coordinator = coordinator(object : SessionSyncRepository by records {
            override suspend fun checkpointForChange(
                sessionId: String,
                progress: SessionProgress,
                updatedAt: Instant,
            ): AppResult<BookChangeClose> = AppResult.Success(object : BookChangeClose {
                override suspend fun send(): AppResult<SyncOutcome> = error("cancelled app must not close remotely")
                override fun release() {
                    released = true
                }
            })

            override suspend fun resolvePreparation(sessionId: String, installed: Boolean) {
                delay(1)
                if (installed) published += sessionId
            }
        })
        coordinator.attach(playerFor(original)) { it.bookPosition() }
        coordinator.onSessionOpened(session(original))
        val accepted = coordinator.acceptSession(session(next), { true }) {
            coordinator.attach(playerFor(next)) { it.bookPosition() }
            backgroundScope.cancel()
        }
        assertTrue(accepted)
        advanceTimeBy(2)
        val pause = async(start = CoroutineStart.UNDISPATCHED) { coordinator.sync(SyncTrigger.Paused) }
        runCurrent()
        assertTrue(released, "publication leaked the previous live reservation")
        assertTrue(pause.isCompleted, "publication leaked the gate")
        assertTrue(pause.await())
        assertEquals(listOf("local-next"), published)
        assertEquals("local-next", records.lastSyncedSession)
        assertEquals(0, records.closeCalls)
        coordinator.detach()
    }

    @Test
    fun `the replacement returns to Media3 before the old remote close but later writes remain ordered`() = runTest {
        val records = RecordingSessionSyncRepository()
        val closing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val repository = object : SessionSyncRepository by records {
            override suspend fun checkpointForChange(
                sessionId: String,
                progress: SessionProgress,
                updatedAt: Instant,
            ): AppResult<BookChangeClose> = AppResult.Success(
                BookChangeClose {
                    closing.complete(Unit)
                    release.await()
                    records.closeSession(sessionId, progress, updatedAt, SyncTrigger.BookChanged)
                },
            )
        }
        val coordinator = coordinator(repository)
        val original = LibraryItemId("original")
        val next = LibraryItemId("next")
        coordinator.attach(playerFor(original)) { it.bookPosition() }
        assertTrue(coordinator.acceptSession(session(original), { true }) {})
        val handoff = async(start = CoroutineStart.UNDISPATCHED) {
            coordinator.acceptSession(session(next), { true }) {
                coordinator.attach(playerFor(next)) { it.bookPosition() }
            }
        }
        closing.await()
        runCurrent()
        val returnedBeforeClose = handoff.isCompleted
        val pause = async(start = CoroutineStart.UNDISPATCHED) { coordinator.sync(SyncTrigger.Paused) }
        assertFalse(pause.isCompleted)
        release.complete(Unit)

        assertTrue(handoff.await())
        assertTrue(pause.await())
        assertTrue(returnedBeforeClose, "the player handoff waited for the previous book's server")
        assertEquals(1, records.closeCalls)
        assertEquals("local-next", records.lastSyncedSession)
        coordinator.detach()
    }

    @Test
    fun `cancelling a prepared durable open keeps the existing live session`() = runTest {
        val repository = BlockingSessionSyncRepository()
        val coordinator = coordinator(repository)
        val book = LibraryItemId("book-a")
        coordinator.attach(playerFor(book)) { it.bookPosition() }
        repository.allowNextOpen()
        coordinator.onSessionOpened(session(book))
        repository.started.receive()
        val accepting = async(start = CoroutineStart.UNDISPATCHED) {
            coordinator.acceptSession(session(LibraryItemId("book-b")), { true }) { error("cancelled open published") }
        }
        repository.started.receive()

        accepting.cancelAndJoin()
        coordinator.sync(SyncTrigger.Paused)

        assertTrue(accepting.isCancelled)
        assertEquals("local-book-a", repository.lastSyncedSession)
        assertEquals(0, repository.closeCalls)
        coordinator.detach()
    }

    @Test
    fun `opening a session does not return before its outbox row exists`() = runTest {
        val repository = BlockingSessionSyncRepository()
        val coordinator = coordinator(repository)
        val book = LibraryItemId("book-a")

        val opening = async(start = CoroutineStart.UNDISPATCHED) {
            coordinator.onSessionOpened(session(book))
        }

        assertEquals(book, repository.started.receive())
        assertFalse(opening.isCompleted, "the caller must still be waiting for the durable open")

        repository.allowNextOpen()
        opening.await()

        assertEquals(listOf(book), repository.opened)
    }

    @Test
    fun `two book openings cannot overtake each other`() = runTest {
        val repository = BlockingSessionSyncRepository()
        val coordinator = coordinator(repository)
        val firstBook = LibraryItemId("book-a")
        val secondBook = LibraryItemId("book-b")

        val first = async(start = CoroutineStart.UNDISPATCHED) {
            coordinator.onSessionOpened(session(firstBook))
        }
        assertEquals(firstBook, repository.started.receive())

        val second = async(start = CoroutineStart.UNDISPATCHED) {
            coordinator.onSessionOpened(session(secondBook))
        }

        assertTrue(
            repository.started.tryReceive().isFailure,
            "the second open must wait behind the first transition",
        )

        repository.allowNextOpen()
        first.await()

        assertEquals(secondBook, repository.started.receive())
        assertFalse(second.isCompleted, "the second caller must also wait for its own durable row")

        repository.allowNextOpen()
        second.await()

        assertEquals(listOf(firstBook, secondBook), repository.opened)
    }

    @Test
    fun `a player snapshot from another book is never synced into the active session`() = runTest {
        val repository = RecordingSessionSyncRepository()
        val coordinator = coordinator(repository)
        val activeBook = LibraryItemId("book-a")

        coordinator.onSessionOpened(session(activeBook))
        coordinator.attach(playerFor(LibraryItemId("book-b"))) { it.bookPosition() }

        val accepted = coordinator.sync(SyncTrigger.Interval)

        assertFalse(accepted)
        assertEquals(0, repository.syncCalls)
    }

    @Test
    fun `new book during a queued sync cannot move the old session position`() = runTest {
        val repository = RecordingSessionSyncRepository()
        val coordinator = coordinator(repository)
        val old = LibraryItemId("book-a")
        val incoming = LibraryItemId("book-b")
        coordinator.onSessionOpened(session(old))
        coordinator.attach(playerFor(incoming, position = 17.seconds)) { it.bookPosition() }

        assertFalse(coordinator.sync(SyncTrigger.Paused))
        assertEquals(0, repository.syncCalls)
        coordinator.onShutdown()
        runCurrent()
        assertEquals(0, repository.closeCalls, "teardown must not close old session with new book position")
        coordinator.detach()
    }

    @Test
    fun `same book from a different profile cannot sync or close the departing session`() = runTest {
        val repository = RecordingSessionSyncRepository()
        val coordinator = coordinator(repository)
        val book = LibraryItemId("book-a")
        coordinator.onSessionOpened(session(book))
        coordinator.attach(playerFor(book, position = 47.seconds, owner = "profile-b")) { it.bookPosition() }

        assertFalse(coordinator.sync(SyncTrigger.Paused))
        assertEquals(0, repository.syncCalls)
        coordinator.onShutdown()
        coordinator.detach()
        runCurrent()
        assertEquals(0, repository.closeCalls, "profile-b progress must not close profile-a's session")
    }

    @Test
    fun `zero player snapshot is never synced into the active session`() = runTest {
        val repository = RecordingSessionSyncRepository()
        val coordinator = coordinator(repository)
        val book = LibraryItemId("book-a")

        coordinator.onSessionOpened(session(book))
        coordinator.attach(playerFor(book, position = Duration.ZERO)) { it.bookPosition() }

        val accepted = coordinator.sync(SyncTrigger.TrackChanged)

        assertFalse(accepted)
        assertEquals(0, repository.syncCalls)
    }

    @Test
    fun `held resume metadata is never synced as an active playback position`() = runTest {
        val repository = RecordingSessionSyncRepository()
        val coordinator = coordinator(repository)
        val book = LibraryItemId("book-a")

        coordinator.onSessionOpened(session(book))
        coordinator.attach(playerFor(book, position = 42.seconds, resumePlaceholder = true)) { it.bookPosition() }

        val accepted = coordinator.sync(SyncTrigger.Interval)

        assertFalse(accepted)
        assertEquals(0, repository.syncCalls)
    }

    @Test
    fun `shutdown captures final snapshot before immediate player detach`() = runTest {
        val repository = RecordingSessionSyncRepository()
        val coordinator = coordinator(repository)
        val book = LibraryItemId("book-a")

        coordinator.onSessionOpened(session(book))
        coordinator.attach(playerFor(book, position = 42.seconds)) { it.bookPosition() }

        coordinator.onShutdown()
        coordinator.detach()
        runCurrent()

        assertEquals(1, repository.closeCalls)
        assertEquals(42.seconds, repository.lastClosedProgress?.position)
        assertEquals(SyncTrigger.ServiceShutdown, repository.lastCloseTrigger)
    }

    @Test
    fun `route verification interval is excluded from listened duration`() = runTest {
        val repository = RecordingSessionSyncRepository()
        val clock = TestAppClock()
        val volumeEffects = PlaybackVolumeEffects(clock)
        val coordinator = coordinator(repository, clock, volumeEffects)
        val book = LibraryItemId("book-a")
        val player = playerFor(book, playing = { true })
        volumeEffects.attach(player)
        coordinator.attach(player) { it.bookPosition() }
        coordinator.onSessionOpened(session(book))
        coordinator.onPlayingChanged(true)

        clock.advanceBy(2.minutes)
        val claim = requireNotNull(volumeEffects.acquireRouteMute(player))
        clock.advanceBy(5.minutes)
        assertTrue(volumeEffects.releaseRouteMute(claim))
        clock.advanceBy(3.minutes)
        coordinator.onShutdown()
        runCurrent()

        assertEquals(5.minutes, repository.lastClosedProgress?.timeListened)
    }

    @Test
    fun `verified unmute remembers current audible book without another raw Play`() = runTest {
        val repository = RecordingSessionSyncRepository()
        val clock = TestAppClock()
        val volumeEffects = PlaybackVolumeEffects(clock)
        val remembered = FakeRememberedBooks()
        val profile = ProfileId("profile-a")
        val book = LibraryItemId("book-a")
        val coordinator = coordinator(
            repository,
            clock,
            volumeEffects,
            RememberedBookRecorder(remembered, backgroundScope),
        )
        val player = playerFor(book, playing = { true })
        volumeEffects.attach(player)
        coordinator.attach(player) { it.bookPosition() }
        coordinator.onSessionOpened(session(book))
        val claim = requireNotNull(volumeEffects.acquireRouteMute(player))
        coordinator.onPlayingChanged(true)
        runCurrent()
        assertEquals(null, remembered.valueFor(profile), "route-muted playback is not remembered as audible")

        assertTrue(volumeEffects.releaseRouteMute(claim))
        runCurrent()

        assertEquals(book, remembered.valueFor(profile))
    }

    @Test
    fun `paused or retired route mute cleanup does not remember a book`() = runTest {
        val clock = TestAppClock()
        val volumeEffects = PlaybackVolumeEffects(clock)
        val remembered = FakeRememberedBooks()
        val profile = ProfileId("profile-a")
        val book = LibraryItemId("book-a")
        val coordinator = coordinator(
            RecordingSessionSyncRepository(),
            clock,
            volumeEffects,
            RememberedBookRecorder(remembered, backgroundScope),
        )
        val paused = playerFor(book, playing = { false })
        val successor = playerFor(LibraryItemId("book-b"), playing = { false })
        volumeEffects.attach(paused)
        coordinator.attach(paused) { it.bookPosition() }
        val pausedClaim = requireNotNull(volumeEffects.acquireRouteMute(paused))
        assertTrue(volumeEffects.releaseRouteMute(pausedClaim))
        runCurrent()
        assertEquals(null, remembered.valueFor(profile), "a paused verification cannot claim audible ownership")

        val retiredClaim = requireNotNull(volumeEffects.acquireRouteMute(paused))
        volumeEffects.attach(successor)
        assertTrue(volumeEffects.releaseRouteMute(retiredClaim))
        runCurrent()

        assertEquals(null, remembered.valueFor(profile), "retired-player cleanup cannot claim a successor book")
    }

    private companion object {
        val INTERVAL_BOOK = LibraryItemId("interval")
    }
}

/** The first write finishes after more audio has played. Only one checkpoint may close the book. */
private class DelayedSwitchStore(
    private val records: RecordingSessionSyncRepository,
    private val declineRefresh: Boolean,
    private val deferred: Boolean,
) : SessionSyncRepository by records {
    val entered = CompletableDeferred<SessionProgress>()
    val resume = CompletableDeferred<Unit>()
    var committed = Duration.ZERO
    var attempts = 0
    var held = 0
    var reserved = false

    override suspend fun resolvePreparation(sessionId: String, installed: Boolean) {
        if (sessionId == "local-next" && installed) assertTrue(reserved)
    }

    override suspend fun checkpointForChange(
        sessionId: String,
        progress: SessionProgress,
        updatedAt: Instant,
    ): AppResult<BookChangeClose> {
        assertEquals("local-current", sessionId)
        attempts++
        if (entered.complete(progress)) {
            resume.await()
        } else {
            assertTrue(reserved, "the new session became drainable during the second write")
            if (declineRefresh) return AppResult.Failure(AppError.Storage("Final checkpoint unavailable"))
        }
        committed += progress.timeListened
        held++
        return AppResult.Success(object : BookChangeClose {
            override val listeningStored = deferred
            private var protectsNext = false

            override fun reserveSuccessor(sessionId: String) {
                assertEquals("local-next", sessionId)
                assertFalse(reserved)
                protectsNext = true
                reserved = true
            }

            override suspend fun send(): AppResult<SyncOutcome> {
                assertTrue(reserved, "the new session became drainable before the old close")
                return records.closeSession(sessionId, progress, updatedAt, SyncTrigger.BookChanged)
            }

            override fun release() {
                if (protectsNext) reserved = false
                held--
            }
        })
    }
}

private class BlockingSessionSyncRepository : TestSessionSyncRepository() {
    val started = Channel<LibraryItemId>(Channel.UNLIMITED)
    val opened = mutableListOf<LibraryItemId>()
    private val permits = Channel<Unit>(Channel.UNLIMITED)
    var lastSyncedSession: String? = null
    var closeCalls = 0

    fun allowNextOpen() {
        permits.trySend(Unit).getOrThrow()
    }

    override suspend fun openSession(session: PlaybackSession, startedAt: Instant): AppResult<String> {
        started.send(session.bookId)
        permits.receive()
        opened += session.bookId
        return AppResult.Success("local-${session.bookId.value}")
    }

    override suspend fun syncOpenSession(
        sessionId: String,
        progress: SessionProgress,
        updatedAt: Instant,
        trigger: SyncTrigger,
    ): AppResult<SyncOutcome> {
        lastSyncedSession = sessionId
        return AppResult.Success(SyncOutcome.Accepted)
    }

    override suspend fun closeSession(
        sessionId: String,
        progress: SessionProgress,
        updatedAt: Instant,
        trigger: SyncTrigger,
    ): AppResult<SyncOutcome> {
        closeCalls += 1
        return AppResult.Success(SyncOutcome.Accepted)
    }

    override suspend fun drainOutbox(profileId: ProfileId?): AppResult<Int> = AppResult.Success(0)

    override fun observeDiagnostics(): Flow<SessionSyncDiagnostics> = emptyFlow()
}

private class RecordingSessionSyncRepository : TestSessionSyncRepository() {
    var openCalls = 0
    var lastSyncedSession: String? = null
        private set
    var lastSyncedProgress: SessionProgress? = null
        private set
    var syncCalls: Int = 0
        private set
    var closeCalls: Int = 0
        private set
    var lastClosedProgress: SessionProgress? = null
        private set
    var lastCloseTrigger: SyncTrigger? = null
        private set

    override suspend fun openSession(session: PlaybackSession, startedAt: Instant): AppResult<String> {
        openCalls += 1
        return AppResult.Success("local-${session.bookId.value}")
    }

    override suspend fun syncOpenSession(
        sessionId: String,
        progress: SessionProgress,
        updatedAt: Instant,
        trigger: SyncTrigger,
    ): AppResult<SyncOutcome> {
        syncCalls += 1
        lastSyncedSession = sessionId
        lastSyncedProgress = progress
        return AppResult.Success(SyncOutcome.Accepted)
    }

    override suspend fun closeSession(
        sessionId: String,
        progress: SessionProgress,
        updatedAt: Instant,
        trigger: SyncTrigger,
    ): AppResult<SyncOutcome> {
        closeCalls += 1
        lastClosedProgress = progress
        lastCloseTrigger = trigger
        return AppResult.Success(SyncOutcome.Accepted)
    }

    override suspend fun drainOutbox(profileId: ProfileId?): AppResult<Int> = AppResult.Success(0)

    override fun observeDiagnostics(): Flow<SessionSyncDiagnostics> = emptyFlow()
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun kotlinx.coroutines.test.TestScope.coordinator(repository: SessionSyncRepository): SessionSyncCoordinator {
    val clock = TestAppClock()
    return coordinator(repository, clock, volumeEffectsForTest(UnconfinedTestDispatcher(testScheduler), clock))
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun kotlinx.coroutines.test.TestScope.coordinator(
    repository: SessionSyncRepository,
    clock: AppClock,
    volumeEffects: PlaybackVolumeEffects,
    rememberedBookRecorder: RememberedBookRecorder = RememberedBookRecorder.None,
): SessionSyncCoordinator {
    val dispatcher = UnconfinedTestDispatcher(testScheduler)
    return SessionSyncCoordinator(
        repository = repository,
        baseline = ResumeBaseline(),
        clock = clock,
        logger = NO_OP_LOGGER,
        rememberedBookRecorder = rememberedBookRecorder,
        volumeEffects = volumeEffects,
        applicationScope = backgroundScope,
        mainDispatcher = dispatcher,
    )
}

private fun session(bookId: LibraryItemId) = PlaybackSession(
    id = "remote-${bookId.value}",
    profileId = ProfileId("profile-a"),
    bookId = bookId,
    title = "Test book",
    author = "Test author",
    coverUrl = null,
    startAt = 10.seconds,
    duration = 60.minutes,
    tracks = emptyList(),
    chapters = emptyList(),
)

private fun playerFor(
    bookId: LibraryItemId,
    position: Duration = 10.seconds,
    resumePlaceholder: Boolean = false,
    owner: String = "profile-a",
    playing: () -> Boolean = { false },
): Player {
    val extras = Bundle().apply {
        putString(MediaItems.KEY_OWNER_PROFILE_ID, owner)
        putBoolean(MediaItems.KEY_RESUME_PLACEHOLDER, resumePlaceholder)
    }
    val item = MediaItem.Builder()
        .setMediaId(bookId.value)
        .setMediaMetadata(MediaMetadata.Builder().setExtras(extras).build())
        .build()
    return Proxy.newProxyInstance(
        Player::class.java.classLoader,
        arrayOf(Player::class.java),
    ) { _, method, _ ->
        when (method.name) {
            "getCurrentMediaItem" -> item
            "getCurrentPosition" -> position.inWholeMilliseconds
            "getDuration" -> 60.minutes.inWholeMilliseconds
            "isPlaying" -> playing()
            else -> defaultValue(method.returnType)
        }
    } as Player
}

private fun defaultValue(type: Class<*>): Any? = when (type) {
    java.lang.Boolean.TYPE -> false
    java.lang.Byte.TYPE -> 0.toByte()
    java.lang.Short.TYPE -> 0.toShort()
    java.lang.Integer.TYPE -> 0
    java.lang.Long.TYPE -> 0L
    java.lang.Float.TYPE -> 0f
    java.lang.Double.TYPE -> 0.0
    java.lang.Character.TYPE -> '\u0000'
    else -> null
}

private val NO_OP_LOGGER = object : Logger {
    override fun log(event: LogEvent) = Unit
}
