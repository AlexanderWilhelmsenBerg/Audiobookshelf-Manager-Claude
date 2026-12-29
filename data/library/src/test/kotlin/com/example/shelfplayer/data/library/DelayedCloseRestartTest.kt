package com.example.shelfplayer.data.library

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.shelfplayer.core.common.log.DefaultRedactor
import com.example.shelfplayer.core.common.log.RedactingLogger
import com.example.shelfplayer.core.common.log.RedactionPolicy
import com.example.shelfplayer.core.database.ShelfPlayerDatabase
import com.example.shelfplayer.core.database.entity.SessionOutboxState
import com.example.shelfplayer.core.model.AppError
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.library.PlayableTrack
import com.example.shelfplayer.core.model.library.PlaybackSession
import com.example.shelfplayer.core.model.playback.OfflineSessionResult
import com.example.shelfplayer.core.model.playback.ServerProgress
import com.example.shelfplayer.core.model.playback.SessionProgress
import com.example.shelfplayer.core.model.playback.SyncTrigger
import com.example.shelfplayer.domain.download.SmartDownload
import com.example.shelfplayer.domain.playback.PositionObservation
import com.example.shelfplayer.domain.repository.BookChangeClose
import com.example.shelfplayer.domain.repository.PlaybackOpenOwner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** PLAY-004/005. A previous book's slow close must not hide a newer rewind on the next online Play. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
internal class DelayedCloseRestartTest : SessionSyncRepositoryFixture() {
    @get:Rule
    val files = TemporaryFolder()

    private val book = LibraryItemId("book-1")
    private val release = CompletableDeferred<Unit>()
    private var server = ServerProgress(10.minutes, clock.now().minusSeconds(60), isFinished = false)
    private val session = PlaybackSession(
        id = "successor",
        profileId = profileId,
        bookId = book,
        title = fixtureBookTitle,
        author = fixtureBookAuthor,
        coverUrl = null,
        startAt = server.position,
        duration = 6.hours,
        tracks = listOf(PlayableTrack(0, "https://fixture.invalid/track", Duration.ZERO, 6.hours, "audio/mpeg", false)),
        chapters = emptyList(),
    )

    override fun createDatabase(context: Context): ShelfPlayerDatabase =
        Room.databaseBuilder(context, ShelfPlayerDatabase::class.java, File(files.root, "restart.db").absolutePath)
            .allowMainThreadQueries()
            .build()

    @Test
    fun `an interrupted close recovers the rewound position before online Play`() = runTest {
        val switch = switchAndRewind(this)
        switch.closing.cancelAndJoin()
        assertRestartAt(5.minutes)
        assertEquals(5.minutes, gateway.uploaded.flatten().single { it.bookId == book }.progress.position)
        assertEquals(false, storedProgress().hasUnsyncedChanges)
    }

    @Test
    fun `cancelling the close releases the successor for upload and ignores late samples`() = runTest {
        val switch = switchAndRewind(this)
        switch.closing.cancelAndJoin()
        repository.checkpointPosition(switch.id, profileId, book, 8.minutes, clock.now())
        repository.drainOutbox(profileId)

        val sent = gateway.uploaded.flatten().single { it.id == switch.id }
        assertEquals(5.minutes, sent.progress.position)
        assertEquals(SessionOutboxState.SYNCED, assertNotNull(database.sessionOutboxDao().find(switch.id)).state)
    }

    @Test
    fun `a completed pause already owns the rewind and needs no recovery upload`() = runTest {
        val switch = switchAndRewind(this)
        release.complete(Unit)
        switch.closing.join()
        val pause = SessionProgress(5.minutes, session.duration, 4.seconds)
        assertIs<AppResult.Success<*>>(repository.syncOpenSession(switch.id, pause, clock.now(), SyncTrigger.Paused))
        server = ServerProgress(gateway.syncedProgress.last().position, clock.now(), isFinished = false)

        assertRestartAt(5.minutes)
        assertTrue(gateway.uploaded.flatten().none { it.bookId == book })
    }

    @Test
    fun `a newer position from another device still wins after an interrupted close`() = runTest {
        val switch = switchAndRewind(this)
        switch.closing.cancelAndJoin()
        clock.advanceBy(20.seconds)
        server = ServerProgress(4.minutes, clock.now(), isFinished = false)

        assertRestartAt(4.minutes)
        assertTrue(storedProgress().hasUnsyncedChanges)
    }

