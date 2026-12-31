package com.example.shelfplayer.data.library

import android.database.sqlite.SQLiteFullException
import com.example.shelfplayer.core.database.DatabaseTransactionRunner
import com.example.shelfplayer.core.database.RoomDatabaseTransactionRunner
import com.example.shelfplayer.core.database.dao.SessionOutboxDao
import com.example.shelfplayer.core.database.entity.PlaybackSessionEntity
import com.example.shelfplayer.core.database.entity.SessionOutboxState
import com.example.shelfplayer.core.model.AppError
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.playback.OfflineSessionResult
import com.example.shelfplayer.core.model.playback.ServerProgress
import com.example.shelfplayer.core.model.playback.SessionProgress
import com.example.shelfplayer.core.model.playback.SyncTrigger
import com.example.shelfplayer.domain.repository.BookChangeClose
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
internal class SessionPreparationTest : SessionSyncRepositoryFixture() {
    @Test
    fun `a live pause excludes its interval from a concurrent offline drain`() = checkLiveDelivery(closing = false)

    @Test
    fun `a shutdown close excludes its interval from a concurrent offline drain`() = checkLiveDelivery(closing = true)

    private fun checkLiveDelivery(closing: Boolean) = runTest {
        val id = openId()
        val progress = SessionProgress(40.minutes, 6.hours, 12.seconds)
        val delivering = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        gateway.syncResponses += AppResult.Failure(AppError.Authentication())
        auth.onRenew = {
            delivering.complete(Unit)
            release.await()
        }
        gateway.offlineResults = { rows -> rows.map { OfflineSessionResult(it.id, true, true) } }
        val live = async {
            if (closing) {
                repository.closeSession(id, progress, clock.now(), SyncTrigger.ServiceShutdown)
            } else {
                repository.syncOpenSession(id, progress, clock.now(), SyncTrigger.Paused)
            }
        }
        delivering.await()
        val drained = try {
            repository.drainOutbox(profileId)
        } finally {
            release.complete(Unit)
        }
        assertIs<AppResult.Success<*>>(live.await())
        assertEquals(listOf(progress), gateway.syncedProgress)
        assertEquals(AppResult.Success(0), drained)
        assertTrue(gateway.uploaded.isEmpty())
    }

    @Test
    fun `a rejected live switch keeps the interval out of the next drain and sends it once on pause`() = runTest {
        val id = openId()
        val first = SessionProgress(40.minutes, 6.hours, 12.seconds)
        assertIs<AppResult.Success<BookChangeClose>>(repository.checkpointForChange(id, first, clock.now()))
        // A newer Play drains before it tries to open. It can still fail and leave this session live.
        val offline = openId(remoteSessionId = null)
        gateway.offlineResults = { rows -> rows.map { OfflineSessionResult(it.id, true, true) } }
        assertEquals(AppResult.Success(1), repository.drainOutbox(profileId))
        assertEquals(listOf(offline), gateway.uploaded.flatten().map { it.id })

        val pause = first.copy(position = 39.minutes)
        repository.syncOpenSession(id, pause, clock.now(), SyncTrigger.Paused)
        assertEquals(listOf(pause), gateway.syncedProgress)
        assertEquals(AppResult.Success(0), repository.drainOutbox(profileId))
    }

    @Test
    fun `retiring a session without a final player snapshot permits a same process drain`() = runTest {
        val id = openId()
        val progress = SessionProgress(40.minutes, 6.hours, 12.seconds)
        val checkpoint = assertIs<AppResult.Success<BookChangeClose>>(
            repository.checkpointForChange(id, progress, clock.now()),
        ).value
        gateway.offlineResults = { rows -> rows.map { OfflineSessionResult(it.id, true, true) } }

        assertEquals(AppResult.Success(0), repository.drainOutbox(profileId))
        checkpoint.release()
        assertEquals(AppResult.Success(1), repository.drainOutbox(profileId))
        assertEquals(progress, gateway.uploaded.single().single().progress)
        checkpoint.send()
        assertEquals(0, gateway.closeCount)
    }

