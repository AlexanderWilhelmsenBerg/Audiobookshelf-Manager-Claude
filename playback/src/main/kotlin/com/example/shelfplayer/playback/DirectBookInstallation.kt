package com.example.shelfplayer.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.example.shelfplayer.domain.repository.PlaybackOpenOwner

/**
 * A local controller command can return before Media3 runs the service's queue callback.
 * For a queue we opened ourselves, finish the service checks and install on the player
 * thread. The forwarding player first resolves any protected movement, then commits
 * the prepared session immediately before the raw transition can notify listeners.
 */
@OptIn(UnstableApi::class)
internal class DirectBookInstallation(
    private val player: ResumeFreshnessPlayer,
    private val queue: MediaItems.Queue,
    private val owner: PlaybackOpenOwner,
    private val policy: ControllerQueueResolution,
    private val live: () -> Boolean,
) {
    private val claim = policy.capture()

    suspend fun authorized(): Boolean = policy.permits(claim, owner) && live()

    fun canArm(): Boolean = player.installedItem?.let(MediaItems::isResumePlaceholder) != false

    fun install(play: Boolean, commit: () -> Unit) {
        if (!live() || !policy.isUnchanged(claim)) return
        player.installBook(queue, play, commit)
    }

    fun prepare(speed: Float, play: Boolean) {
        if (!live() || player.installedItem !== queue.item) return
        player.setPlaybackSpeed(speed)
        player.prepare()
        if (play) player.play()
    }
}
