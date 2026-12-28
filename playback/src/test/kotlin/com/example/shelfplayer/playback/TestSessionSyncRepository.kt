package com.example.shelfplayer.playback

import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.library.PlaybackSession
import com.example.shelfplayer.core.model.playback.SessionProgress
import com.example.shelfplayer.core.model.playback.SyncTrigger
import com.example.shelfplayer.domain.repository.BookChangeClose
import com.example.shelfplayer.domain.repository.SessionSyncRepository
import java.time.Instant
import kotlin.time.Duration

/** In-memory test doubles have no drainable row. Retain their existing open and close hooks. */
internal open class TestSessionSyncRepository :
    SessionSyncRepository by unusedPlaybackDependency<SessionSyncRepository>() {
    override suspend fun prepareSession(session: PlaybackSession, startedAt: Instant) = openSession(session, startedAt)

    override suspend fun resolvePreparation(sessionId: String, installed: Boolean) = Unit

    override suspend fun checkpointPosition(
        sessionId: String,
        profileId: ProfileId,
        bookId: LibraryItemId,
        position: Duration,
        updatedAt: Instant,
    ): AppResult<Unit> = AppResult.Success(Unit)

    override suspend fun checkpointForChange(
        sessionId: String,
        progress: SessionProgress,
        updatedAt: Instant,
    ): AppResult<BookChangeClose> = AppResult.Success(
        BookChangeClose { closeSession(sessionId, progress, updatedAt, SyncTrigger.BookChanged) },
    )
}