    @Test
    fun `retiring a stale checkpoint cannot expose a newer live pause`() = runTest {
        val id = openId()
        val progress = SessionProgress(40.minutes, 6.hours, 12.seconds)
        val checkpoint = assertIs<AppResult.Success<BookChangeClose>>(
            repository.checkpointForChange(id, progress, clock.now()),
        ).value
        gateway.syncResponses += AppResult.Failure(AppError.Authentication())
        gateway.offlineResults = { rows -> rows.map { OfflineSessionResult(it.id, true, true) } }
        auth.onRenew = {
            checkpoint.release()
            assertEquals(AppResult.Success(0), repository.drainOutbox(profileId))
        }

        repository.syncOpenSession(id, progress, clock.now(), SyncTrigger.Paused)
        assertEquals(listOf(progress), gateway.syncedProgress)
        assertTrue(gateway.uploaded.isEmpty())
    }

    @Test
    fun `a fresh process can drain the interrupted live checkpoint`() = runTest {
        val id = openId()
        val progress = SessionProgress(40.minutes, 6.hours, 12.seconds)
        assertIs<AppResult.Success<BookChangeClose>>(repository.checkpointForChange(id, progress, clock.now()))
        gateway.offlineResults = { rows -> rows.map { OfflineSessionResult(it.id, true, true) } }

        assertEquals(AppResult.Success(0), repository.drainOutbox(profileId))
        val restarted = newRepository()
        assertEquals(AppResult.Success(1), restarted.drainOutbox(profileId))
        assertEquals(progress, gateway.uploaded.single().single().progress)
        assertEquals(AppResult.Success(0), restarted.drainOutbox(profileId))
    }

    @Test
    fun `a live checkpoint stays private through close and a refusal releases it for retry`() = runTest {
        val id = openId()
        val progress = SessionProgress(40.minutes, 6.hours, 12.seconds)
        val close = assertIs<AppResult.Success<BookChangeClose>>(
            repository.checkpointForChange(id, progress, clock.now()),
        ).value
        assertEquals(AppResult.Success(0), repository.drainOutbox(profileId))
        gateway.syncResponses += AppResult.Failure(AppError.Authentication())
        gateway.syncResponses += AppResult.Failure(AppError.Network())
        auth.onRenew = { assertEquals(AppResult.Success(0), repository.drainOutbox(profileId)) }
        assertIs<AppResult.Failure>(close.send())
        gateway.offlineResults = { rows -> rows.map { OfflineSessionResult(it.id, true, true) } }

        assertEquals(AppResult.Success(1), repository.drainOutbox(profileId))
        assertEquals(progress, gateway.uploaded.single().single().progress)
        assertEquals(2, gateway.closeCount)
    }

    @Test
    fun `an older drain cannot repair progress by uploading the new live checkpoint`() = runTest {
        val id = openId()
        val progress = SessionProgress(40.minutes, 6.hours, 12.seconds)
        gateway.offlineResults = { rows ->
            val sent = rows.single()
            if (sent.progress.position == 0.seconds) {
                clock.advanceBy(1.seconds)
                assertIs<AppResult.Success<BookChangeClose>>(repository.checkpointForChange(id, progress, clock.now()))
                clock.advanceBy(1.seconds)
                gateway.reportedProgress = ServerProgress(sent.progress.position, clock.now(), isFinished = false)
            }
            listOf(OfflineSessionResult(id, true, true))
        }

        assertEquals(AppResult.Success(0), repository.drainOutbox(profileId))
        assertEquals(0.seconds, gateway.uploaded.single().single().progress.timeListened)
        repository.syncOpenSession(id, progress, clock.now(), SyncTrigger.Paused)
        assertEquals(listOf(progress), gateway.syncedProgress)
    }

