package com.example.shelfplayer.playback

/**
 * Companion still has to respond to calls while BookWave holds audio focus. The player thread
 * owns one observation for that entire period. A late Android callback or a queued resume from
 * an old observation must never affect a new one.
 */
internal class PairedCarFocus(
    private val inCall: () -> Boolean,
    private val pause: () -> (() -> Boolean)?,
    private val resume: (authorized: () -> Boolean) -> Unit,
) {
    private class Observation {
        lateinit var stop: () -> Unit
        var pending: (() -> Boolean)? = null
    }

    private var current: Observation? = null
    val active: Boolean get() = current != null

    fun begin(observe: (changed: () -> Unit) -> (() -> Unit)?, releaseFocus: () -> Unit): Boolean {
        if (active) return true
        val observation = Observation()
        observation.stop = observe { if (current === observation) checkCall() } ?: return false
        current = observation
        releaseFocus()
        return true
    }

    /** Check again immediately after granting the lease, in case a call began during registration. */
    fun checkCall() {
        val observation = current ?: return
        if (inCall()) {
            // Several Android callbacks can describe one call. Keep the original pause permission.
            pause()?.let { observation.pending = it }
        } else {
            val authorized = observation.pending ?: return
            observation.pending = null
            resume { current === observation && !inCall() && authorized() }
        }
    }

    fun close() {
        val observation = current ?: return
        current = null
        observation.stop()
    }
}
