package com.example.shelfplayer.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.example.shelfplayer.core.common.dispatcher.ApplicationScope
import com.example.shelfplayer.core.common.dispatcher.Dispatcher
import com.example.shelfplayer.core.common.dispatcher.ShelfDispatcher
import com.example.shelfplayer.core.common.log.LogCategory
import com.example.shelfplayer.core.common.log.LogField
import com.example.shelfplayer.core.common.log.Logger
import com.example.shelfplayer.core.common.log.debug
import com.example.shelfplayer.core.common.time.AppClock
import com.example.shelfplayer.core.model.AppError
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.library.PlaybackSession
import com.example.shelfplayer.core.model.playback.SessionProgress
import com.example.shelfplayer.core.model.playback.SyncOutcome
import com.example.shelfplayer.core.model.playback.SyncTrigger
import com.example.shelfplayer.domain.playback.ListenedTime
import com.example.shelfplayer.domain.playback.PositionObservation
import com.example.shelfplayer.domain.playback.ResumeBaseline
import com.example.shelfplayer.domain.repository.BookChangeClose
import com.example.shelfplayer.domain.repository.SessionSyncRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * PRODUCT_SPEC PLAY-004 / PLAY-005 — when a position goes back to the server.
 *
 * The durable repository remains the source of truth. This coordinator owns only the live transition
 * between sessions and the player state needed to build each write. All transitions and remote syncs are
 * serialized by [gate], while player-backed mutable state is read or changed on [mainDispatcher].
 */