    @Test
    fun `a stale close cannot release a newer checkpoint but a failed claim allows recovery`() = runTest {
        val id = openId()
        val progress = SessionProgress(40.minutes, 6.hours, 12.seconds)
        val first = assertIs<AppResult.Success<BookChangeClose>>(
            repository.checkpointForChange(id, progress, clock.now()),
        ).value
        val next = progress.copy(position = 38.minutes, timeListened = 14.seconds)
        val second = assertIs<AppResult.Success<BookChangeClose>>(
            repository.checkpointForChange(id, next, clock.now()),
        ).value
        gateway.offlineResults = { rows -> rows.map { OfflineSessionResult(it.id, true, true) } }
        first.send()
        assertEquals(AppResult.Success(0), repository.drainOutbox(profileId))
        database.sessionOutboxDao().markAttempted(listOf(id), "network")
        second.send()

        assertEquals(0, gateway.closeCount)
        assertEquals(AppResult.Success(1), repository.drainOutbox(profileId))
        assertEquals(next, gateway.uploaded.single().single().progress)
    }

    @Test
    fun `a delayed close sends only the checkpoint that still belongs to the departing session`() = runTest {
        val id = openId()
        val first = SessionProgress(40.minutes, 6.hours, 12.seconds)
        val checkpoint = assertIs<AppResult.Success<BookChangeClose>>(
            repository.checkpointForChange(id, first, clock.now()),
        ).value
        assertEquals(0, gateway.closeCount)
        val recorded = assertNotNull(database.sessionOutboxDao().find(id))
        assertEquals(first.position.inWholeMilliseconds, recorded.positionMillis)
        val seek = first.copy(position = 38.minutes, timeListened = 0.seconds)
        repository.syncOpenSession(id, seek, clock.now(), SyncTrigger.SeekCompleted)
        checkpoint.send()

        assertEquals(0, gateway.closeCount)
        assertEquals(listOf(seek), gateway.syncedProgress)
    }

    @Test
    fun `a book change stores the offline total once before the queue swap`() = runTest {
        val id = openId(remoteSessionId = null)
        val interval = SessionProgress(40.minutes, 6.hours, 30.seconds)
        repository.syncOpenSession(id, interval, clock.now(), SyncTrigger.Interval)
        val last = interval.copy(position = 39.minutes, timeListened = 12.seconds)
        val checkpoint = assertIs<AppResult.Success<BookChangeClose>>(
            repository.checkpointForChange(id, last, clock.now()),
        ).value
        val row = assertNotNull(database.sessionOutboxDao().find(id))
        assertEquals(42.seconds.inWholeMilliseconds, row.timeListenedMillis)
        assertEquals(SessionOutboxState.OPEN, row.state)
        assertEquals(0, gateway.closeCount)
        checkpoint.send()
        assertEquals(SessionOutboxState.PENDING, assertNotNull(database.sessionOutboxDao().find(id)).state)
        repository.drainOutbox()
        assertEquals(last.copy(timeListened = 42.seconds), gateway.uploaded.single().single().progress)
    }

    @Test
    fun `a failed final write leaves the previous close usable`() = checkFailedRefresh(atCommit = false)

    @Test
    fun `a rolled back replacement leaves the previous close usable`() = checkFailedRefresh(atCommit = true)

