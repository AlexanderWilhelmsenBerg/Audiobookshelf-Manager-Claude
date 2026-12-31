package com.example.shelfplayer.feature.tvpairing

import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.domain.lock.ProfileLockGuard
import com.example.shelfplayer.domain.repository.LibraryRepository
import com.example.shelfplayer.domain.repository.PlaybackOpenOwner
import com.example.shelfplayer.domain.repository.ProfileRepository
import com.example.shelfplayer.domain.repository.capturePlaybackOpenOwner
import com.example.shelfplayer.playback.ExistingPlaybackAction
import com.example.shelfplayer.playback.PlaybackController
import com.example.shelfplayer.playback.PlaybackUiState
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** A fresh TV challenge authorizes exactly one operation, including after a reconnect or process restart. */
internal suspend fun TvPipe.respond(
    hello: TvPacket,
    status: suspend (TvPacket) -> TvPacket?,
    apply: suspend (TvPacket, suspend () -> Duration) -> Boolean,
) {
    if (hello.op != TvOp.Begin && hello.op != TvOp.Check) return
    val baseline = TvPacket(TvOp.Idle, hello.exchange, randomTvId())
    val challenge = status(baseline) ?: run {
        send(TvPacket(TvOp.Rejected, hello.exchange))
        return
    }
    send(challenge)
    if (hello.op == TvOp.Check) return
    val command = receive()
    if (!challenge.permits(command)) return
    currentCoroutineContext().ensureActive()
    val accepted = apply(command) {
        send(command.copy(op = TvOp.Ready))
        val point = receive()
        if (point.op != TvOp.Position || !command.matches(point) || command.book != point.book) {
            throw IOException("Invalid TV checkpoint")
        }
        point.position.milliseconds
    }
    val result = if (accepted) status(baseline) else null
    send(result ?: challenge.copy(op = TvOp.Rejected))
}

@Singleton
internal class TvRemoteSession @Inject constructor(
    private val playback: PlaybackController,
    private val profiles: ProfileRepository,
    private val library: LibraryRepository,
    private val lock: ProfileLockGuard,
    private val handoff: TvBookHandoff,
    private val links: SavedTvLinks,
) {
    private val commands = Mutex()

    suspend fun handle(saved: SavedTv, pipe: TvPipe, hello: TvPacket) {
        val owner = (profiles.capturePlaybackOpenOwner() as? AppResult.Success)?.value ?: return
        if (owner.profileId != saved.owner) return
        pipe.respond(hello, { packet -> status(saved, owner, packet) }) { command, checkpoint ->
            commands.withLock {
                execute(saved, owner, command, checkpoint)
            }
        }
    }

    private suspend fun status(saved: SavedTv, owner: PlaybackOpenOwner, packet: TvPacket): TvPacket? {
        if (!authorized(saved, owner)) return null
        val state = playback.system.existingPlayback()
        val id = state.bookId
        if (id == null ||
            state.isResumePlaceholder
        ) {
            return packet.copy(op = TvOp.Idle, book = "", position = 0, length = 0)
        }
        if (state.ownerProfileId != owner.profileId || library.observeBook(owner.profileId, id).first() == null) {
            return null
        }
        return state.report(packet, id)
    }

    private fun PlaybackUiState.report(packet: TvPacket, id: LibraryItemId) = packet.copy(
        op = if (playWhenReady && !hasFailed) TvOp.Playing else TvOp.Paused,
        book = id.value,
        position = position.inWholeMilliseconds,
        length = duration.inWholeMilliseconds,
    )

    private suspend fun authorized(saved: SavedTv, owner: PlaybackOpenOwner): Boolean =
        links.isCurrent(saved) && !lock.isActiveProfileLocked() && owner.isCurrent(profiles)

    private suspend fun execute(
        saved: SavedTv,
        owner: PlaybackOpenOwner,
        command: TvPacket,
        checkpoint: suspend () -> Duration,
    ): Boolean {
        val book = LibraryItemId(command.book)
        val source = TvBookHandoff.Source(owner, book)
        val allowed: suspend () -> Boolean = { links.isCurrent(saved) && handoff.allowed(source) }
        if (command.op == TvOp.Handoff) {
            return playback.system.receiveFromPhone(owner, book, allowed, checkpoint) is AppResult.Success
        }
        val action = when (command.op) {
            TvOp.Pause -> ExistingPlaybackAction.Pause

            TvOp.Play -> ExistingPlaybackAction.Play

            TvOp.Stop -> ExistingPlaybackAction.Stop

            TvOp.Back -> ExistingPlaybackAction.Skip(-SKIP)

            TvOp.Forward -> ExistingPlaybackAction.Skip(SKIP)

            TvOp.Check, TvOp.Begin, TvOp.Idle, TvOp.Playing, TvOp.Paused,
            TvOp.Handoff, TvOp.Ready, TvOp.Position, TvOp.Rejected,
            -> return false
        }
        return playback.system.controlExistingBook(owner, book, action, stillAuthorized = allowed)
    }

    private companion object {
        val SKIP = 30.seconds
    }
}
