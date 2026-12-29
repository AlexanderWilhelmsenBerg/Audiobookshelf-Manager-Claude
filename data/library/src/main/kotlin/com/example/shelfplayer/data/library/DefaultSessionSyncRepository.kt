package com.example.shelfplayer.data.library

import com.example.shelfplayer.core.common.dispatcher.Dispatcher
import com.example.shelfplayer.core.common.dispatcher.ShelfDispatcher
import com.example.shelfplayer.core.common.log.LogCategory
import com.example.shelfplayer.core.common.log.LogField
import com.example.shelfplayer.core.common.log.Logger
import com.example.shelfplayer.core.common.log.debug
import com.example.shelfplayer.core.common.log.info
import com.example.shelfplayer.core.common.time.AppClock
import com.example.shelfplayer.core.common.time.ServerClock
import com.example.shelfplayer.core.database.DatabaseTransactionRunner
import com.example.shelfplayer.core.database.dao.ProfileDao
import com.example.shelfplayer.core.database.dao.ProgressDao
import com.example.shelfplayer.core.database.dao.SessionOutboxDao
import com.example.shelfplayer.core.database.entity.EntityKey
import com.example.shelfplayer.core.database.entity.PlaybackSessionEntity
import com.example.shelfplayer.core.database.entity.SessionOutboxState
import com.example.shelfplayer.core.datastore.AppSettingsDataSource
import com.example.shelfplayer.core.model.AppError
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.getOrNull
import com.example.shelfplayer.core.model.library.PlaybackSession
import com.example.shelfplayer.core.model.playback.OfflineSession
import com.example.shelfplayer.core.model.playback.OfflineSessionResult
import com.example.shelfplayer.core.model.playback.SessionProgress
import com.example.shelfplayer.core.model.playback.SessionSyncDiagnostics
import com.example.shelfplayer.core.model.playback.SyncOutcome
import com.example.shelfplayer.core.model.playback.SyncTrigger
import com.example.shelfplayer.core.model.resultOf
import com.example.shelfplayer.domain.repository.BookChangeClose
import com.example.shelfplayer.domain.repository.SessionSyncRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.absoluteValue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds

/**
 * PRODUCT_SPEC PLAY-004 / PLAY-005 — the session outbox, and the two routes out of it.
 *
 * ### Write first, send second, always
 *
 * Every method here updates the row before it touches the network, and none of them removes a row because a
 * request failed. That ordering is the whole design: a position that was attempted and lost is
 * indistinguishable from one that was never recorded, and product priority 2 does not allow either. The
 * consequence is that a failure is not an error the caller has to handle carefully — it means "still queued".
 *
 * ### What is deliberately absent
 *
 * **No clamping.** The position sent is the position observed, and ordinary uploads use its observation time.
 * The server takes the newer timestamp and lets progress move *backwards*, which is exactly PLAY-004's "never
 * blindly chooses the maximum position" — implemented on the server, and the app's job is to feed it honest
 * input rather than to pre-empt it. Sending `max(local, remote)` here, or stamping `updatedAt` at upload time,
 * would defeat a rule the server already gets right.
 *
 * **No retry ceiling.** `attempts` climbs and the row stays. An outbox that gave up would be discarding
 * listening the user did.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class DefaultSessionSyncRepository
@Suppress("LongParameterList") // Keep the transaction and both DAO boundaries explicit.
@Inject
constructor(
    private val settings: AppSettingsDataSource,
    private val profileDao: ProfileDao,
    private val outbox: SessionOutboxDao,
    // PRODUCT_SPEC PLAY-004 — the outbox is where a *session* lives; this is where the book's position
    // lives, and it is the table that has to stop claiming the position is unsent once it has been sent.
    private val progressDao: ProgressDao,
    private val transaction: DatabaseTransactionRunner,
    private val requests: SessionSyncRequests,
    private val serverClock: ServerClock,
    private val clock: AppClock,
    private val logger: Logger,
    @param:Dispatcher(ShelfDispatcher.Io) private val ioDispatcher: CoroutineDispatcher,
) : SessionSyncRepository {

    // ABS replaces the history values when the same UUID is uploaded again. Two drains must deliver
    // those snapshots in order, while local playback can keep recording new progress during upload.
    private val drainGate = Mutex()

    // Reserve the durable row while its live delta is staged or in flight. Process death drops
    // these transient reservations, so the next drain can recover the stored intervals.
    private val liveCheckpoints = ConcurrentHashMap<String, Any>()

    // A drain can overlap a preparation. Never advance this cutoff during the repository lifetime.
    private val abandonedBefore = clock.now().minusMillis(RETENTION.inWholeMilliseconds).toEpochMilli()

    /**
     * Why the last sync ran, held in memory rather than in a column.
     *
     * It is a property of this *process*, not of a session: the row records that a position was accepted, and
     * the trigger records which of PLAY-004's moments asked for it. Persisting it would make the screen report
     * a reason from a previous run of the app as though it had just happened.
     */
    private val lastTrigger = MutableStateFlow<SyncTrigger?>(null)

    override suspend fun openSession(session: PlaybackSession, startedAt: Instant): AppResult<String> {
        val opened = prepareSession(session, startedAt)
        if (opened is AppResult.Success) resolvePreparation(opened.value, installed = true)
        return opened
    }

    override suspend fun prepareSession(session: PlaybackSession, startedAt: Instant): AppResult<String> {
        val id = UUID.randomUUID().toString()
        var handedOff = false
        try {
            val result = insertPreparation(session, startedAt, id)
            handedOff = result is AppResult.Success
            return result
        } finally {
            // Cancellation can land after SQLite committed but before the caller received its id.
            if (!handedOff) resolvePreparation(id, installed = false)
        }
    }

    private suspend fun insertPreparation(
        session: PlaybackSession,
        startedAt: Instant,
        sessionId: String,
    ): AppResult<String> = withContext(ioDispatcher) {
        val profile = profileDao.findProfile(session.profileId.value)
            ?: return@withContext AppResult.Failure(AppError.Authentication())
        outbox.upsert(
            PlaybackSessionEntity(
                sessionId = sessionId,
                profileId = profile.profileId,
                serverId = profile.serverId,
                bookKey = EntityKey.of(profile.serverId, session.bookId.value),
                remoteBookId = session.bookId.value,
                remoteSessionId = session.id.takeIf(String::isNotBlank),
                title = session.title,
                author = session.author,
                state = SessionOutboxState.PREPARED,
                positionMillis = session.startAt.inWholeMilliseconds.coerceAtLeast(0),
                durationMillis = session.duration.inWholeMilliseconds.coerceAtLeast(0),
                timeListenedMillis = 0,
                startedAt = startedAt.toEpochMilli(),
                updatedAt = startedAt.toEpochMilli(),
                syncedAt = null,
                wasProgressApplied = null,
                attempts = 0,
                lastErrorCode = null,
            ),
        )
        AppResult.Success(sessionId)
    }

    override suspend fun resolvePreparation(sessionId: String, installed: Boolean) {
        withContext(NonCancellable + ioDispatcher) {
            if (installed) outbox.activatePrepared(sessionId) else outbox.discardPrepared(sessionId)
        }
    }

    /** Only writes with an active sender can be awaited. Staged handoffs may still be refused. */
    private open class PendingPosition(val id: String) {
        val released = CompletableDeferred<Unit>()
    }

    private class Successor(id: String) : PendingPosition(id)

    /**
     * PLAY-004. An open for the same book must let its reserved rewind enter the regular
     * timestamp-based drain first. Other books, profiles and background drains stay independent.
     * Never hold the database transaction or the drain lock while waiting for a close.
     */
    internal suspend fun awaitReservedPosition(profileId: ProfileId, bookId: LibraryItemId) {
        for (reservation in liveCheckpoints.values.filterIsInstance<PendingPosition>()) {
            val row = outbox.find(reservation.id) ?: continue
            if (row.profileId == profileId.value && row.remoteBookId == bookId.value) {
                reservation.released.await()
            }
        }
    }

    override suspend fun checkpointPosition(
        sessionId: String,
        profileId: ProfileId,
        bookId: LibraryItemId,
        position: Duration,
        updatedAt: Instant,
    ): AppResult<Unit> = withContext(ioDispatcher) {
        resultOf(onError = { AppError.Storage(summary = "Could not save the current playback position.") }) {
            transaction<Unit> {
                if (liveCheckpoints[sessionId] is Successor) {
                    outbox.checkpointPosition(
                        sessionId,
                        profileId.value,
                        bookId.value,
                        position.inWholeMilliseconds,
                        updatedAt.toEpochMilli(),
                    )
                }
            }
        }
    }

    override suspend fun checkpointForChange(
        sessionId: String,
        progress: SessionProgress,
        updatedAt: Instant,
    ): AppResult<BookChangeClose> = withContext(ioDispatcher) {
        resultOf(onError = { AppError.Storage(summary = "Could not save the outgoing playback position.") }) {
            val stored = committedSession(sessionId) ?: return@withContext missingSession()
            val row = stored.withProgress(progress, updatedAt, closing = false)
            val reservation = row.remoteSessionId?.let { Any() }
            record(row, reservation)
            object : BookChangeClose {
                override val listeningStored = row.remoteSessionId == null
                private var successor: Successor? = null

                override fun reserveSuccessor(sessionId: String) {
                    val next = Successor(sessionId)
                    if (successor == null && liveCheckpoints.putIfAbsent(sessionId, next) == null) successor = next
                }

                override suspend fun send() = closeCheckpoint(stored, row, progress, reservation)

                override fun release() {
                    releaseReservation(row.sessionId, reservation)
                    successor?.let {
                        releaseReservation(it.id, it)
                        it.released.complete(Unit)
                    }
                }
            }
        }
    }

    private suspend fun record(row: PlaybackSessionEntity, reservation: Any?) {
        if (reservation == null) return outbox.upsert(row)
        var previous: Any? = null
        var committed = false
        try {
            transaction {
                outbox.upsert(row)
                previous = liveCheckpoints.put(row.sessionId, reservation)
            }
            committed = true
        } finally {
            // Room can roll back after the block returns. Keep the last durable close usable.
            if (!committed) {
                val prior = previous
                if (prior == null) {
                    releaseReservation(row.sessionId, reservation)
                } else {
                    liveCheckpoints.replace(row.sessionId, reservation, prior)
                }
            }
        }
    }

    /** Seal exactly this snapshot. A newer seek, an intervening drain or a duplicate close wins. */
    private suspend fun closeCheckpoint(
        previous: PlaybackSessionEntity,
        row: PlaybackSessionEntity,
        progress: SessionProgress,
        reservation: Any?,
    ): AppResult<SyncOutcome> = deliver(row, reservation) { delivery ->
        withContext(ioDispatcher) {
            val claimed = transaction {
                val owned = liveCheckpoints[row.sessionId] === reservation && outbox.find(row.sessionId) == row
                val matches = owned && (row.state == SessionOutboxState.SYNCED || outbox.finishOpen(row.sessionId) == 1)
                if (matches && delivery != null) liveCheckpoints[row.sessionId] = delivery
                matches
            }
            if (!claimed) return@withContext AppResult.Success(SyncOutcome.Unacknowledged)
            sendRecorded(previous, row, progress, SyncTrigger.BookChanged, closing = true)
        }
    }

    /** A stale close cannot expose a new live send to a drain. Failed delivery allows an offline retry. */
    private suspend fun deliver(
        row: PlaybackSessionEntity,
        previous: Any?,
        send: suspend (Any?) -> AppResult<SyncOutcome>,
    ): AppResult<SyncOutcome> {
        val delivery = row.remoteSessionId?.let { PendingPosition(row.sessionId) }
        return try {
            send(delivery)
        } finally {
            releaseReservation(row.sessionId, delivery)
            releaseReservation(row.sessionId, previous)
            delivery?.released?.complete(Unit)
        }
    }

    private fun releaseReservation(sessionId: String, reservation: Any?) {
        if (reservation != null) liveCheckpoints.remove(sessionId, reservation)
    }

    private suspend fun committedSession(sessionId: String) =
        outbox.find(sessionId)?.takeUnless { it.state == SessionOutboxState.PREPARED }

    private fun missingSession() = AppResult.Failure(
        AppError.Conflict(summary = "That listening session is no longer recorded on this device."),
    )

    override suspend fun syncOpenSession(
        sessionId: String,
        progress: SessionProgress,
        updatedAt: Instant,
        trigger: SyncTrigger,
    ): AppResult<SyncOutcome> = send(sessionId, progress, updatedAt, trigger, closing = false)

    override suspend fun closeSession(
        sessionId: String,
        progress: SessionProgress,
        updatedAt: Instant,
        trigger: SyncTrigger,
    ): AppResult<SyncOutcome> = send(sessionId, progress, updatedAt, trigger, closing = true)

    /**
     * The shared path: store the position, then try to send it.
     *
     * [closing] chooses the state the row lands in and the route the request takes. Everything before that is
     * identical, which is the point — a close that fails must leave the same durable row a sync that fails
     * does, or the last position of a book would be the one most likely to be lost.
     */
    private suspend fun send(
        sessionId: String,
        progress: SessionProgress,
        updatedAt: Instant,
        trigger: SyncTrigger,
        closing: Boolean,
    ): AppResult<SyncOutcome> = withContext(ioDispatcher) {
        val stored = committedSession(sessionId) ?: return@withContext missingSession()
        if (!closing && stored.isRedundant(progress, trigger)) {
            // The batch verdict can settle listening history without applying its position.
            // A stationary tick leaves the settled row alone and preserves the local progress.
            if (stored.wasProgressApplied != true) {
                return@withContext AppResult.Success(SyncOutcome.Unacknowledged)
            }
            // The skip asserts the server already holds this position, so the progress row has nothing
            // unsent — and saying so is not optional. Every `recordPosition` sets `hasUnsyncedChanges`,
            // and the upload is what clears it; a skip that stayed silent left the flag standing, and a
            // standing flag makes the freshness check answer `Current` without asking the server at all.
            // That is exactly what the first version of this guard did. R-92.
            markProgressSynced(stored.profileId, stored.bookKey, progress.position)
            logger.debug(
                LogCategory.Playback,
                "Nothing new to sync, so the server's position is left alone",
                LogField.Public("trigger", trigger.name),
                LogField.Millis("position", progress.position.inWholeMilliseconds),
            )
            return@withContext AppResult.Success(SyncOutcome.Accepted)
        }
        val row = stored.withProgress(progress, updatedAt, closing)
        deliver(row, liveCheckpoints[sessionId]) { delivery ->
            record(row, delivery)
            sendRecorded(stored, row, progress, trigger, closing)
        }
    }

    private fun PlaybackSessionEntity.withProgress(
        progress: SessionProgress,
        updatedAt: Instant,
        closing: Boolean,
    ): PlaybackSessionEntity {
        // A previous batch may already have credited this UUID. Keep it settled even if the process
        // dies before a live zero-delta close. Reopening it with 0 would replace the uploaded history.
        val unchanged = repeatsObservation(progress, updatedAt)
        if (unchanged && (state == SessionOutboxState.SYNCED || state == SessionOutboxState.UNOBSERVED)) return this
        return copy(
            positionMillis = progress.position.inWholeMilliseconds.coerceAtLeast(0),
            durationMillis = progress.duration.inWholeMilliseconds.takeIf { it > 0 } ?: durationMillis,
            timeListenedMillis = listeningTimeForOutbox(progress.timeListened, unchanged),
            updatedAt = updatedAt.toEpochMilli(),
            state = if (closing) SessionOutboxState.PENDING else SessionOutboxState.OPEN,
        )
    }

    /**
     * Live sync and close overwrite progress without transmitting the observation time.
     * Before replaying a previously journaled position, leave a competing or unverifiable
     * version to the timestamp-aware batch route. A fresh local move can still sync live.
     */
    private suspend fun requiresBatch(previous: PlaybackSessionEntity, row: PlaybackSessionEntity): Boolean {
        if (row.updatedAt != previous.updatedAt || clock.now().toEpochMilli() <= row.updatedAt) return false
        val server = requests.serverProgress(ProfileId(row.profileId), LibraryItemId(row.remoteBookId))
            .getOrNull() ?: return true
        return server.updatedAt.toEpochMilli() > row.updatedAt &&
            (server.isFinished || server.position.inWholeMilliseconds != row.positionMillis)
    }

    private suspend fun sendRecorded(
        previous: PlaybackSessionEntity,
        stored: PlaybackSessionEntity,
        progress: SessionProgress,
        trigger: SyncTrigger,
        closing: Boolean,
    ): AppResult<SyncOutcome> {
        val sessionId = stored.sessionId
        lastTrigger.value = trigger
        // A session that never reached the server has no id to sync against, so the offline route is the only
        // one open to it. Success here is honest — the position is durably queued and the drain is what sends
        // it — but it is emphatically **not** an acknowledgement, and a caller that treated it as one would
        // build a freshness baseline the server has never seen. See `SyncOutcome`.
        // PLAY-004. An untouched server reply cannot replace the rewind whose upload failed.
        if (stored.state == SessionOutboxState.UNOBSERVED) return AppResult.Success(SyncOutcome.Queued)
        val remoteId = stored.remoteSessionId ?: return AppResult.Success(SyncOutcome.Queued)
        // A recovered connection must not acknowledge a retained interval by sending a zero delta.
        val settled = stored.state == SessionOutboxState.SYNCED
        val retained = !settled && progress.timeListened == Duration.ZERO && stored.timeListenedMillis > 0
        if (retained) return AppResult.Success(SyncOutcome.Queued)
        if (requiresBatch(previous, stored)) {
            if (settled) return AppResult.Success(SyncOutcome.Unacknowledged)
            // No live request went out. Future deltas must extend this same offline UUID, including
            // after a drain or process interruption. Never infer this from a missing live reply.
            outbox.useBatchDelivery(sessionId)
            return AppResult.Success(SyncOutcome.Queued)
        }
        val profileId = ProfileId(stored.profileId)
        val result = if (closing) {
            requests.close(profileId, remoteId, progress)
        } else {
            requests.sync(profileId, remoteId, progress)
        }
        return when (result) {
            is AppResult.Failure -> {
                outbox.markAttempted(listOf(sessionId), result.error.code)
                AppResult.Failure(result.error)
            }

            is AppResult.Success -> {
                // Accepted against a server session, so the position *was* applied: the live route answers
                // `200` or it does not answer at all — there is no per-session verdict to read, unlike the
                // offline batch. See `docs/api-compatibility.md`.
                outbox.markSynced(
                    sessionId = sessionId,
                    syncedState = SessionOutboxState.SYNCED,
                    syncedAt = clock.now().toEpochMilli(),
                    wasProgressApplied = true,
                )
                markProgressSynced(stored.profileId, stored.bookKey, progress.position)
                logger.info(
                    LogCategory.Playback,
                    "The server accepted a position",
                    LogField.Public("trigger", trigger.name),
                    LogField.Millis("position", progress.position.inWholeMilliseconds),
                )
                AppResult.Success(SyncOutcome.Accepted)
            }
        }
    }

    override suspend fun drainOutbox(profileId: ProfileId?): AppResult<Int> = drain(profileId, opening = null)

    internal suspend fun drainBeforeOpen(profileId: ProfileId, bookId: LibraryItemId): AppResult<Int> =
        drain(profileId, opening = bookId)

    private suspend fun drain(profileId: ProfileId?, opening: LibraryItemId?): AppResult<Int> =
        withContext(ioDispatcher) {
            drainGate.withLock {
                val owner = profileId ?: activeProfile()?.profileId?.let(::ProfileId)
                if (owner == null) AppResult.Failure(AppError.Authentication()) else drainProfile(owner, opening)
            }
        }

    /**
     * PLAY-004 / PLAY-005. Read both parts of the batch under the same reservation snapshot.
     * Give the opening book's newest observation priority over the normal oldest-first queue.
     * ABS can apply equal timestamps. Send ties in start order within the batch so an earlier
     * position is not left for the next drain when both sessions settle.
     */
    private suspend fun nextBatch(profileId: ProfileId, opening: LibraryItemId?) = transaction {
        val reserved = liveCheckpoints.keys.toMutableList()
        outbox.closeOpen(profileId.value, SessionOutboxState.OPEN, SessionOutboxState.PENDING, reserved)
        val recent = opening?.let { outbox.recentPendingForBook(profileId.value, it.value, reserved, BATCH_SIZE) }
        val newest = recent?.firstOrNull()
        if (newest == null) {
            outbox.pending(profileId.value, BATCH_SIZE, reserved)
        } else {
            val priority = recent.takeWhile { it.updatedAt == newest.updatedAt }.asReversed()
            priority + outbox.pending(profileId.value, BATCH_SIZE - priority.size, reserved, newest.remoteBookId)
        }
    }

    private suspend fun drainProfile(profileId: ProfileId, opening: LibraryItemId?): AppResult<Int> {
        val queued = nextBatch(profileId, opening)
        if (queued.isEmpty()) {
            compact()
            return AppResult.Success(0)
        }
        val sessions = queued.map { row -> row.toOfflineSession() }
        val startedAt = clock.now()
        val uploaded = requests.upload(profileId, sessions)
        return when (uploaded) {
            is AppResult.Failure -> {
                outbox.markAttempted(queued.map(PlaybackSessionEntity::sessionId), uploaded.error.code)
                AppResult.Failure(uploaded.error)
            }

            is AppResult.Success -> {
                val results = uploaded.value.filter { it.wasAccepted }.associateBy { it.id }
                val completedAt = clock.now()
                val bookCounts = queued.groupingBy { it.bookKey }.eachCount()
                val settled = queued.count { row ->
                    val response = results[row.sessionId] ?: return@count false
                    settleUploaded(row, response, completedAt.toEpochMilli()) ||
                        (
                            response.wasProgressApplied && bookCounts[row.bookKey] == 1 &&
                                repairAppCreatedProgress(profileId, row, startedAt..completedAt)
                            )
                }
                val unresolved = queued.map(PlaybackSessionEntity::sessionId) - results.keys
                if (unresolved.isNotEmpty()) outbox.markAttempted(unresolved, NOT_ACCEPTED)
                logger.info(
                    LogCategory.Playback,
                    "Drained the listening-session outbox",
                    LogField.Count("sent", queued.size),
                    LogField.Count("accepted", settled),
                    LogField.Count("stillQueued", queued.size - settled),
                )
                compact()
                AppResult.Success(settled)
            }
        }
    }

    /**
     * Audiobookshelf 2.36 dates a newly inserted progress row at the server's insertion time.
     * Use that exact version once if it still describes the accepted snapshot and was created
     * during this upload. The server timestamp comparison still protects later writes.
     */
    private suspend fun repairAppCreatedProgress(
        profileId: ProfileId,
        sent: PlaybackSessionEntity,
        uploadWindow: ClosedRange<Instant>,
    ): Boolean {
        val latest = changedPositionFromUpload(sent, uploadWindow.endInclusive) ?: return false
        val queued = latest.toOfflineSession()
        val baseline = requests.serverProgress(profileId, queued.bookId).getOrNull() ?: return false
        val samePosition = !baseline.isFinished && baseline.position.inWholeMilliseconds == sent.positionMillis
        val insertedDuringUpload = baseline.updatedAt in uploadWindow && baseline.updatedAt > queued.updatedAt
        val matchesAcceptedUpload = samePosition && insertedDuringUpload
        if (!matchesAcceptedUpload ||
            activeProfile()?.profileId != profileId.value || outbox.find(sent.sessionId) != latest
        ) {
            return false
        }

        val retry = requests.upload(profileId, listOf(queued.copy(updatedAt = baseline.updatedAt))).getOrNull()
            ?.singleOrNull { it.id == queued.id && it.wasAccepted && it.wasProgressApplied }
        return retry?.let { settleUploaded(latest, it, clock.now().toEpochMilli()) } == true
    }

    private suspend fun changedPositionFromUpload(
        sent: PlaybackSessionEntity,
        completedAt: Instant,
    ): PlaybackSessionEntity? = outbox.find(sent.sessionId)?.takeIf { current ->
        !liveCheckpoints.containsKey(sent.sessionId) &&
            current.state != SessionOutboxState.SYNCED && current.positionMillis != sent.positionMillis &&
            current.updatedAt <= completedAt.toEpochMilli()
    }

    private suspend fun settleUploaded(
        sent: PlaybackSessionEntity,
        result: OfflineSessionResult,
        syncedAt: Long,
    ): Boolean = transaction {
        if (liveCheckpoints.containsKey(sent.sessionId)) return@transaction false
        val current = outbox.find(sent.sessionId) ?: return@transaction false
        // Compare the submitted snapshot rather than just clock time. A seek can move backwards,
        // and two local observations can have the same timestamp.
        if (current.state != sent.state || current.toOfflineSession() != sent.toOfflineSession()) {
            return@transaction false
        }
        outbox.markSynced(sent.sessionId, SessionOutboxState.SYNCED, syncedAt, result.wasProgressApplied)
        if (result.wasProgressApplied) {
            markProgressSynced(sent.profileId, sent.bookKey, sent.positionMillis.milliseconds)
        }
        true
    }

    /**
     * PRODUCT_SPEC PLAY-004 — records that this book's position has reached the server.
     *
     * The session row and the progress row are two different tables with two different lifetimes: the
     * session is a record of *listening*, kept for seven days and then compacted, while the progress row is
     * the book's current position and lives as long as the book does. Uploading the first is what makes the
     * second's `hasUnsyncedChanges` false, and nothing was joining the two — see
     * [ProgressDao.markProgressSynced] for what that cost.
     *
     * [accepted] is the position the server is now holding — the one this request carried, or the queued
     * row's for the batch. The clear matches on *that*, not on a timestamp: see
     * [ProgressDao.markProgressSynced] for the race the timestamp version lost, and for the tolerance.
     *
     * Failure to clear is not failure to upload. The position is on the server either way, so this logs
     * nothing on a zero count: a book whose row moved on during the request is the ordinary case, not a
     * fault.
     */
    private suspend fun markProgressSynced(profileId: String, bookKey: String, accepted: Duration) {
        progressDao.markProgressSynced(
            profileId = profileId,
            bookKey = bookKey,
            positionMillis = accepted.inWholeMilliseconds.coerceAtLeast(0),
            toleranceMillis = REDUNDANT_POSITION_TOLERANCE_MS,
        )
    }

    /** PRODUCT_SPEC PLAY-005 — "retained for seven days for diagnostics, then compacted". */
    private suspend fun compact() {
        outbox.discardAbandonedPreparations(abandonedBefore)
        val removed = outbox.compact(
            syncedState = SessionOutboxState.SYNCED,
            before = clock.now().minusMillis(RETENTION.inWholeMilliseconds).toEpochMilli(),
        )
        if (removed > 0) {
            logger.info(
                LogCategory.Playback,
                "Compacted uploaded listening sessions past their retention",
                LogField.Count("removed", removed),
            )
        }
    }

    override fun observeDiagnostics(): Flow<SessionSyncDiagnostics> = settings.activeProfileId
        .flatMapLatest { profileId ->
            if (profileId == null) {
                // The skew reading survives having no profile: it is a fact about this device's clock, and it
                // is measured by every request the app has ever made, including a sign-in that failed.
                serverClock.skew.map { reading -> SessionSyncDiagnostics(clockSkew = reading) }
            } else {
                diagnosticsFor(profileId.value)
            }
        }

    private fun diagnosticsFor(profileId: String): Flow<SessionSyncDiagnostics> = combine(
        outbox.observeCounts(profileId),
        outbox.observeLastSynced(profileId),
        outbox.observeLastFailure(profileId),
        combine(lastTrigger, serverClock.skew, ::Pair),
    ) { counts, lastSynced, lastFailure, session ->
        SessionSyncDiagnostics(
            sessionsRecorded = counts.total,
            // Open rows are pending too: the server has not accepted them, which is the only thing "pending"
            // means here. Reporting them apart would make a book being listened to right now read as synced.
            sessionsPending = counts.openCount + counts.pendingCount,
            sessionsOpen = counts.openCount,
            sessionsSynced = counts.syncedCount,
            progressDeclined = counts.declinedCount,
            lastSyncedAt = lastSynced?.syncedAt?.let(Instant::ofEpochMilli),
            lastTrigger = session.first,
            lastFailureCode = lastFailure?.lastErrorCode,
            clockSkew = session.second,
        )
    }

    private suspend fun activeProfile() = settings.current().activeProfileId
        .takeIf(String::isNotBlank)
        ?.let { profileDao.findProfile(it) }

    private fun PlaybackSessionEntity.toOfflineSession() = OfflineSession(
        id = sessionId,
        bookId = LibraryItemId(remoteBookId),
        title = title,
        author = author,
        progress = SessionProgress(
            position = positionMillis.milliseconds,
            duration = durationMillis.milliseconds,
            timeListened = timeListenedMillis.milliseconds,
        ),
        startedAt = Instant.ofEpochMilli(startedAt),
        updatedAt = Instant.ofEpochMilli(updatedAt),
    )

    private companion object {
        /** PRODUCT_SPEC PLAY-005 — the retention before compaction. */
        val RETENTION: Duration = 7.days

        /**
         * How many sessions one drain uploads.
         *
         * Bounded because the batch is a single request body and a device that was offline for a fortnight
         * could have queued a lot of them. What is left is sent by the next drain — the queue is durable, so a
         * bound delays an upload rather than dropping it.
         */
        const val BATCH_SIZE = 50

        const val NOT_ACCEPTED = "not_accepted"
    }
}

