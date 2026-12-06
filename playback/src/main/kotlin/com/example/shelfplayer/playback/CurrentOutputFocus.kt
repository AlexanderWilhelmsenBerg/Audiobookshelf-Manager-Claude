package com.example.shelfplayer.playback

import android.media.AudioManager
import android.os.Handler

/** Audio focus is anonymous. The caller supplies a fresh, public observation for each decision. */
internal enum class CompetingOutput { NoneVisible, Same, Different, Unknown, Call }

/** Native IDs are process-local evidence and are never included in diagnostics. */
internal data class FocusOutput(val deviceId: Int, val endpointId: String?)

internal class CurrentOutputFocus(
    private val handler: Handler,
    private val playingOutput: () -> FocusOutput?,
    private val competition: (Int?) -> CompetingOutput,
    private val protectedTransition: () -> Boolean,
    private val observePlayers: (() -> Unit) -> (() -> Unit)?,
    private val record: (String, CompetingOutput) -> Unit,
    private val pause: (FocusOutput?) -> Resume?,
    private val abandon: () -> Unit,
) {
    class Resume(val isCurrent: () -> Boolean, val play: (reacquireFocus: Boolean) -> Boolean)

    private class Waiting(val deviceId: Int, val mayReacquire: Boolean, val resume: Resume)

    private class Loss(var change: Int) {
        var kept = false
        var gained = false
        var waiting: Waiting? = null
    }

    private var loss: Loss? = null
    private var stopObserving: (() -> Unit)? = null
    private var deadline: Runnable? = null

    fun changed(change: Int) {
        val current = loss
        if (current?.waiting != null) return updateWaitingLoss(current, change)
        clear()
        if (change >= AudioManager.AUDIOFOCUS_NONE) return
        val interrupted = Loss(change)
        loss = interrupted
        val detach = observePlayers {
            if (loss === interrupted && stopObserving != null) evaluate(interrupted)
        }
        if (loss !== interrupted) {
            detach?.invoke()
            return
        }
        stopObserving = detach
        evaluate(interrupted)
        // A focus callback can precede either the new player's start or the first route edge.
        if (loss === interrupted && !interrupted.kept && interrupted.waiting == null) schedule(interrupted)
    }

    private fun updateWaitingLoss(current: Loss, change: Int) {
        when {
            change == AudioManager.AUDIOFOCUS_GAIN -> current.gained = true

            change == AudioManager.AUDIOFOCUS_LOSS && current.waiting?.mayReacquire != true -> return cancelResume()

            change < AudioManager.AUDIOFOCUS_NONE -> {
                current.change = change
                current.gained = false
                cancelDeadline()
            }

            else -> return cancelResume()
        }
        evaluate(current)
    }

    private fun evaluate(current: Loss, settled: Boolean = false) {
        val waiting = current.waiting
        if (waiting != null) return evaluateResume(current, waiting, settled)
        val output = playingOutput()
        val other = competition(output?.deviceId)
        when (other) {
            CompetingOutput.Call, CompetingOutput.Same, CompetingOutput.Unknown -> yieldFocus(current, other, output)

            CompetingOutput.Different -> keep(current, other)

            CompetingOutput.NoneVisible -> when {
                current.kept -> Unit
                protectedTransition() -> keep(current, other)
                settled -> yieldFocus(current, other, output)
            }
        }
    }

    private fun keep(current: Loss, other: CompetingOutput) {
        if (!current.kept) record("Keep", other)
        current.kept = true
        cancelDeadline()
        // A permanent loss can be the last callback from Android. Keep listening for real competing audio.
    }

    private fun yieldFocus(current: Loss, other: CompetingOutput, output: FocusOutput?) {
        cancelDeadline()
        val sameOutput = other == CompetingOutput.Same
        val temporary = current.change != AudioManager.AUDIOFOCUS_LOSS
        val canResume = if (temporary) {
            // PLAY-002: a spoken prompt can become visible after the book has already yielded.
            sameOutput || other == CompetingOutput.Call || other == CompetingOutput.NoneVisible
        } else {
            sameOutput && stopObserving != null
        }
        record("Pause", other)
        val resume = pause(output.takeIf { canResume })
        if (loss !== current) return
        if (resume == null || output == null) {
            clear()
        } else {
            current.waiting = Waiting(output.deviceId, sameOutput, resume)
            evaluate(current)
        }
    }

    private fun evaluateResume(current: Loss, waiting: Waiting, settled: Boolean) {
        if (!waiting.resume.isCurrent()) return cancelResume()
        val other = competition(waiting.deviceId)
        val reacquire = !current.gained
        val ready = if (reacquire) {
            waiting.mayReacquire && current.change == AudioManager.AUDIOFOCUS_LOSS &&
                stopObserving != null && other == CompetingOutput.NoneVisible
        } else {
            other == CompetingOutput.NoneVisible || other == CompetingOutput.Different
        }
        when {
            !ready -> cancelDeadline()

            !reacquire || settled -> {
                clear()
                val started = waiting.resume.play(reacquire)
                record(if (started) "ResumeRequested" else "ResumeRefused", other)
            }

            deadline == null -> schedule(current)
        }
    }

    private fun schedule(current: Loss) {
        deadline = Runnable {
            deadline = null
            if (loss === current) evaluate(current, settled = true)
        }.also { handler.postDelayed(it, SETTLE_MS) }
    }

    fun checkResume() {
        loss?.takeIf { it.waiting != null }?.let { evaluate(it) }
    }

    fun cancelResume() {
        if (loss?.waiting == null) return
        clear()
        abandon()
    }

    fun clear() {
        loss = null
        cancelDeadline()
        stopObserving?.invoke()
        stopObserving = null
    }

    private fun cancelDeadline() {
        deadline?.let(handler::removeCallbacks)
        deadline = null
    }

    private companion object {
        const val SETTLE_MS = 350L
    }
}