    @Test
    fun `a delayed offline pause cannot override a later web seek`() = delayedPause(moveAgain = false)

    @Test
    fun `a new local seek after the web change wins`() = delayedPause(moveAgain = true)

    private fun delayedPause(moveAgain: Boolean) = runTest {
        val switch = switchAndRewind(this, offline = true)
        val movement = PositionObservation(5.minutes, clock.now())
        clock.advanceBy(10.seconds)
        server = ServerProgress(4.minutes, clock.now(), isFinished = false)
        clock.advanceBy(10.seconds)
        release.complete(Unit)
        switch.closing.join()
        val pause = SessionProgress(5.minutes, session.duration, 4.seconds)
        if (moveAgain) movement.observe(6.minutes, clock.now(), seek = true)
        val stamp = movement.observe(pause.position, clock.now(), seek = moveAgain)
        assertIs<AppResult.Success<*>>(repository.syncOpenSession(switch.id, pause, stamp, SyncTrigger.Paused))
        assertRestartAt(if (moveAgain) 5.minutes else 4.minutes)
    }

    @Test
    fun `a same book open settles the reserved rewind before asking the server`() = reopenDuringClose(false)

    @Test
    fun `a later server position survives a same book open during a reserved rewind`() = reopenDuringClose(true)

    private fun reopenDuringClose(newerRemote: Boolean) = runTest {
        val switch = switchAndRewind(this)
        if (newerRemote) server = ServerProgress(4.minutes, clock.now(), isFinished = false)
        applyUploadsOnServer()
        val owner = PlaybackOpenOwner(profileId, StubProfileRepository(profileId).activeProfileGeneration())
        val reopened = async { playback().openSession(owner, book) }
        runCurrent()
        assertTrue(gateway.uploaded.flatten().none { it.bookId == book })
        release.complete(Unit)
        switch.closing.join()
        val session = assertIs<AppResult.Success<PlaybackSession>>(reopened.await()).value
        assertEquals(if (newerRemote) 4.minutes else 5.minutes, session.startAt)
        assertEquals(1, gateway.uploaded.flatten().count { it.bookId == book })
    }

    @Test
    fun `a delayed live pause and same book close preserve a newer web rewind`() = delayedLivePause(localSeek = false)

    @Test
    fun `a later local seek still wins through a delayed live pause and same book close`() =
        delayedLivePause(localSeek = true)

    private fun delayedLivePause(localSeek: Boolean) = runTest {
        val switch = switchAndRewind(this)
        applyUploadsOnServer()
        clock.advanceBy(10.seconds)
        server = ServerProgress(4.minutes, clock.now(), isFinished = false)
        gateway.reportedProgress = server
        // Unlike a batch, a successful live sync or close sets currentTime without an observation time.
        gateway.onLiveWrite = { id, progress ->
            if (id == session.id) {
                server = ServerProgress(progress.position, clock.now(), isFinished = false)
                gateway.reportedProgress = server
            }
        }
        clock.advanceBy(10.seconds)
        if (localSeek) {
            assertIs<AppResult.Success<*>>(playback().recordPosition(book, 3.minutes, session.duration, profileId))
            val saved = repository.checkpointPosition(switch.id, profileId, book, 3.minutes, clock.now())
            assertIs<AppResult.Success<*>>(saved)
        }
        val row = assertNotNull(database.sessionOutboxDao().find(switch.id))
        val observedAt = Instant.ofEpochMilli(row.updatedAt)
        val pause = SessionProgress(row.positionMillis.milliseconds, session.duration, 4.seconds)
        val queued = async {
            switch.closing.join()
            repository.syncOpenSession(switch.id, pause, observedAt, SyncTrigger.Paused)
        }
        runCurrent()
        clock.advanceBy(10.seconds)
        release.complete(Unit)
        assertIs<AppResult.Success<*>>(queued.await())

        val owner = PlaybackOpenOwner(profileId, StubProfileRepository(profileId).activeProfileGeneration())
        val reopened = assertIs<AppResult.Success<PlaybackSession>>(playback().openSession(owner, book)).value
        val close = assertIs<AppResult.Success<BookChangeClose>>(
            repository.checkpointForChange(switch.id, pause.copy(timeListened = Duration.ZERO), observedAt),
        ).value
        try {
            assertIs<AppResult.Success<*>>(close.send())
        } finally {
            close.release()
        }
        val expected = if (localSeek) 3.minutes else 4.minutes
        assertEquals(expected, reopened.startAt, "the queued live pause changed the start position")
        assertIs<AppResult.Success<*>>(repository.drainOutbox(profileId))
        assertEquals(expected, server.position, "closing the old session changed the new session's position")
        if (!localSeek) {
            val recovery = gateway.uploaded.flatten().last { it.id == switch.id }
            assertEquals(4.seconds, recovery.progress.timeListened)
        }
    }

