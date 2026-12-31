package com.example.shelfplayer.data.library

import com.example.shelfplayer.core.database.entity.SessionOutboxState
import com.example.shelfplayer.core.model.AppError
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.library.PlaybackSession
import com.example.shelfplayer.core.model.playback.OfflineSessionResult
import com.example.shelfplayer.core.model.playback.ServerProgress
import com.example.shelfplayer.core.model.playback.SessionProgress
import com.example.shelfplayer.core.model.playback.SyncTrigger
import com.example.shelfplayer.domain.repository.BookChangeClose
import com.example.shelfplayer.domain.repository.PlaybackOpenOwner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** PLAY-004 / PLAY-005. Use the actual Room queue across interrupted sends and restarts. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
internal class SessionUploadRecoveryTest : DelayedCloseFixture() {
    @Test
    fun `a new seek preserves deferred live listening`() = checkDeferredListening(0.seconds)

    @Test
    fun `another interval preserves deferred live listening`() = checkDeferredListening(7.seconds)

    private fun checkDeferredListening(more: Duration) = runTest {
        val switch = switchAndRewind(this)
        val stamp = Instant.ofEpochMilli(assertNotNull(database.sessionOutboxDao().find(switch.id)).updatedAt)
        release.complete(Unit)
        switch.closing.join()
        gateway.syncedProgress.clear()
        val pause = SessionProgress(5.minutes, session.duration, 4.seconds)
        assertIs<AppResult.Success<*>>(repository.syncOpenSession(switch.id, pause, stamp, SyncTrigger.Paused))
        assertEquals(4000L, assertNotNull(database.sessionOutboxDao().find(switch.id)).timeListenedMillis)
        assertTrue(gateway.syncedProgress.isEmpty())
        gateway.reportedProgress = server
        clock.advanceBy(more + 1.seconds)
        val moved = pause.copy(position = 3.minutes, timeListened = more)
        val result = repository.syncOpenSession(switch.id, moved, clock.now(), SyncTrigger.SeekCompleted)
        assertIs<AppResult.Success<*>>(result)
        applyUploadsOnServer()
        assertIs<AppResult.Success<*>>(repository.drainOutbox(profileId))
        val accepted = gateway.syncedProgress.map { it.timeListened } +
            gateway.uploaded.flatten().filter { it.id == switch.id }.map { it.progress.timeListened }
        assertEquals(4.seconds + more, accepted.fold(Duration.ZERO) { total, t -> total + t })
    }

    @Test
    fun `a deferred interval stays under one offline UUID through a later checkpoint and drain`() = runTest {
        val switch = switchAndRewind(this)
        val row = assertNotNull(database.sessionOutboxDao().find(switch.id))
        release.complete(Unit)
        switch.closing.join()
        gateway.syncedProgress.clear()
        val pause = SessionProgress(5.minutes, session.duration, 4.seconds)
        repository.syncOpenSession(switch.id, pause, Instant.ofEpochMilli(row.updatedAt), SyncTrigger.Paused)
        applyUploadsOnServer()
        assertEquals(AppResult.Success(1), repository.drainOutbox(profileId))
        clock.advanceBy(7.seconds)
        val extra = pause.copy(position = 307.seconds, timeListened = 7.seconds)
        val check = repository.checkpointForChange(switch.id, extra, clock.now())
        val checkpoint = assertIs<AppResult.Success<BookChangeClose>>(check).value
        assertTrue(checkpoint.listeningStored)
        checkpoint.send()
        checkpoint.release()
        assertEquals(AppResult.Success(1), repository.drainOutbox(profileId))
        val history = gateway.uploaded.flatten().filter { it.id == switch.id }
        assertEquals(listOf(4.seconds, 11.seconds), history.map { it.progress.timeListened })
        assertTrue(gateway.syncedProgress.isEmpty())
    }

    @Test
    fun `a partial reply cannot reverse the rewind when old history retries`() = runTest {
        queueHistory(50)
        val prior = openId(remoteSessionId = null)
        val earlier = SessionProgress(20.minutes, session.duration, 3.seconds)
        val observed = clock.now().plusSeconds(1)
        assertIs<AppResult.Success<*>>(repository.closeSession(prior, earlier, observed, SyncTrigger.BookChanged))
        val rewind = queueRewind()
        applyUploadsOnServer()
        val accept = gateway.offlineResults
        gateway.offlineResults = { rows ->
            accept(rows.filterNot { it.id == prior }) + OfflineSessionResult(prior, false, false)
        }
        val owner = PlaybackOpenOwner(profileId, StubProfileRepository(profileId).activeProfileGeneration())
        val opened = assertIs<AppResult.Success<PlaybackSession>>(playback().openSession(owner, book)).value
        assertEquals(5.minutes, opened.startAt)
        assertTrue(gateway.uploaded.last().any { it.id == rewind })
        // A tied successor is still needed for replay even after normal retention expires.
        clock.advanceBy(8.days)
        assertIs<AppResult.Success<*>>(repository.drainOutbox(profileId))
        restart()
        gateway.offlineResults = accept
        assertIs<AppResult.Success<*>>(repository.drainOutbox(profileId))
        val retried = gateway.uploaded.last().filter { it.bookId == book }
        assertEquals(listOf(prior, rewind), retried.map { it.id })
        assertEquals(listOf(3.seconds, 4.seconds), retried.map { it.progress.timeListened })
        assertEquals(true, database.sessionOutboxDao().find(prior)?.wasProgressApplied)
        assertEquals(SessionOutboxState.SYNCED, database.sessionOutboxDao().find(rewind)?.state)
        assertEquals(AppResult.Success(0), repository.drainOutbox(profileId))
        assertEquals(5.minutes, server.position)
        clock.advanceBy(8.days)
        repository.drainOutbox(profileId)
        assertNull(database.sessionOutboxDao().find(prior))
        assertNull(database.sessionOutboxDao().find(rewind))
    }

