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
import com.example.shelfplayer.domain.repository.BookChangeClose
import com.example.shelfplayer.domain.repository.PlaybackOpenOwner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
internal abstract class DelayedCloseFixture : SessionSyncRepositoryFixture() {
    @get:Rule
    val files = TemporaryFolder()

    protected val book = LibraryItemId("book-1")
    protected val release = CompletableDeferred<Unit>()
    protected var server = ServerProgress(10.minutes, clock.now().minusSeconds(60), isFinished = false)
    protected val session = PlaybackSession(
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

    protected suspend fun queueHistory(count: Int, sameBook: Boolean = false): List<String> {
        seedBook()
        return List(count) { index ->
            clock.advanceBy(1.seconds)
            val item = if (sameBook) book else LibraryItemId("earlier-$index")
            val prior = session.copy(id = "", bookId = item, startAt = 20.minutes)
            assertIs<AppResult.Success<String>>(repository.openSession(prior, clock.now())).value
        }
    }

    protected suspend fun queueRewind(): String {
        clock.advanceBy(1.seconds)
        val id = openId(remoteSessionId = null)
        val progress = SessionProgress(5.minutes, session.duration, 4.seconds)
        assertIs<AppResult.Success<*>>(playback().recordPosition(book, progress.position, session.duration, profileId))
        assertIs<AppResult.Success<*>>(repository.syncOpenSession(id, progress, clock.now(), SyncTrigger.Paused))
        return id
    }

    protected data class Switch(val id: String, val closing: Job)

    protected suspend fun switchAndRewind(scope: TestScope, offline: Boolean = false): Switch {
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

    protected fun restart() {
        database.close()
        database = createDatabase(ApplicationProvider.getApplicationContext())
        repository = newRepository()
    }

    protected suspend fun assertRestartAt(expected: Duration) {
        restart()
        assertEquals(5.minutes, storedProgress().positionMillis.milliseconds)
        applyUploadsOnServer()
        val owner = PlaybackOpenOwner(profileId, StubProfileRepository(profileId).activeProfileGeneration())
        val resumed = assertIs<AppResult.Success<PlaybackSession>>(playback().openSession(owner, book)).value
        assertEquals(expected, resumed.startAt)
    }

    protected fun applyUploadsOnServer() {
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

    protected fun playback(): RefreshingPlaybackRepository {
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