    private fun checkFailedRefresh(atCommit: Boolean) = runTest {
        val id = openId()
        val outbox = database.sessionOutboxDao()
        var full = false
        val room = RoomDatabaseTransactionRunner(database)
        val transaction = object : DatabaseTransactionRunner {
            override suspend fun <R> invoke(block: suspend () -> R): R = room {
                block().also { if (full && atCommit) throw SQLiteFullException() }
            }
        }
        val writes = object : SessionOutboxDao by outbox {
            override suspend fun upsert(session: PlaybackSessionEntity) {
                if (full && !atCommit) throw SQLiteFullException()
                outbox.upsert(session)
            }
        }
        repository = newRepository(writes, transaction)
        val initial = SessionProgress(42.minutes, 6.hours, 12.seconds)
        val first = assertIs<AppResult.Success<BookChangeClose>>(
            repository.checkpointForChange(id, initial, clock.now()),
        ).value
        full = true
        val last = initial.copy(position = 42.minutes + 3.seconds, timeListened = 15.seconds)
        val failure = assertIs<AppResult.Failure>(repository.checkpointForChange(id, last, clock.now()))
        assertIs<AppError.Storage>(failure.error)
        full = false
        assertIs<AppResult.Success<*>>(first.send())
        first.release()
        assertEquals(1, gateway.closeCount)
    }

    @Test
    fun `the last offline interval extends the same session even after a drain during the switch`() = runTest {
        val id = openId(remoteSessionId = null)
        val initial = SessionProgress(42.minutes, 6.hours, 12.seconds)
        val first = assertIs<AppResult.Success<BookChangeClose>>(
            repository.checkpointForChange(id, initial, clock.now()),
        ).value
        gateway.offlineResults = { rows -> rows.map { OfflineSessionResult(it.id, true, true) } }
        assertEquals(AppResult.Success(1), repository.drainOutbox(profileId))
        clock.advanceBy(3.seconds)
        val last = initial.copy(position = 42.minutes + 3.seconds, timeListened = 3.seconds)
        val final = assertIs<AppResult.Success<BookChangeClose>>(
            repository.checkpointForChange(id, last, clock.now()),
        ).value
        first.release()
        assertIs<AppResult.Success<*>>(final.send())
        final.release()
        assertEquals(AppResult.Success(1), repository.drainOutbox(profileId))
        val uploaded = gateway.uploaded.flatten()
        assertEquals(listOf(id, id), uploaded.map { it.id })
        assertEquals(listOf(initial, last.copy(timeListened = 15.seconds)), uploaded.map { it.progress })
    }

    @Test
    fun `a concurrent drain cannot upload an unaccepted book beside an interrupted zero time session`() = runTest {
        val accepted = openId(remoteSessionId = null)
        val persisted = holdOpenAfterInsert()
        val opening = async { open() }
        val candidate = persisted.await()
        assertNotNull(database.sessionOutboxDao().find(candidate))
        gateway.offlineResults = { rows -> rows.map { OfflineSessionResult(it.id, true, true) } }
        val drained = newRepository().drainOutbox(profileId)
        opening.cancelAndJoin()

        assertEquals(listOf(accepted), gateway.uploaded.flatten().map { it.id })
        assertEquals(AppResult.Success(1), drained)
        assertEquals(0.seconds, gateway.uploaded.single().single().progress.timeListened)
    }

    @Test
    fun `a recreated repository cannot drain an open cancelled before acceptance`() = runTest {
        val persisted = holdOpenAfterInsert()
        val opening = async { open(remoteSessionId = null) }
        persisted.await()
        opening.cancelAndJoin()

        val restarted = newRepository()
        assertEquals(AppResult.Success(0), restarted.drainOutbox(profileId))
        assertTrue(gateway.uploaded.isEmpty(), "a cancelled candidate reached the upload gateway")
        assertEquals(0, restarted.observeDiagnostics().first().sessionsRecorded)
    }

    private fun holdOpenAfterInsert(): CompletableDeferred<String> {
        val persisted = CompletableDeferred<String>()
        val outbox = database.sessionOutboxDao()
        val held = object : SessionOutboxDao by outbox {
            override suspend fun upsert(session: PlaybackSessionEntity) {
                outbox.upsert(session)
                persisted.complete(session.sessionId)
                // The caller has no session ID yet and cannot have accepted the candidate.
                awaitCancellation()
            }
        }
        repository = newRepository(held)
        return persisted
    }
}