    @Test
    fun `a background batch leaves a pair of tied observations together across the limit`() = runTest {
        queueHistory(49)
        val prior = openId(remoteSessionId = null)
        val earlier = SessionProgress(20.minutes, session.duration, 3.seconds)
        val observed = clock.now().plusSeconds(1)
        assertIs<AppResult.Success<*>>(repository.closeSession(prior, earlier, observed, SyncTrigger.BookChanged))
        val rewind = queueRewind()
        applyUploadsOnServer()
        assertEquals(AppResult.Success(49), repository.drainOutbox(profileId))
        assertEquals(AppResult.Success(2), repository.drainOutbox(profileId))
        assertEquals(listOf(prior, rewind), gateway.uploaded.last().map { it.id })
        assertEquals(5.minutes, server.position)
    }

    @Test
    fun `an untouched session after a failed upload cannot replace a pending rewind`() = runTest {
        queueHistory(51)
        val rewind = queueRewind()
        gateway.offlineResponses += AppResult.Failure(AppError.Network())
        applyUploadsOnServer()
        val owner = PlaybackOpenOwner(profileId, StubProfileRepository(profileId).activeProfileGeneration())
        val stale = assertIs<AppResult.Success<PlaybackSession>>(playback().openSession(owner, book)).value
        assertEquals(10.minutes, stale.startAt)
        clock.advanceBy(1.seconds)
        val id = assertIs<AppResult.Success<String>>(repository.prepareSession(stale, clock.now())).value
        repository.resolvePreparation(id, installed = true)
        assertEquals(SessionOutboxState.PENDING, database.sessionOutboxDao().find(rewind)?.state)
        restart()
        assertEquals(5.minutes, storedProgress().positionMillis.milliseconds)
        clock.advanceBy(1.seconds)
        val reopened = assertIs<AppResult.Success<PlaybackSession>>(playback().openSession(owner, book)).value
        repeat(2) { assertIs<AppResult.Success<*>>(repository.drainOutbox(profileId)) }
        assertEquals(SessionOutboxState.SYNCED, database.sessionOutboxDao().find(rewind)?.state)
        assertEquals(5.minutes to 5.minutes, reopened.startAt to server.position)
    }

    @Test
    fun `an untouched pause stays private but an actual seek on the same session wins`() = runTest {
        queueHistory(1)
        queueRewind()
        gateway.offlineResponses += AppResult.Failure(AppError.Network())
        applyUploadsOnServer()
        val owner = PlaybackOpenOwner(profileId, StubProfileRepository(profileId).activeProfileGeneration())
        val stale = assertIs<AppResult.Success<PlaybackSession>>(playback().openSession(owner, book)).value
        clock.advanceBy(1.seconds)
        val start = clock.now()
        val id = assertIs<AppResult.Success<String>>(repository.openSession(stale, start)).value
        val pause = SessionProgress(stale.startAt, stale.duration, Duration.ZERO)
        repository.syncOpenSession(id, pause, start, SyncTrigger.Paused)
        assertTrue(gateway.syncedProgress.isEmpty())
        clock.advanceBy(1.seconds)
        val seek = pause.copy(position = 2.minutes)
        repository.syncOpenSession(id, seek, clock.now(), SyncTrigger.SeekCompleted)
        assertEquals(listOf(seek), gateway.syncedProgress)
    }

    @Test
    fun `an open waits for a live pause before asking for progress`() = runTest {
        seedBook()
        val id = assertIs<AppResult.Success<String>>(repository.openSession(session, clock.now())).value
        clock.advanceBy(1.seconds)
        val entered = CompletableDeferred<Unit>()
        auth.onRenew = {
            entered.complete(Unit)
            release.await()
        }
        gateway.syncResponses += AppResult.Failure(AppError.Authentication())
        gateway.onLiveWrite = { _, progress -> server = ServerProgress(progress.position, clock.now(), false) }
        val pause = async {
            val progress = SessionProgress(5.minutes, session.duration, 4.seconds)
            repository.syncOpenSession(id, progress, clock.now(), SyncTrigger.Paused)
        }
        entered.await()
        val owner = PlaybackOpenOwner(profileId, StubProfileRepository(profileId).activeProfileGeneration())
        val opening = async { playback().openSession(owner, book) }
        // Unrelated lookups proceed while this book waits for its pending live send.
        repository.awaitReservedPosition(profileId, LibraryItemId("unrelated"))
        val waiting = async { repository.awaitReservedPosition(profileId, book) }
        runCurrent()
        val premature = waiting.isCompleted
        release.complete(Unit)
        waiting.await()
        assertFalse(premature)
        assertIs<AppResult.Success<*>>(pause.await())
        val ready = assertIs<AppResult.Success<PlaybackSession>>(opening.await()).value
        assertEquals(5.minutes, server.position)
        assertEquals(server.position, ready.startAt)
    }
}