@Singleton
class SessionSyncCoordinator @Inject constructor(
    private val repository: SessionSyncRepository,
    private val baseline: ResumeBaseline,
    private val clock: AppClock,
    private val logger: Logger,
    private val rememberedBookRecorder: RememberedBookRecorder = RememberedBookRecorder.None,
    private val volumeEffects: PlaybackVolumeEffects,
    @param:ApplicationScope private val applicationScope: CoroutineScope,
    @param:Dispatcher(ShelfDispatcher.MainImmediate) private val mainDispatcher: CoroutineDispatcher,
) {
    private var player: Player? = null
    private var commandGeneration: () -> Long = { 0L }
    private var effectivePosition: ((Player) -> Duration)? = null
    private var current: Active? = null
    private var successor: Successor? = null
    private val listened = ListenedTime()
    private var ticker: Job? = null

    /**
     * One remote-session operation at a time.
     *
     * This protects more than two overlapping sync requests: opening a new book is itself a session
     * transition, so it must not overtake an interval/pause sync or another book opening.
     */
    private val gate = Mutex()

    /** Given the player it reads positions from, as the sleep timer is. `null` on teardown. */
    fun attach(player: Player, commandGeneration: () -> Long = { 0L }, effectivePosition: (Player) -> Duration) {
        this.player = player
        this.commandGeneration = commandGeneration
        this.effectivePosition = effectivePosition
        startTicker()
    }

    /** PLAY-004. Wait for a pause on the loaded book or the last close of the requested book. */
    internal suspend fun awaitPendingSync(profileId: ProfileId, bookId: LibraryItemId) = withContext(mainDispatcher) {
        fun matches(active: Active?) = active?.profileId == profileId && active.bookId == bookId
        if (matches(current) || matches(successor?.departing)) gate.withLock { Unit }
    }

    fun detach() {
        player = null
        commandGeneration = { 0L }
        effectivePosition = null
        ticker?.cancel()
        ticker = null
    }

    internal fun effectiveBookPosition(media: Player): Duration =
        if (player === media) requireNotNull(effectivePosition).invoke(media) else media.bookPosition()

    /**
     * Records the start of a session and does not return until its local outbox row exists.
     *
     * This used to launch the transition on [applicationScope] and return immediately. Callers therefore
     * handed the new item to Media3 while the old session could still be closing and the new row might not
     * exist yet. Making the operation suspend is the ordering guarantee [BookChanges] has always documented:
     * close old -> durably open new -> let playback continue.
     */
    suspend fun onSessionOpened(session: PlaybackSession) {
        gate.withLock {
            closeCurrent(SyncTrigger.BookChanged)
            val startedAt = clock.now()
            val opened = repository.openSession(
                session = session,
                startedAt = startedAt,
            )
            if (opened is AppResult.Success) {
                withContext(mainDispatcher) {
                    current = Active(opened.value, session, startedAt)
                    listened.reset(clock.elapsed())
                }
            } else if (opened is AppResult.Failure) {
                logger.debugFailure(
                    message = "The opened server session could not be recorded locally",
                    trigger = SyncTrigger.BookChanged,
                    error = opened.error,
                )
            }
        }
    }

    /**
     * Keep the outgoing player and its sync owner live until both local writes have completed.
     * Capture commands before waiting for the gate. A seek can invalidate the outgoing checkpoint
     * without changing the profile, book or player instance.
     */
    internal suspend fun acceptSession(
        session: PlaybackSession,
        stillAuthorized: suspend () -> Boolean,
        install: ((() -> Unit) -> Unit) = { commit -> commit() },
        accepted: () -> Unit,
    ): Boolean = withContext(mainDispatcher) {
        val source = player
        val command = commandGeneration()
        gate.lock()
        val previous = current
        suspend fun authorized(): Boolean =
            stillAuthorized() && source === player && command == commandGeneration() && previous === current

        var reservation: String? = null
        var installed = false
        var close: BookChangeClose? = null
        try {
            if (!authorized()) return@withContext false
            val startedAt = clock.now()
            val next = prepareSession(session, startedAt) ?: return@withContext false
            reservation = next
            if (!authorized()) return@withContext false
            val outgoing = source?.currentMediaItem
            val checkpoint = captureClose(SyncTrigger.BookChanged)
            if (checkpoint != null) {
                close = stageCheckpoint(checkpoint) ?: return@withContext false
            }
            if (!authorized()) return@withContext false
            ensureActive()
            install {
                val finalProgress = checkpoint?.let { captureFinalProgress(it, source, outgoing) }
                activate(Active(next, session, startedAt), previous, close, outgoing, finalProgress)
                installed = true
                accepted()
            }
            installed
        } finally {
            if (installed) {
                publishAndClose(checkNotNull(reservation), close)
            } else {
                try {
                    reservation?.let { sessionId ->
                        withContext(NonCancellable) { repository.resolvePreparation(sessionId, installed = false) }
                    }
                } finally {
                    gate.unlock()
                }
            }
        }
    }

    /**
     * Audio can continue during the first write. Take this last reading only inside the accepted
     * install, on the outgoing item, before changing the owner or resetting the listening clock.
     */
    private fun captureFinalProgress(initial: PreparedClose, source: Player?, outgoing: MediaItem?): PreparedClose? {
        if (current !== initial.active || player !== source || source?.currentMediaItem !== outgoing) return null
        return captureClose(SyncTrigger.BookChanged)?.takeIf {
            it.timeListened > Duration.ZERO || it.snapshot.position != initial.snapshot.position
        }
    }

    private fun activate(
        next: Active,
        previous: Active?,
        close: BookChangeClose?,
        outgoing: MediaItem?,
        finalProgress: PreparedClose?,
    ) {
        if (close == null) previous?.retire()
        current = next
        if (close != null) successor = Successor(next, requireNotNull(previous), outgoing, finalProgress)
        listened.reset(clock.elapsed())
    }

    // Resolve local ownership before observing cancellation. Otherwise a committed offline
    // interval could be indistinguishable from one still owed to Room.
    private suspend fun stageCheckpoint(checkpoint: PreparedClose): BookChangeClose? = withContext(NonCancellable) {
        val result = repository.checkpointForChange(
            checkpoint.active.sessionId,
            checkpoint.progress(staging = true),
            checkpoint.observedAt,
        )
        when (result) {
            is AppResult.Failure -> {
                logger.debugFailure("Could not save the outgoing position", SyncTrigger.BookChanged, result.error)
                null
            }

            is AppResult.Success -> result.value.also(checkpoint.active::checkpointStored)
        }
    }

    private suspend fun prepareSession(session: PlaybackSession, startedAt: Instant): String? =
        when (val result = repository.prepareSession(session, startedAt)) {
            is AppResult.Failure -> {
                logger.debugFailure("Could not prepare the new session", SyncTrigger.BookChanged, result.error)
                null
            }

            is AppResult.Success -> result.value
        }

    /** Capture the same usable book cursor as the journal, in player order and before any I/O. */
    internal fun onJournalPosition(source: Player, item: MediaItem, position: Duration, seek: Boolean) {
        val active = current ?: return
        val pending = successor
        if (source !== player || source.currentMediaItem !== item) return
        if (pending != null && (pending.active !== active || item === pending.outgoing)) return
        if (MediaItems.ownerOf(item) != active.profileId || MediaItems.bookIdOf(item) != active.bookId) return
        val observedAt = active.movement.observe(position, clock.now(), seek)
        pending?.positions?.trySend(Cursor(position, observedAt))
    }

    /**
     * Keep remote operations ordered, but allow the installed successor to persist its latest
     * cursor during the preceding close. A drain must not claim that row until local writes finish.
     */
    private fun publishAndClose(sessionId: String, close: BookChangeClose?) {
        applicationScope.launch(mainDispatcher, start = CoroutineStart.UNDISPATCHED) {
            try {
                close?.reserveSuccessor(sessionId)
                withContext(NonCancellable) { repository.resolvePreparation(sessionId, installed = true) }
                ensureActive()
                if (close != null) closeWithSuccessor(close, checkNotNull(successor))
            } finally {
                successor = null
                close?.release()
                gate.unlock()
            }
        }
    }

    /** One local writer, at most one waiting cursor. Neither drains nor replays listening time. */
    private suspend fun closeWithSuccessor(close: BookChangeClose, pending: Successor) = coroutineScope {
        val active = pending.active
        val delivery = async {
            // The first checkpoint keeps the successor reserved through the last local write.
            // Refresh only the outgoing row. If storage refuses, the first close is still valid.
            val latest = pending.finalProgress?.let { stageCheckpoint(it) } ?: close
            try {
                ensureActive()
                latest.send().reportClose(SyncTrigger.BookChanged)
            } finally {
                if (latest !== close) latest.release()
            }
        }
        while (true) {
            // Prefer an already queued seek. A seek can also arrive as the delivery callback is dispatched.
            val cursor = select<Cursor?> {
                pending.positions.onReceive { it }
                delivery.onAwait { pending.positions.tryReceive().getOrNull() }
            } ?: break
            val result = repository.checkpointPosition(
                active.sessionId,
                active.profileId,
                active.bookId,
                cursor.position,
                cursor.observedAt,
            )
            if (result is AppResult.Failure) {
                logger.debugFailure("Could not checkpoint the new book", SyncTrigger.BookChanged, result.error)
            }
        }
    }

    /**
     * PRODUCT_SPEC PLAY-004 — records that playback started or stopped, for the listening-time counter.
     *
     * Media3 calls this from the player's application thread. Every other access to [listened] is explicitly
     * moved to [mainDispatcher], so the deliberately non-thread-safe counter remains single-thread confined.
     */
    fun onPlayingChanged(isPlaying: Boolean) {
        observeAudiblePlayback(isPlaying, clock.elapsed())
    }

    /** Fire-and-forget form for triggers whose caller does not need the acknowledgement. */
    fun request(trigger: SyncTrigger, stillAuthorized: () -> Boolean = { true }) {
        applicationScope.launch { sync(trigger, stillAuthorized) }
    }

    /**
     * PRODUCT_SPEC SYNC-002 — the same sync, awaited, returning whether the server took the position.
     *
     * Awaited pause syncs and fire-and-forget interval syncs share [gate], so neither can overtake a book
     * transition or leave the server holding an older position after a newer one.
     */
    suspend fun sync(trigger: SyncTrigger, stillAuthorized: () -> Boolean = { true }): Boolean =
        gate.withLock { syncNow(trigger, stillAuthorized) }

    /**
     * PRODUCT_SPEC PLAY-004 — captures the final session snapshot before service teardown can detach the player.
     *
     * [PlaybackService.onDestroy] continues teardown immediately after this call, including `attach(null)`. The
     * player-backed facts therefore have to become immutable here, on the player's application thread, while only
     * the durable close/server attempt is allowed to outlive the service on [applicationScope].
     */
    fun onShutdown() {
        val prepared = prepareClose(SyncTrigger.ServiceShutdown) ?: return
        applicationScope.launch(mainDispatcher, start = CoroutineStart.UNDISPATCHED) {
            try {
                gate.withLock { closePrepared(prepared, SyncTrigger.ServiceShutdown) }
            } finally {
                prepared.active.retire()
            }
        }
    }

    /** PRODUCT_SPEC PLAY-005 — uploads whatever the durable outbox still contains. */
    fun drain() {
        applicationScope.launch { repository.drainOutbox() }
    }

    private suspend fun syncNow(trigger: SyncTrigger, stillAuthorized: () -> Boolean = { true }): Boolean {
        val prepared = withContext(mainDispatcher) {
            if (!stillAuthorized()) return@withContext null
            val active = current ?: return@withContext null
            val snapshot = snapshot() ?: return@withContext null
            if (!stillAuthorized() || !belongsToActiveSession(snapshot, active)) {
                logger.debug(
                    LogCategory.Playback,
                    "Skipped a stale player snapshot during session sync",
                    LogField.Public("trigger", trigger.name),
                )
                return@withContext null
            }
            PreparedSync(
                active = active,
                snapshot = snapshot,
                observedAt = active.movement.observe(snapshot.position, clock.now()),
                timeListened = active.interval(listened.drain(clock.elapsed()), staging = false),
            )
        } ?: return false

        val active = prepared.active
        val generation = baseline.generationFor(active.bookId)
        val progress = SessionProgress(
            position = prepared.snapshot.position,
            duration = prepared.snapshot.duration,
            timeListened = prepared.timeListened,
        )
        val result = repository.syncOpenSession(
            sessionId = active.sessionId,
            progress = progress,
            updatedAt = prepared.observedAt,
            trigger = trigger,
        )
        if (result is AppResult.Failure) {
            logger.debugFailure(
                message = "A position stayed queued after a sync attempt",
                trigger = trigger,
                error = result.error,
            )
            return false
        }

        val accepted = (result as AppResult.Success).value == SyncOutcome.Accepted
        if (accepted &&
            generation != null &&
            baseline.onPositionAccepted(active.bookId, progress.position, generation)
        ) {
            logger.debug(
                LogCategory.Playback,
                "The server acknowledged the position this device paused at",
                LogField.Public("trigger", trigger.name),
                LogField.Millis("position", progress.position.inWholeMilliseconds),
                LogField.Public("generation", generation.toString()),
            )
        }
        return accepted
    }

    /**
     * Finalizes the current session using a snapshot that still belongs to that session's book.
     *
     * The player can change independently of an application-scope coroutine. Book identity therefore travels
     * with the snapshot and a mismatched one is dropped rather than attached to the wrong session. The durable
     * outbox can recover an unclosed row; it cannot recover a position written to the wrong book.
     */
    private suspend fun closeCurrent(trigger: SyncTrigger) {
        val prepared = withContext(mainDispatcher) { prepareClose(trigger) } ?: return
        closePrepared(prepared, trigger)
    }

    /**
     * Captures everything a close needs while player/session ownership is still valid.
     *
     * Shutdown calls this directly from Media3's application thread before detaching the player. Other transitions
     * enter through [closeCurrent], which dispatches here on [mainDispatcher]. Clearing [current] as part of the
     * capture prevents later sync requests from re-reading teardown state.
     */
    private fun prepareClose(trigger: SyncTrigger): PreparedClose? {
        val prepared = captureClose(trigger)
        if (prepared == null) {
            current?.retire()
            listened.reset(clock.elapsed())
        }
        current = null
        return prepared
    }

    private fun captureClose(trigger: SyncTrigger): PreparedClose? {
        val active = current ?: return null
        val snapshot = snapshot() ?: return null
        if (!belongsToActiveSession(snapshot, active)) {
            logger.debug(
                LogCategory.Playback,
                "Skipped a stale player snapshot while closing a session",
                LogField.Public("trigger", trigger.name),
            )
            return null
        }
        return PreparedClose(
            active = active,
            snapshot = snapshot,
            observedAt = active.movement.observe(snapshot.position, clock.now()),
            timeListened = listened.drain(clock.elapsed()),
        )
    }

    private suspend fun closePrepared(prepared: PreparedClose, trigger: SyncTrigger) {
        repository.closeSession(
            sessionId = prepared.active.sessionId,
            progress = prepared.progress(staging = false),
            updatedAt = prepared.observedAt,
            trigger = trigger,
        ).reportClose(trigger)
    }

    private fun AppResult<SyncOutcome>.reportClose(trigger: SyncTrigger) {
        if (this is AppResult.Failure) {
            logger.debugFailure(
                message = "A session close stayed queued after the server call failed",
                trigger = trigger,
                error = error,
            )
        }
    }

    /** PRODUCT_SPEC PLAY-004 — approximately every 30 seconds while the player exists. */
    private fun startTicker() {
        ticker?.cancel()
        ticker = applicationScope.launch {
            val intervalMs = REMOTE_SYNC_INTERVAL.inWholeMilliseconds
            var waitMs = intervalMs
            while (isActive) {
                delay(waitMs)
                val started = clock.elapsed()
                gate.withLock { syncNow(SyncTrigger.Interval) }
                repository.drainOutbox()
                // Gate waits and network time count toward the period. Skip missed ticks without
                // overlapping a send or replaying several stale intervals after a long drain.
                val workMs = (clock.elapsed() - started).inWholeMilliseconds
                waitMs = intervalMs - workMs % intervalMs
            }
        }
    }

    /**
     * Reads one whole-book position from Media3.
     *
     * The returned book id is load-bearing: a position is safe to persist only while the media item that
     * produced it still belongs to [current].
     */
    private fun snapshot(): Snapshot? {
        val media = player ?: return null
        val item = media.currentMediaItem
        // Issue #88 — the idle Media3 holder has metadata and a remembered position, but it has never
        // opened a playback session and must never create progress writes merely because a car displayed it.
        val position = effectivePosition?.invoke(media)
        if (item == null || position == null) return null
        val sameAttachment = media.currentMediaItem === item && player === media
        if (MediaItems.isResumePlaceholder(item) ||
            !isPersistablePlaybackPosition(position.inWholeMilliseconds, MediaItems.isSingleFileFallback(item)) ||
            !sameAttachment
        ) {
            return null
        }
        return Snapshot(
            bookId = MediaItems.bookIdOf(item),
            owner = MediaItems.ownerOf(item),
            position = position,
            duration = media.bookDuration(),
        )
    }

    /**
     * One redaction-safe failure shape for session open/sync/close.
     *
     * `error=server` used to force a reader to correlate a separate HTTP line by timestamp. Keep the typed
     * error code but also expose the status when the error owns one, whether retry is expected, and only the
     * exception *class* for transport/unknown failures. Exception messages are deliberately excluded because
     * network exception messages routinely contain the private server host (PRODUCT_SPEC 14.5).
     */
    private fun Logger.debugFailure(message: String, trigger: SyncTrigger, error: AppError) {
        val thrown = when (error) {
            is AppError.Network -> error.cause

            is AppError.Unknown -> error.cause

            is AppError.ApiCompatibility,
            is AppError.Authentication,
            is AppError.Authorization,
            is AppError.Canceled,
            is AppError.Conflict,
            is AppError.Download,
            is AppError.Playback,
            is AppError.Security,
            is AppError.Server,
            is AppError.Storage,
            is AppError.Timeout,
            is AppError.Validation,
            -> null
        }
        debug(
            LogCategory.Playback,
            message,
            LogField.Public("trigger", trigger.name),
            LogField.Public("error", error.code),
            LogField.Public("httpStatus", (error as? AppError.Server)?.statusCode?.toString() ?: "none"),
            LogField.Public("retryable", error.isRetryable.toString()),
            LogField.Public("thrown", thrown?.let { it::class.java.simpleName } ?: "none"),
        )
    }

    private fun belongsToActiveSession(snapshot: Snapshot, active: Active): Boolean =
        snapshot.bookId == active.bookId && (snapshot.owner == null || snapshot.owner == active.profileId)

    private class Successor(
        val active: Active,
        val departing: Active,
        val outgoing: MediaItem?,
        val finalProgress: PreparedClose?,
    ) {
        val positions = Channel<Cursor>(Channel.CONFLATED)
    }

    private data class Cursor(val position: Duration, val observedAt: Instant)

    private class Active(val sessionId: String, session: PlaybackSession, startedAt: Instant) {
        val movement = PositionObservation(session.startAt, startedAt)
        val bookId = session.bookId
        val profileId = session.profileId
        private val live = session.id.isNotBlank()
        private var unsent = Duration.ZERO
        private var held: BookChangeClose? = null
        private var retired = false

        // Accessed under gate. Shutdown captures the player immediately but combines its new
        // interval with any uncommitted checkpoint only after the pending write has resolved.
        fun interval(delta: Duration, staging: Boolean): Duration {
            val total = unsent + delta
            unsent = if (staging) total else Duration.ZERO
            return total
        }

        fun checkpointStored(checkpoint: BookChangeClose) {
            // Offline Room rows already accumulated this interval. A live session still owes
            // the delta to its server if the proposed book change is rejected.
            if (!live || checkpoint.listeningStored) unsent = Duration.ZERO
            // Shutdown can retire a cleared player while its checkpoint is still being written.
            if (retired) checkpoint.release() else held = checkpoint
        }

        fun retire() {
            retired = true
            held?.release()
            held = null
        }
    }

    private data class Snapshot(
        val bookId: LibraryItemId,
        val owner: ProfileId?,
        val position: Duration,
        val duration: Duration,
    )

    private data class PreparedSync(
        val active: Active,
        val snapshot: Snapshot,
        val observedAt: Instant,
        val timeListened: Duration,
    )

    private data class PreparedClose(
        val active: Active,
        val snapshot: Snapshot,
        val observedAt: Instant,
        val timeListened: Duration,
    ) {
        fun progress(staging: Boolean) =
            SessionProgress(snapshot.position, snapshot.duration, active.interval(timeListened, staging))
    }

    private companion object {
        /** PRODUCT_SPEC PLAY-004 — "approximately every 30 seconds". */
        val REMOTE_SYNC_INTERVAL: Duration = 30.seconds
    }

    init {
        volumeEffects.addMuteListener { change ->
            if (player !== change.player) return@addMuteListener
            observeAudiblePlayback(change.player.isPlaying, change.elapsed)
        }
    }

    private fun observeAudiblePlayback(isPlaying: Boolean, at: Duration) {
        val currentPlayer = player
        val audible = isPlaying && !volumeEffects.isRouteMuted(currentPlayer)
        if (audible) rememberedBookRecorder.onPlaying(currentPlayer?.currentMediaItem)
        listened.onPlayingChanged(audible, at)
    }
}
