package com.example.shelfplayer.data.library

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.shelfplayer.core.common.log.DefaultRedactor
import com.example.shelfplayer.core.common.log.RedactingLogger
import com.example.shelfplayer.core.common.log.RedactionPolicy
import com.example.shelfplayer.core.common.time.ServerClock
import com.example.shelfplayer.core.database.RoomDatabaseTransactionRunner
import com.example.shelfplayer.core.database.ShelfPlayerDatabase
import com.example.shelfplayer.core.database.entity.SessionOutboxState
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.library.PlayableTrack
import com.example.shelfplayer.core.model.library.PlaybackSession
import com.example.shelfplayer.core.model.playback.OfflineSession
import com.example.shelfplayer.core.model.playback.OfflineSessionResult
import com.example.shelfplayer.core.model.playback.SessionProgress
import com.example.shelfplayer.core.model.playback.SyncTrigger
import com.example.shelfplayer.core.network.gateway.AudiobookshelfGateway
import com.example.shelfplayer.core.network.gateway.PlaybackApi
import com.example.shelfplayer.domain.download.SmartDownload
import com.example.shelfplayer.domain.repository.BookChangeClose
import com.example.shelfplayer.domain.repository.PlaybackOpenOwner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
internal class DelayedCloseRestartTest : SessionSyncRepositoryFixture() {
    @get:Rule val tmp = TemporaryFolder()
    private val book = LibraryItemId("book-1")
    private val prior = LibraryItemId("previous")
    private val closeEntered = CompletableDeferred<Unit>()
    private val release = CompletableDeferred<Unit>()
    private val events = mutableListOf<String>()
    private var serverAt = 10.minutes
    private var serverUpdated = clock.now().minusSeconds(60)
    private val server = object : AudiobookshelfGateway by gateway {
        override val playback = object : PlaybackApi by gateway {
            override suspend fun openSession(profileId: ProfileId, bookId: LibraryItemId): AppResult<PlaybackSession> {
                assertEquals(book, bookId)
                events += "play $serverAt"
                return AppResult.Success(
                    PlaybackSession(
                        "live-${events.size}", profileId, book, fixtureBookTitle, fixtureBookAuthor,
                        null, serverAt, 6.hours,
                        listOf(PlayableTrack(0, "https://fixture.invalid/track", Duration.ZERO, 6.hours, "audio/mpeg", false)),
                        emptyList(),
                    ),
                )
            }

            override suspend fun closeSession(
                profileId: ProfileId, sessionId: String, progress: SessionProgress,
            ): AppResult<Unit> {
                assertEquals("previous-session", sessionId)
                closeEntered.complete(Unit)
                release.await()
                return AppResult.Success(Unit)
            }

            override suspend fun syncSession(
                profileId: ProfileId, sessionId: String, progress: SessionProgress,
            ): AppResult<Unit> {
                assertTrue(sessionId.startsWith("live-"))
                serverAt = progress.position
                serverUpdated = clock.now()
                events += "sync $serverAt"
                return AppResult.Success(Unit)
            }

            override suspend fun syncOfflineSessions(
                profileId: ProfileId, sessions: List<OfflineSession>,
            ): AppResult<List<OfflineSessionResult>> = AppResult.Success(
                sessions.map { row ->
                    val accepted = row.bookId != book || row.updatedAt > serverUpdated
                    if (row.bookId == book) {
                        events += "batch ${row.progress.position} @${row.updatedAt} applied=$accepted"
                        if (accepted) {
                            serverAt = row.progress.position
                            serverUpdated = row.updatedAt
                        }
                    }
                    OfflineSessionResult(row.id, wasAccepted = true, wasProgressApplied = accepted)
                },
            )
        }
    }

    private val logger = RedactingLogger(sink, DefaultRedactor(RedactionPolicy.Default))
    private lateinit var playback: RefreshingPlaybackRepository
    private lateinit var owner: PlaybackOpenOwner

    private fun reopen() {
        database.close()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val path = File(tmp.root, "probe.db").absolutePath
        database = Room.databaseBuilder(context, ShelfPlayerDatabase::class.java, path)
            .allowMainThreadQueries().build()
        val profiles = StubProfileRepository(profileId)
        owner = PlaybackOpenOwner(profileId, profiles.activeProfileGeneration())
        val dispatcher = UnconfinedTestDispatcher()
        repository = DefaultSessionSyncRepository(
            settings, database.profileDao(), database.sessionOutboxDao(), database.progressDao(),
            RoomDatabaseTransactionRunner(database), SessionSyncRequests(server, auth), ServerClock(logger),
            clock, logger, dispatcher,
        )
        val delegate = DefaultPlaybackRepository(
            profiles, database.profileDao(), database.progressDao(), database.libraryDao(), server,
            DownloadSupport(
                sessions = OfflineSessionBuilder(
                    database.libraryDao(), database.progressDao(), NoDownloads, InternalDownloadLocations,
                ),
                smartDownload = SmartDownload { _, _, _, _ -> },
            ),
            clock, logger, dispatcher,
        )
        playback = RefreshingPlaybackRepository(delegate, repository, profiles)
    }