    @Test
    fun `an unavailable progress check cannot lose deferred listening on a later zero time close`() = runTest {
        val switch = switchAndRewind(this)
        val row = assertNotNull(database.sessionOutboxDao().find(switch.id))
        val stamp = Instant.ofEpochMilli(row.updatedAt)
        release.complete(Unit)
        switch.closing.join()
        val pause = SessionProgress(5.minutes, session.duration, 4.seconds)
        assertIs<AppResult.Success<*>>(repository.syncOpenSession(switch.id, pause, stamp, SyncTrigger.Paused))
        gateway.reportedProgress = server
        val close = repository.closeSession(
            switch.id,
            pause.copy(timeListened = Duration.ZERO),
            stamp,
            SyncTrigger.ServiceShutdown,
        )
        assertIs<AppResult.Success<*>>(close)
        applyUploadsOnServer()
        assertEquals(AppResult.Success(1), repository.drainOutbox(profileId))
        val uploaded = gateway.uploaded.flatten().single { it.id == switch.id }
        assertEquals(4.seconds, uploaded.progress.timeListened)
        assertEquals(pause.position, server.position)
    }

    @Test
    fun `an already uploaded pause cannot be replaced by an empty close after another web seek`() = runTest {
        val switch = switchAndRewind(this)
        val row = assertNotNull(database.sessionOutboxDao().find(switch.id))
        val stamp = Instant.ofEpochMilli(row.updatedAt)
        release.complete(Unit)
        switch.closing.join()
        val pause = SessionProgress(5.minutes, session.duration, 4.seconds)
        assertIs<AppResult.Success<*>>(repository.syncOpenSession(switch.id, pause, stamp, SyncTrigger.Paused))
        applyUploadsOnServer()
        assertEquals(AppResult.Success(1), repository.drainOutbox(profileId))
        assertEquals(pause.position, server.position)
        clock.advanceBy(1.seconds)
        server = ServerProgress(4.minutes, clock.now(), isFinished = false)
        gateway.reportedProgress = server
        val close = assertIs<AppResult.Success<BookChangeClose>>(
            repository.checkpointForChange(switch.id, pause.copy(timeListened = Duration.ZERO), stamp),
        ).value
        try {
            assertIs<AppResult.Success<*>>(close.send())
        } finally {
            close.release()
        }
        assertIs<AppResult.Success<*>>(repository.drainOutbox(profileId))
        val history = gateway.uploaded.flatten().filter { it.id == switch.id }
        assertEquals(listOf(4.seconds), history.map { it.progress.timeListened })
        assertEquals(4.minutes, server.position)
    }

    @Test
    fun `online Play after restart includes the rewind behind fifty older sessions in one bounded upload`() = runTest {
        val history = queueHistory(50)
        val rewind = queueRewind()
        assertRestartAt(5.minutes)

        val first = gateway.uploaded.single()
        assertEquals(50, first.size)
        assertEquals(listOf(rewind), first.filter { it.bookId == book }.map { it.id })
        assertEquals(history.take(49), first.filterNot { it.bookId == book }.map { it.id })
        assertEquals(false, storedProgress().hasUnsyncedChanges)
        assertEquals(AppResult.Success(1), repository.drainOutbox(profileId))
        assertEquals(listOf(history.last()), gateway.uploaded.last().map { it.id })
        assertEquals(5.minutes, server.position)
    }

