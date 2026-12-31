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

    fun play(): Boolean = player.transportInstalled(play = true, current)

    fun pause(): Boolean = player.transportInstalled(play = false, current)

    fun toggle(): Boolean = if (player.installedPlayIntent) pause() else play()

    /** Phone UI displays actual playback. Named remote toggle follows Play intent even during buffering. */
    fun toggleAudible(): Boolean = if (player.installedPlaying) pause() else play()

    fun stop(command: () -> Long): Boolean = current() && player.stopInstalled(command, current)

    fun seek(position: Duration): Boolean = current() && player.seekInstalled(position.inWholeMilliseconds)

    fun setSpeed(speed: PlaybackSpeed): Boolean = current() && player.setInstalledSpeed(speed.value)
}
