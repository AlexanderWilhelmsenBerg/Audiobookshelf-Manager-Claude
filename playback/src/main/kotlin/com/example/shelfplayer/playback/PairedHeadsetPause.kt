package com.example.shelfplayer.playback

import androidx.media3.common.Player

/** A forwarded pause needs proof that the main player is actually audible on this headset. */
internal object PairedHeadsetPause {
    fun canPause(transport: String?, headset: String?, heard: String?, playing: Boolean): Boolean =
        playing && headset != null && headset == heard && (transport == "Pause" || transport == "Toggle")

    fun apply(player: Player, transport: String?, headset: String?, heard: String?): Boolean {
        if (!canPause(transport, headset, heard, player.isPlaying)) return false
        player.pause()
        return true
    }
}
