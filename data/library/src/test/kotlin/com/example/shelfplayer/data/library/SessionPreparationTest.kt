package com.example.shelfplayer.data.library

import com.example.shelfplayer.core.database.dao.SessionOutboxDao
import com.example.shelfplayer.core.database.entity.PlaybackSessionEntity
import com.example.shelfplayer.core.database.entity.SessionOutboxState
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.playback.OfflineSessionResult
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
    fun reviewRejectedLiveSwitchThenDrain() = runTest {
        val id = openId(remoteSessionId = "live-A")
        val first = SessionProgress(40.minutes, 6.hours, 12.seconds)
        assertIs<AppResult.Success<BookChangeClose>>(repository.checkpointForChange(id, first, clock.now()))
        // Rejection discards the candidate. No close of the old session.
        gateway.offlineResults = { rows -> rows.map { OfflineSessionResult(it.id, true, true) } }
        repository.drainOutbox(profileId)
        // The existing coordinator test for a failed newer book verifies the retained 12s delta.
        repository.syncOpenSession(id, first.copy(position = 39.minutes), clock.now(), SyncTrigger.Paused)
        val local = gateway.uploaded.flatten().sumOf { it.progress.timeListened.inWholeSeconds }
        val live = gateway.syncedProgress.sumOf { it.timeListened.inWholeSeconds }
        assertEquals(12L, local + live, "Local upload $local seconds, live sync $live seconds")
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
