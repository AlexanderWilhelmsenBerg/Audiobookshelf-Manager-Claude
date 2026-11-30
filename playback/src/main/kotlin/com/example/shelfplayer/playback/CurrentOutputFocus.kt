package com.example.shelfplayer.playback

import android.media.AudioManager
import android.os.Handler

/** Audio focus is anonymous. The caller supplies a fresh, public observation for each decision. */
internal enum class CompetingOutput { NoneVisible, Same, Different, Unknown, Call }

internal class CurrentOutputFocus(
    private val handler: Handler,
    private val competition: () -> CompetingOutput,
    private val protectedTransition: () -> Boolean,
    private val observePlayers: (() -> Unit) -> (() -> Unit)?,
    private val record: (String, CompetingOutput) -> Unit,
    private val pause: () -> Unit,
) {
    private var loss: Any? = null
    private var stopObserving: (() -> Unit)? = null
    private var deadline: Runnable? = null
    private var kept = false

    fun changed(change: Int) {
        clear()
        if (change >= AudioManager.AUDIOFOCUS_NONE) return
        val token = Any()
        loss = token
        val detach = observePlayers { if (loss === token) evaluate(settled = false) }
        if (loss !== token) {
            detach?.invoke()
            return
        }
        stopObserving = detach
        evaluate(settled = false)
        if (loss !== token || kept) return
        // A focus callback can precede either the new player's start or the first route edge.
        deadline = Runnable { if (loss === token) evaluate(settled = true) }
            .also { handler.postDelayed(it, SETTLE_MS) }
    }

    private fun evaluate(settled: Boolean) {
        val other = competition()
        when (other) {
            CompetingOutput.Call, CompetingOutput.Same, CompetingOutput.Unknown -> yieldFocus(other)

            CompetingOutput.Different -> keep(other)

            CompetingOutput.NoneVisible -> when {
                kept -> Unit
                protectedTransition() -> keep(other)
                settled -> yieldFocus(other)
            }
        }
    }

    private fun keep(other: CompetingOutput) {
        if (stopObserving == null) return yieldFocus(CompetingOutput.Unknown)
        if (!kept) record("Keep", other)
        kept = true
        // A permanent loss can be the last callback from Android. Keep listening for real competing audio.
    }

    private fun yieldFocus(other: CompetingOutput) {
        record("Pause", other)
        clear()
        pause()
    }

    fun clear() {
        loss = null
        deadline?.let(handler::removeCallbacks)
        deadline = null
        stopObserving?.invoke()
        stopObserving = null
        kept = false
    }

    private companion object {
        const val SETTLE_MS = 350L
    }
}
