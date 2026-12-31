package com.example.shelfplayer.playback

import androidx.annotation.OptIn
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.example.shelfplayer.core.model.playback.SkipIntervals
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Issue #91 — the Media3 boundary that makes every standard Play use one freshness decision.
 *
 * The service keeps the wrapped ExoPlayer for its own atomic operations. Only the player exposed through
 * MediaSession is this forwarding player, so app Play, notification/system controls, Bluetooth/headsets and
 * Android Auto all arrive through [handleSetPlayWhenReady].
 *
 * A server `/play` that was opened specifically for an immediate start already chose the authoritative
 * position. [consumeFreshStart] lets exactly that first Play pass through without asking the server the same
 * question again. Arm-only sessions never receive such a token, so their later Play enters [preparePlay].
 *
 * [handleSeek] also maps relative/transport seeks (Previous, Next, SeekBack, SeekForward) to the configured
 * skip interval (#197, see [RelativeSeekCommands]).
 *
 * Explicit movement invalidates before forwarding. That ordering is what stops a delayed REST answer from
 * undoing a seek, Stop, book replacement or Pause that happened after the Play request began.
 *
 * [onPlayWhenReadyRequest] exposes standard Play/Pause intent before delegate state changes. #36 uses that
 * boundary because a duplicate Pause while focus already has the player paused may produce no listener
 * callback, yet it is still newer listener intent and must cancel automatic continuity.
 */
@OptIn(UnstableApi::class)
internal class ResumeFreshnessPlayer(
    private val delegate: Player,
    private val preparePlay: (bypassFreshness: Boolean) -> ListenableFuture<*>,
    private val consumeFreshStart: () -> Boolean,
    private val invalidate: (ResumeInvalidation) -> Boolean,
    private val onPlayWhenReadyRequest: (Boolean) -> Boolean,
    private val skipIntervals: () -> SkipIntervals,
    private val prepareCurrentOutput: () -> ListenableFuture<*>,
    private val movementEffects: PlaybackMovementEffects,
    private val allowEffects: () -> Boolean = { true },
    private val onPositionWrite: (PlaybackPositionWrite, Long) -> Unit = { _, _ -> },
) : ForwardingSimpleBasePlayer(delegate) {

    /**
     * A guarded Play is asynchronous. SimpleBasePlayer's default placeholder optimistically publishes the
     * requested playWhenReady value while its future is pending, before freshness and output checks have
     * issued raw ExoPlayer Play. Keep that one field tied to the delegate's committed state; the delegate
     * remains the only playback-state owner.
     */
    override fun getPlaceholderState(suggestedPlaceholderState: SimpleBasePlayer.State): SimpleBasePlayer.State =
        suggestedPlaceholderState.buildUpon()
            .setPlayWhenReady(
                delegate.playWhenReady,
                suggestedPlaceholderState.playWhenReadyChangeReason,
            )
            .build()

    public override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> =
        movement(if (playWhenReady) PlaybackMovement.Play else PlaybackMovement.Pause) {
            // This is the controller intent boundary, not an observed ExoPlayer state transition. In particular,
            // a second Pause while focus has already made playWhenReady=false still reaches here, which lets #36
            // invalidate stale car-continuity evidence even though the delegate may emit no listener callback.
            if (!onPlayWhenReadyRequest(playWhenReady) || (!playWhenReady && !invalidate(ResumeInvalidation.Pause))) {
                return@movement Futures.immediateFuture(false)
            }
            if (!playWhenReady) {
                return@movement super.handleSetPlayWhenReady(false)
            }
            // An empty session still needs MediaSession's normal playback-resumption machinery. A duplicate Play
            // keeps its already-committed raw intent and does not consume a pending fresh-start token.
            if (delegate.mediaItemCount == 0) {
                return@movement super.handleSetPlayWhenReady(true)
            }
            val bypassFreshness = delegate.playWhenReady || consumeFreshStart()
            preparePlay(bypassFreshness)
        }

    public override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        if (!allowEffects()) return Futures.immediateVoidFuture()
        val target = relativeTarget(seekCommand)
        return guardedSeek(target ?: positionMs) {
            if (target == null) {
                super.handleSeek(mediaItemIndex, positionMs, seekCommand)
            } else {
                super.handleSeek(delegate.currentMediaItemIndex, target, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
            }
        }
    }

    internal val installedPositionMs: Long get() = movementEffects.positionMs()

    internal fun seekInstalled(positionMs: Long): Boolean {
        if (!delegate.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) return false
        var issued = false
        guardedSeek(positionMs) {
            delegate.seekTo(positionMs)
            issued = true
            Futures.immediateVoidFuture()
        }
        return issued
    }

    private inline fun guardedSeek(positionMs: Long, seek: () -> ListenableFuture<*>) =
        movement(PlaybackMovement.Seek) {
            if (!invalidate(ResumeInvalidation.Seek)) return@movement Futures.immediateFuture(false)
            onPositionWrite(PlaybackPositionWrite.SessionSeek, positionMs)
            seek()
        }

    internal fun setInstalledSpeed(speed: Float): Boolean {
        if (!allowEffects() || !delegate.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)) return false
        delegate.setPlaybackSpeed(speed)
        return true
    }

    /** #197 — a relative command becomes an absolute position in the single book window; null if not relative. */
    private fun relativeTarget(seekCommand: Int): Long? {
        if (delegate.mediaItemCount == 0) return null
        val delta = RelativeSeekCommands.deltaFor(seekCommand, skipIntervals()) ?: return null
        return (movementEffects.positionMs() + delta.inWholeMilliseconds).coerceAtLeast(0L)
    }

    public override fun handleSetMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<*> = replaceQueue(startPositionMs) {
        super.handleSetMediaItems(mediaItems, startIndex, startPositionMs)
    }

    // A pending controller command can hold the forwarding player's cached state on the
    // previous book. Only the service delegate can confirm a just-installed queue.
    internal val installedItem: MediaItem? get() = delegate.currentMediaItem

    internal fun installedPlayback(
        chapters: List<com.example.shelfplayer.core.model.library.Chapter>,
        positions: AudioOutputRouter.PositionAccess,
    ): PlaybackUiState = delegate.playbackUiState(chapters, positions.effectivePosition(delegate))

    /** No Binder round trip between accepting a local open and setting its single book window. */
    internal fun installBook(queue: MediaItems.Queue, play: Boolean, commit: () -> Unit) {
        if (!delegate.isCommandAvailable(Player.COMMAND_SET_MEDIA_ITEM)) return
        val command = if (play) PlaybackMovement.ReplaceCurrent else PlaybackMovement.Arm
        replaceQueue(queue.startPositionMs, command) {
            if (!play && delegate.playWhenReady) return@replaceQueue Futures.immediateFuture(false)
            commit()
            delegate.setMediaItem(queue.item, queue.startPositionMs)
            Futures.immediateVoidFuture()
        }
    }

    private inline fun replaceQueue(
        startPositionMs: Long,
        command: PlaybackMovement = PlaybackMovement.ReplaceCurrent,
        install: () -> ListenableFuture<*>,
    ) = movement(command) {
        if (!invalidate(ResumeInvalidation.MediaChanged)) return@movement Futures.immediateFuture(false)
        onPositionWrite(PlaybackPositionWrite.SessionQueue, startPositionMs)
        install()
    }

    public override fun handleAddMediaItems(index: Int, mediaItems: List<MediaItem>): ListenableFuture<*> {
        if (!allowEffects()) return Futures.immediateVoidFuture()
        val command = if (delegate.mediaItemCount == 0 && mediaItems.isNotEmpty()) {
            PlaybackMovement.ReplaceCurrent
        } else {
            PlaybackMovement.MediaChanged
        }
        return movement(command) {
            if (!invalidate(ResumeInvalidation.MediaChanged)) return@movement Futures.immediateFuture(false)
            super.handleAddMediaItems(index, mediaItems)
        }
    }

    public override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
        if (!allowEffects()) return Futures.immediateVoidFuture()
        return movement(queueMutation(fromIndex, toIndex)) {
            if (!invalidate(ResumeInvalidation.MediaChanged)) return@movement Futures.immediateFuture(false)
            super.handleRemoveMediaItems(fromIndex, toIndex)
        }
    }

    public override fun handleReplaceMediaItems(
        fromIndex: Int,
        toIndex: Int,
        mediaItems: List<MediaItem>,
    ): ListenableFuture<*> {
        if (!allowEffects()) return Futures.immediateVoidFuture()
        return movement(queueMutation(fromIndex, toIndex)) {
            if (!invalidate(ResumeInvalidation.MediaChanged)) return@movement Futures.immediateFuture(false)
            super.handleReplaceMediaItems(fromIndex, toIndex, mediaItems)
        }
    }

    internal val installedPlaying: Boolean get() = delegate.isPlaying
    internal val installedPlayIntent: Boolean get() = delegate.hasPlayIntent()

    /** Keep the usual guarded Play and Pause effects, without queuing a command against a later book. */
    internal fun transportInstalled(play: Boolean, current: () -> Boolean): Boolean {
        if (!current() || !allowEffects() || !delegate.isCommandAvailable(Player.COMMAND_PLAY_PAUSE)) return false
        if (play && (delegate.playerError != null || delegate.playbackState == Player.STATE_IDLE)) prepare()
        if (play && current() && delegate.playbackState == Player.STATE_ENDED) seekToDefaultPosition()
        if (!current()) return false
        if (play) play() else pause()
        return current()
    }

    public override fun handleStop(): ListenableFuture<*> = guardedStop { super.handleStop() }

    private inline fun guardedStop(stop: () -> ListenableFuture<*>) = movement(PlaybackMovement.Stop) {
        if (!invalidate(ResumeInvalidation.Stop)) return@movement Futures.immediateFuture(false)
        stop()
    }

    /** Stop can synchronously notify listeners. Never clear a replacement or undo a newer transport command. */
    internal fun stopInstalled(command: () -> Long, current: () -> Boolean): Boolean {
        if (!delegate.isCommandAvailable(Player.COMMAND_STOP) ||
            !delegate.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)
        ) {
            return false
        }
        var stoppedAt: Long? = null
        guardedStop {
            stoppedAt = command()
            super.handleStop()
        }
        if (stoppedAt != command() || !current()) return false
        if (delegate.mediaItemCount > 0) handleRemoveMediaItems(0, delegate.mediaItemCount)
        return delegate.mediaItemCount == 0
    }

    private fun queueMutation(fromIndex: Int, toIndex: Int): PlaybackMovement =
        if (delegate.currentMediaItemIndex in fromIndex until toIndex) {
            PlaybackMovement.ReplaceCurrent
        } else {
            PlaybackMovement.MediaChanged
        }

    /** Media3 also prepares/seeks before its fallback Play on a failed cold-resumption future. */
    public override fun handlePrepare(): ListenableFuture<*> {
        if (!allowEffects()) return Futures.immediateVoidFuture()
        return prepareCurrentOutput()
    }

    private inline fun movement(command: PlaybackMovement, effect: () -> ListenableFuture<*>): ListenableFuture<*> {
        if (!allowEffects()) return Futures.immediateVoidFuture()
        val finished = movementEffects.before(command) ?: return Futures.immediateFuture(false)
        return try {
            effect()
        } finally {
            finished()
        }
    }
}