/**
 * PRODUCT_SPEC SYNC-002 — whether this sync would tell the server anything it does not already know.
 *
 * ### The defect this exists for, which was destroying other devices' progress
 *
 * `POST /api/session/{id}/sync` is a **write**. It sets the session's `currentTime`, and Audiobookshelf
 * carries that through to the item's media progress — so every sync overwrites whatever any other client
 * has put there since.
 *
 * BookWave sent one every thirty seconds *whether or not the position had moved*, including while paused.
 * A device log caught it:
 *
 * ```
 * 14:41:46 trigger=Paused          position=22207165ms   <- real; the player had moved
 * 14:42:04 trigger=Interval        position=22207165ms   <- same position, paused
 * 14:42:17 trigger=AppBackgrounded position=22207165ms   <- same position again
 * ```
 *
 * The listener paused, went to the web player, moved the book to 2:25:25 — and BookWave posted 6:10:07
 * back over it within thirty seconds. The freshness check then asked the server, which by that point held
 * BookWave's own position, and correctly answered `Current`. Three device runs read as "the position
 * doesn't sync"; the app was overwriting the answer before it asked the question.
 *
 * ### Three conditions, and each one is load-bearing
 *
 * **Only the unprompted triggers.** [SyncTrigger.Interval] and [SyncTrigger.AppBackgrounded] are the two
 * that fire without the listener doing anything, and they are the two in the log doing the damage.
 * Everything else — a pause, a seek, a chapter, a track, a shutdown — is somebody's decision, and a
 * decision is reported even when it barely moved the position.
 *
 * **Only after the listening-session row is settled.** A row left `Open` by a failure still needs an
 * upload. Whether the settled position was applied is a separate verdict checked by the caller.
 *
 * **A tolerance, not equality**, and the log is why. Two consecutive syncs of a *paused* player reported
 * `22256204ms` and `22256207ms` — three milliseconds apart, because the position is read back from the
 * player rather than remembered. Exact equality would have skipped neither.
 * [REDUNDANT_POSITION_TOLERANCE_MS] is far below the thirty seconds a playing book covers between
 * interval syncs and far above that drift.
 *
 * ### What this gives up, and it is not nothing
 *
 * Syncing every thirty seconds also kept the server session warm. How long Audiobookshelf leaves an
 * un-synced session open is **unobserved** (PRODUCT_SPEC 22.4), so a long pause may now end with a sync
 * against a session the server has closed. That path already exists and is handled — the failure marks
 * the outbox row and the drain sends it through `/api/session/local-all` — and the skip is logged, so the
 * next device run can tell the two apart. `docs/risks.md` R-91.
 */