    @Test
    fun `the latest rewind wins even when more than a batch belongs to this book`() = runTest {
        val history = queueHistory(52, sameBook = true)
        val rewind = queueRewind()
        assertRestartAt(5.minutes)
        val first = gateway.uploaded.single()
        assertTrue(first.size <= 50)
        assertEquals(rewind, first.single { it.bookId == book }.id)
        repeat(2) { assertIs<AppResult.Success<*>>(repository.drainOutbox(profileId)) }
        val sent = gateway.uploaded.flatten().map { it.id }
        assertEquals((history + rewind).sorted(), sent.sorted())
        assertEquals(5.minutes, server.position)
    }

    @Test
    fun `a newer web seek still wins when the selected rewind is beyond a full batch`() = runTest {
        queueHistory(51)
        val rewind = queueRewind()
        clock.advanceBy(1.seconds)
        server = ServerProgress(4.minutes, clock.now(), isFinished = false)
        assertRestartAt(4.minutes)

        val sent = gateway.uploaded.single().single { it.id == rewind }
        assertEquals(5.minutes, sent.progress.position)
        assertTrue(sent.updatedAt < server.updatedAt)
        assertTrue(storedProgress().hasUnsyncedChanges)
        assertEquals(false, database.sessionOutboxDao().find(rewind)?.wasProgressApplied)
    }

    @Test
    fun `failed upload allows Play and retries the same rewind without an intervening installation`() = runTest {
        queueHistory(55)
        val rewind = queueRewind()
        gateway.offlineResponses += AppResult.Failure(AppError.Network())
        val owner = PlaybackOpenOwner(profileId, StubProfileRepository(profileId).activeProfileGeneration())
        assertIs<AppResult.Success<*>>(playback().openSession(owner, book))
        assertEquals(SessionOutboxState.PENDING, database.sessionOutboxDao().find(rewind)?.state)
        assertTrue(gateway.uploaded.single().any { it.id == rewind })
        assertRestartAt(5.minutes)
        assertEquals(rewind, gateway.uploaded.last().single { it.bookId == book }.id)
    }

    @Test
    fun `two sessions observed in the same millisecond preserve the rewind through the next drain`() = runTest {
        queueHistory(50)
        val prior = openId(remoteSessionId = null)
        val earlier = SessionProgress(20.minutes, session.duration, 3.seconds)
        val observed = clock.now().plusSeconds(1)
        assertIs<AppResult.Success<*>>(repository.closeSession(prior, earlier, observed, SyncTrigger.BookChanged))
        val rewind = queueRewind()
        assertEquals(observed, clock.now())

        assertRestartAt(5.minutes)
        val first = gateway.uploaded.single()
        assertEquals(50, first.size)
        val tied = first.filter { it.bookId == book }
        assertEquals(listOf(prior, rewind), tied.map { it.id })
        assertEquals(listOf(3.seconds, 4.seconds), tied.map { it.progress.timeListened })
        assertEquals(AppResult.Success(2), repository.drainOutbox(profileId))
        assertEquals(5.minutes, server.position)
    }

    @Test
    fun `a normal background drain still takes the oldest fifty before the new rewind`() = runTest {
        val history = queueHistory(51)
        val rewind = queueRewind()
        applyUploadsOnServer()
        assertEquals(AppResult.Success(50), repository.drainOutbox())
        assertEquals(history.take(50), gateway.uploaded.single().map { it.id })
        assertEquals(AppResult.Success(2), repository.drainOutbox())
        assertEquals(listOf(history.last(), rewind), gateway.uploaded.last().map { it.id })
    }

    private suspend fun queueHistory(count: Int, sameBook: Boolean = false): List<String> {
        seedBook()
        return List(count) { index ->
            clock.advanceBy(1.seconds)
            val item = if (sameBook) book else LibraryItemId("earlier-$index")
            val prior = session.copy(id = "", bookId = item, startAt = 20.minutes)
            assertIs<AppResult.Success<String>>(repository.openSession(prior, clock.now())).value
        }
    }

    private suspend fun queueRewind(): String {
        clock.advanceBy(1.seconds)
        val id = openId(remoteSessionId = null)
        val progress = SessionProgress(5.minutes, session.duration, 4.seconds)
        assertIs<AppResult.Success<*>>(playback().recordPosition(book, progress.position, session.duration, profileId))
        assertIs<AppResult.Success<*>>(repository.syncOpenSession(id, progress, clock.now(), SyncTrigger.Paused))
        return id
    }

    private data class Switch(val id: String, val closing: Job)

