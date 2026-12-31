package com.example.shelfplayer.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.shelfplayer.core.database.entity.PlaybackSessionEntity
import com.example.shelfplayer.core.database.entity.SessionOutboxState
import kotlinx.coroutines.flow.Flow

/**
 * PRODUCT_SPEC PLAY-004 / PLAY-005 — the session outbox.
 *
 * Every read is filtered by profile in SQL, as `ProgressDao`'s are: one account's listening history can
 * never reach a screen or an upload signed by another (PRODUCT_SPEC 5.2, product priority 4). That matters
 * more here than in most tables, because the rows leave the device.
 *
 * ### The states
 *
 * `Prepared` awaits player acceptance and stays private to the transition.
 * `Open` — being listened to now. `Pending` — final, not yet accepted. `Synced` — accepted, kept for the
 * seven days PLAY-005 asks for. The strings live in `SessionOutboxState` rather than here; SQL sees them
 * as opaque values.
 */
@Dao
interface SessionOutboxDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(session: PlaybackSessionEntity)

    @Query("SELECT * FROM playback_sessions WHERE sessionId = :sessionId")
    suspend fun find(sessionId: String): PlaybackSessionEntity?

    @Query(
        """
        UPDATE playback_sessions SET state = CASE
            WHEN remoteSessionId IS NOT NULL AND EXISTS (
                SELECT 1 FROM playback_sessions AS earlier
                WHERE earlier.profileId = playback_sessions.profileId
                    AND earlier.bookKey = playback_sessions.bookKey
                    AND earlier.state = '${SessionOutboxState.PENDING}' AND earlier.attempts > 0
            ) THEN '${SessionOutboxState.UNOBSERVED}'
            ELSE '${SessionOutboxState.OPEN}' END
        WHERE sessionId = :sessionId AND state = '${SessionOutboxState.PREPARED}'
        """,
    )
    suspend fun activatePrepared(sessionId: String): Int

    @Query("DELETE FROM playback_sessions WHERE sessionId = :sessionId AND state = '${SessionOutboxState.PREPARED}'")
    suspend fun discardPrepared(sessionId: String): Int

    @Query(
        """
        UPDATE playback_sessions SET state = '${SessionOutboxState.PENDING}'
        WHERE sessionId = :sessionId AND state = '${SessionOutboxState.OPEN}'
        """,
    )
    suspend fun finishOpen(sessionId: String): Int

    /** A genuine move promotes a server starting position to a local observation. */
    @Query(
        """
        UPDATE playback_sessions
        SET positionMillis = :positionMillis, updatedAt = :updatedAt, state = '${SessionOutboxState.OPEN}'
        WHERE sessionId = :sessionId AND profileId = :profileId AND remoteBookId = :bookId
            AND updatedAt <= :updatedAt
            AND (state = '${SessionOutboxState.OPEN}' OR
                (state = '${SessionOutboxState.UNOBSERVED}' AND updatedAt < :updatedAt))
        """,
    )
    suspend fun checkpointPosition(
        sessionId: String,
        profileId: String,
        bookId: String,
        positionMillis: Long,
        updatedAt: Long,
    ): Int

    /** Keep future intervals on the same local UUID after a live write was deliberately withheld. */
    @Query("UPDATE playback_sessions SET remoteSessionId = NULL WHERE sessionId = :sessionId")
    suspend fun useBatchDelivery(sessionId: String)

    /** Retire abandoned preparations and untouched starts. Neither contains listening history. */
    @Query(
        """
        DELETE FROM playback_sessions
        WHERE state IN ('${SessionOutboxState.PREPARED}', '${SessionOutboxState.UNOBSERVED}') AND startedAt < :before
        """,
    )
    suspend fun discardAbandonedPreparations(before: Long): Int

    /** PLAY-005. Read a bounded window for one book, including sessions with equal observation times. */
    @Query(
        """
        SELECT * FROM playback_sessions
        WHERE profileId = :profileId AND remoteBookId = :remoteBookId
            AND state IN ('${SessionOutboxState.OPEN}', '${SessionOutboxState.PENDING}')
            AND sessionId NOT IN (:reserved)
        ORDER BY updatedAt DESC, startedAt DESC, rowid DESC
        LIMIT :limit
        """,
    )
    suspend fun recentPendingForBook(
        profileId: String,
        remoteBookId: String,
        reserved: List<String>,
        limit: Int,
    ): List<PlaybackSessionEntity>

    /**
     * The queue, oldest first.
     *
     * Oldest first because the server resolves conflicts on `updatedAt`: uploading a batch newest-first
     * would have the server accept the newest position and then decline every older one in the same
     * request, which is correct but records the drain as five declines instead of one apply.
     *
     * [SessionOutboxState.OPEN] rows are included. A session interrupted by a process death is left `Open`
     * with nobody coming back to it, and excluding it here is how it would sit in the table forever.
     */
    @Query(
        """
        SELECT * FROM playback_sessions
        WHERE profileId = :profileId AND state IN ('${SessionOutboxState.OPEN}', '${SessionOutboxState.PENDING}')
            AND sessionId NOT IN (:reserved)
            AND (:excludingBook IS NULL OR remoteBookId != :excludingBook)
        ORDER BY updatedAt ASC, bookKey ASC, startedAt ASC, rowid ASC
        LIMIT :limit
        """,
    )
    suspend fun pending(
        profileId: String,
        limit: Int,
        reserved: List<String> = emptyList(),
        excludingBook: String? = null,
    ): List<PlaybackSessionEntity>

    /**
     * Marks a session the server accepted.
     *
     * `wasProgressApplied` is stored rather than acted on. An accepted session whose position the server
     * declined is *done* — it held something newer — and retrying it would be the app fighting the conflict
     * rule PLAY-004 asks it to respect.
     */
    @Query(
        """
        UPDATE playback_sessions
        SET state = :syncedState, syncedAt = :syncedAt, wasProgressApplied = :wasProgressApplied,
            lastErrorCode = NULL
        WHERE sessionId = :sessionId
        """,
    )
    suspend fun markSynced(sessionId: String, syncedState: String, syncedAt: Long, wasProgressApplied: Boolean): Int

    /**
     * Records an attempt that did not land.
     *
     * The row stays where it is. There is no attempt ceiling on purpose: an outbox that gives up on a
     * session has lost the listening in it, and product priority 2 does not allow that. [attempts] is a
     * diagnostic, and a number that keeps climbing is the honest report of a server that keeps refusing.
     */
    @Query(
        """
        UPDATE playback_sessions
        SET attempts = attempts + 1, lastErrorCode = :errorCode
        WHERE sessionId IN (:sessionIds)
        """,
    )
    suspend fun markAttempted(sessionIds: List<String>, errorCode: String?): Int

    /** Finalize interrupted sessions, preserving live checkpoints reserved by the current process. */
    @Query(
        """
        UPDATE playback_sessions
        SET state = :pendingState
        WHERE profileId = :profileId AND state = :openState AND sessionId NOT IN (:reserved)
        """,
    )
    suspend fun closeOpen(
        profileId: String,
        openState: String,
        pendingState: String,
        reserved: List<String> = emptyList(),
    ): Int

    /**
     * PRODUCT_SPEC PLAY-005 — "synced outbox records are retained for seven days, then compacted".
     *
     * Only `Synced` rows, and only by [syncedAt]. Compacting on `updatedAt` would delete a session recorded
     * eight days ago that has still never reached the server — which is precisely the session worth keeping.
     */
    @Query(
        """
        DELETE FROM playback_sessions
        WHERE state = :syncedState AND syncedAt IS NOT NULL AND syncedAt < :before
        """,
    )
    suspend fun compact(syncedState: String, before: Long): Int

    @Query(
        """
        SELECT COUNT(*) FROM playback_sessions
        WHERE profileId = :profileId AND state != '${SessionOutboxState.PREPARED}'
        """,
    )
    fun observeCount(profileId: String): Flow<Int>

    /** Count every status in one snapshot so an Open row moving to Pending is counted once. */
    @Query(
        """
        SELECT COUNT(*) AS total,
            COUNT(CASE WHEN state IN ('${SessionOutboxState.OPEN}', '${SessionOutboxState.UNOBSERVED}')
                THEN 1 END) AS openCount,
            COUNT(CASE WHEN state = '${SessionOutboxState.PENDING}' THEN 1 END) AS pendingCount,
            COUNT(CASE WHEN state = '${SessionOutboxState.SYNCED}' THEN 1 END) AS syncedCount,
            COUNT(CASE WHEN wasProgressApplied = 0 THEN 1 END) AS declinedCount
        FROM playback_sessions
        WHERE profileId = :profileId AND state != '${SessionOutboxState.PREPARED}'
        """,
    )
    fun observeCounts(profileId: String): Flow<SessionOutboxCounts>

    /** The most recently accepted row, which is what "last synced" on the diagnostics screen means. */
    @Query(
        """
        SELECT * FROM playback_sessions
        WHERE profileId = :profileId AND syncedAt IS NOT NULL
        ORDER BY syncedAt DESC
        LIMIT 1
        """,
    )
    fun observeLastSynced(profileId: String): Flow<PlaybackSessionEntity?>

    /**
     * The most recent failure that is still queued.
     *
     * Ordered by `updatedAt` rather than by attempt count: the question the screen answers is "is the thing
     * I just listened to stuck", not "which row has failed most often since install".
     */
    @Query(
        """
        SELECT * FROM playback_sessions
        WHERE profileId = :profileId AND state IN ('${SessionOutboxState.OPEN}', '${SessionOutboxState.PENDING}')
            AND lastErrorCode IS NOT NULL
        ORDER BY updatedAt DESC
        LIMIT 1
        """,
    )
    fun observeLastFailure(profileId: String): Flow<PlaybackSessionEntity?>
}

data class SessionOutboxCounts(
    val total: Int,
    val openCount: Int,
    val pendingCount: Int,
    val syncedCount: Int,
    val declinedCount: Int,
)