internal fun PlaybackSessionEntity.isRedundant(progress: SessionProgress, trigger: SyncTrigger): Boolean {
    if (trigger != SyncTrigger.Interval && trigger != SyncTrigger.AppBackgrounded) return false
    if (state != SessionOutboxState.SYNCED) return false
    val positionMoved =
        (progress.position.inWholeMilliseconds - positionMillis).absoluteValue >= REDUNDANT_POSITION_TOLERANCE_MS
    val intervalMillis = progress.timeListened.inWholeMilliseconds
    val listenedGrew = if (remoteSessionId == null) {
        intervalMillis > 0
    } else {
        intervalMillis - timeListenedMillis >= REDUNDANT_POSITION_TOLERANCE_MS
    }
    return !positionMoved && !listenedGrew
}

private fun PlaybackSessionEntity.repeatsObservation(progress: SessionProgress, observedAt: Instant): Boolean {
    val samePosition = (positionMillis - progress.position.inWholeMilliseconds).absoluteValue <
        REDUNDANT_POSITION_TOLERANCE_MS
    return samePosition && updatedAt == observedAt.toEpochMilli() && progress.timeListened == Duration.ZERO
}

private fun PlaybackSessionEntity.listeningTimeForOutbox(delta: Duration, unchanged: Boolean): Long {
    val listened = delta.coerceAtLeast(Duration.ZERO)
    // Offline batch updates replace the history for the UUID with the whole session total.
    if (remoteSessionId == null) return (timeListenedMillis.milliseconds + listened).inWholeMilliseconds
    // A zero-delta close of a deferred pause must preserve the history under this UUID.
    return if (unchanged && wasProgressApplied != true) timeListenedMillis else listened.inWholeMilliseconds
}

/**
 * How far a *paused* player's reported position may drift and still count as unchanged, in milliseconds.
 *
 * A second. The position is read back from the player on every sync rather than remembered, so it wobbles
 * by a few milliseconds even at a standstill; a playing book covers thirty seconds between interval syncs.
 * Nothing in between is a case this has to tell apart.
 */
private const val REDUNDANT_POSITION_TOLERANCE_MS = 1_000L
