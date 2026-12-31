package com.example.shelfplayer.playback

import kotlin.time.Duration

/** Transport operations that require a live, authorized audiobook. */
sealed interface ExistingPlaybackAction {
    data object Play : ExistingPlaybackAction
    data object Pause : ExistingPlaybackAction
    data object Stop : ExistingPlaybackAction
    data object Toggle : ExistingPlaybackAction
    data class Skip(val delta: Duration) : ExistingPlaybackAction
}
