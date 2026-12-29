package com.example.shelfplayer.playback

import androidx.media3.common.MediaItem
import com.example.shelfplayer.core.model.playback.PlaybackSpeed
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** A local control is valid only for this exact player and installation, including across a settings read. */
internal class InstalledBook(
    private val player: ResumeFreshnessPlayer,
    item: MediaItem,
    private val current: () -> Boolean,
) {
    val bookId = MediaItems.bookIdOf(item)
    val owner = MediaItems.ownerOf(item)
    val position: Duration get() = player.installedPositionMs.milliseconds

    fun seek(position: Duration): Boolean = current() && player.seekInstalled(position.inWholeMilliseconds)

    fun setSpeed(speed: PlaybackSpeed): Boolean = current() && player.setInstalledSpeed(speed.value)
}