    private suspend fun switchAndRewind(scope: TestScope, offline: Boolean = false): Switch {
        seedBook()
        val previous = session.copy(id = "previous", bookId = LibraryItemId("previous"))
        val old = assertIs<AppResult.Success<String>>(repository.openSession(previous, clock.now())).value
        val next = if (offline) session.copy(id = "") else session
        val id = assertIs<AppResult.Success<String>>(repository.prepareSession(next, clock.now())).value
        val close = assertIs<AppResult.Success<BookChangeClose>>(
            repository.checkpointForChange(old, SessionProgress(1.minutes, 6.hours, 1.seconds), clock.now()),
        ).value
        close.reserveSuccessor(id)
        repository.resolvePreparation(id, installed = true)
        val entered = CompletableDeferred<Unit>()
        gateway.syncResponses += AppResult.Failure(AppError.Authentication())
        auth.onRenew = {
            entered.complete(Unit)
            release.await()
        }
        val closing = scope.launch {
            try {
                close.send()
            } finally {
                close.release()
            }
        }
        entered.await()
        assertUnrelatedDrain()
        clock.advanceBy(4.seconds)
        val sampledAt = clock.now()
        assertIs<AppResult.Success<*>>(playback().recordPosition(book, 5.minutes, session.duration, profileId))
        clock.advanceBy(1.seconds)
        assertEquals(AppResult.Success(Unit), repository.checkpointPosition(id, profileId, book, 5.minutes, sampledAt))
        val row = assertNotNull(database.sessionOutboxDao().find(id))
        assertEquals(SessionOutboxState.OPEN, row.state)
        assertEquals(sampledAt.toEpochMilli(), row.updatedAt)
        assertEquals(0L, row.timeListenedMillis)
        return Switch(id, closing)
    }

    private suspend fun assertUnrelatedDrain() {
        val unrelated = session.copy(id = "", bookId = LibraryItemId("unrelated"))
        val other = assertIs<AppResult.Success<String>>(repository.openSession(unrelated, clock.now())).value
        gateway.offlineResults = { rows -> rows.map { OfflineSessionResult(it.id, true, true) } }
        assertEquals(AppResult.Success(1), repository.drainOutbox(profileId))
        assertEquals(listOf(other), gateway.uploaded.single().map { it.id })
    }

    private suspend fun assertRestartAt(expected: Duration) {
        database.close()
        database = createDatabase(ApplicationProvider.getApplicationContext())
        repository = newRepository()
        assertEquals(5.minutes, storedProgress().positionMillis.milliseconds)
        applyUploadsOnServer()
        val owner = PlaybackOpenOwner(profileId, StubProfileRepository(profileId).activeProfileGeneration())
        val resumed = assertIs<AppResult.Success<PlaybackSession>>(playback().openSession(owner, book)).value
        assertEquals(expected, resumed.startAt)
    }

    private fun applyUploadsOnServer() {
        // ABS compares each session's observation time with the stored progress version.
        gateway.offlineResults = { rows ->
            rows.map { row ->
                val apply = row.bookId != book || row.updatedAt >= server.updatedAt
                if (apply && row.bookId == book) {
                    server = ServerProgress(row.progress.position, row.updatedAt, isFinished = false)
                }
                OfflineSessionResult(row.id, wasAccepted = true, wasProgressApplied = apply)
            }
        }
    }

    private fun playback(): RefreshingPlaybackRepository {
        val profiles = StubProfileRepository(profileId)
        val remote = ScriptedProgressGateway(gateway).apply {
            openSessionOverride =
                { _, _ -> AppResult.Success(session.copy(id = "reopened", startAt = server.position)) }
        }
        val delegate = DefaultPlaybackRepository(
            profileRepository = profiles,
            profileDao = database.profileDao(),
            progressDao = database.progressDao(),
            libraryDao = database.libraryDao(),
            gateway = remote,
            downloads = DownloadSupport(
                sessions = OfflineSessionBuilder(
                    database.libraryDao(),
                    database.progressDao(),
                    NoDownloads,
                    InternalDownloadLocations,
                ),
                smartDownload = SmartDownload { _, _, _, _ -> },
            ),
            clock = clock,
            logger = RedactingLogger(sink, DefaultRedactor(RedactionPolicy.Default)),
            ioDispatcher = UnconfinedTestDispatcher(),
        )
        return RefreshingPlaybackRepository(delegate, repository, profiles)
    }
}
