package com.example.shelfplayer.playback

import androidx.media3.common.MediaItem
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.example.shelfplayer.domain.repository.PlaybackOpenOwner
import kotlin.time.Duration

/** PLAY-002 / PD-011. Only the settled position leaves the phone. A reply belongs to one paused source. */
class TvTransferCheckpoint internal constructor(
    val position: Duration,
    internal val owner: PlaybackOpenOwner,
    internal val claim: Any,
    internal val media: MediaController,
    private val token: SessionToken,
    private val item: MediaItem,
    private val authority: MutedPositionEffects.Context,
) {
    internal fun matches(
        current: MediaController?,
        session: SessionToken?,
        positions: AudioOutputRouter.PositionAccess,
    ): Boolean {
        if (current !== media || session != token || !media.isConnected) return false
        if (media.playWhenReady || !positions.isServicePaused() || media.currentMediaItem != item) return false
        return positions.handlers?.authority() == authority && positions.effectivePosition(media) == position
    }
}