    @Test fun completedPauseControl() = runTest { restart(pauseSent = true) }
    @Test fun rewindDuringCloseSurvivesRestart() = runTest { restart(pauseSent = false) }
    @Test fun newerRemoteProgressControl() = runTest { restart(pauseSent = false, anotherDevice = true) }

    private suspend fun TestScope.restart(pauseSent: Boolean, anotherDevice: Boolean = false) {
        reopen()
        seedProfile()
        seedBook()
        val session = assertIs<AppResult.Success<PlaybackSession>>(playback.openSession(owner, book)).value
        assertEquals(10.minutes, session.startAt)
        val a = session.copy(id = "previous-session", bookId = prior)
        val outId = assertIs<AppResult.Success<String>>(repository.openSession(a, clock.now())).value
        val publishedAt = clock.now()
        val id = assertIs<AppResult.Success<String>>(repository.prepareSession(session, publishedAt)).value
        val close = assertIs<AppResult.Success<BookChangeClose>>(
            repository.checkpointForChange(outId, SessionProgress(1.minutes, 6.hours, 1.seconds), clock.now()),
        ).value
        repository.resolvePreparation(id, installed = true)
        val held = async { close.send() }
        closeEntered.await()
        clock.advanceBy(4.seconds)
        val rewindAt = clock.now()
        assertIs<AppResult.Success<*>>(playback.recordPosition(book, 5.minutes, 6.hours, profileId))
        assertTrue(storedProgress().hasUnsyncedChanges)
        assertEquals(5.minutes, storedProgress().positionMillis.milliseconds)
        assertEquals(rewindAt.toEpochMilli(), storedProgress().updatedAt)
        assertTrue(rewindAt > publishedAt)
        // In the interrupted case the coordinator has queued B's pause behind A's close.
        // No B session write can enter the repository before the old process exits.
        if (pauseSent) {
            release.complete(Unit)
            held.await()
            assertIs<AppResult.Success<*>>(
                repository.syncOpenSession(id, SessionProgress(5.minutes, 6.hours, 4.seconds), clock.now(), SyncTrigger.Paused),
            )
        } else {
            held.cancelAndJoin()
        }
        clock.advanceBy(20.seconds)
        if (anotherDevice) {
            serverAt = 4.minutes
            serverUpdated = clock.now()
        }
        reopen()
        val row = assertNotNull(database.sessionOutboxDao().find(id))
        assertEquals(if (pauseSent) SessionOutboxState.SYNCED else SessionOutboxState.OPEN, row.state)
        assertEquals(if (pauseSent) 5.minutes else 10.minutes, row.positionMillis.milliseconds)
        assertEquals(if (pauseSent) rewindAt.toEpochMilli() else publishedAt.toEpochMilli(), row.updatedAt)
        val before = storedProgress()
        assertEquals(5.minutes, before.positionMillis.milliseconds)
        assertEquals(!pauseSent, before.hasUnsyncedChanges)
        val resumed = assertIs<AppResult.Success<PlaybackSession>>(playback.openSession(owner, book)).value
        val afterOpen = storedProgress()
        assertEquals(5.minutes, afterOpen.positionMillis.milliseconds)
        assertEquals(!pauseSent, afterOpen.hasUnsyncedChanges)
        assertTrue(events.last().startsWith("play "))
        assertEquals(if (pauseSent) 0 else 1, events.count { it.startsWith("batch ") })
        // Model the next service journal sample at the returned position plus five seconds.
        clock.advanceBy(5.seconds)
        playback.recordPosition(book, resumed.startAt + 5.seconds, resumed.duration, profileId)
        val tick = storedProgress()
        val expected = if (anotherDevice) 4.minutes else 5.minutes
        val trace = "events=$events, pre-and-post-open journal=${before.positionMillis.milliseconds} dirty=${afterOpen.hasUnsyncedChanges}, returned=${resumed.startAt}, next journal=${tick.positionMillis.milliseconds}"
        println(trace)
        assertEquals(expected, resumed.startAt, trace)
        assertEquals(expected + 5.seconds, tick.positionMillis.milliseconds, trace)
    }
}
