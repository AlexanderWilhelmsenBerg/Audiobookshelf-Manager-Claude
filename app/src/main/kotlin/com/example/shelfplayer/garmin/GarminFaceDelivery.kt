package com.example.shelfplayer.garmin

import com.example.shelfplayer.core.common.time.AppClock
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Sends a read-only display projection to the face's own Garmin app ID. */
internal class GarminFaceDelivery(private val clock: AppClock) {
    private val policy = GarminSnapshotSendPolicy()
    private var clearing = false
    private var clearAttempts = 0
    private var nextAttempt: Duration? = null
    private var lastMessageTime = 0L

    fun reset() {
        policy.reset()
        clearing = false
        clearAttempts = 0
        nextAttempt = null
    }

    fun update(snapshot: GarminPlaybackSnapshot?, send: (Map<String, Any>) -> Boolean, force: Boolean = false) {
        val progress = snapshot?.takeIf { it.durationMs != null || it.chapterDurationMs != null }
        val clear = progress == null
        val elapsed = clock.elapsed()
        if (clear != clearing || force) {
            reset()
            clearing = clear
        }
        if (nextAttempt?.let { elapsed < it } == true) return
        if (progress == null && clearAttempts >= MAX_CLEAR_ATTEMPTS) return
        if (progress != null && !policy.shouldSend(progress, elapsed)) return

        val queued = send(message(progress, nextTimestamp()))
        if (progress == null) {
            // The mobile SDK can queue delivery but cannot acknowledge a stored watch-side clear.
            clearAttempts++
            nextAttempt = elapsed + RETRY_INTERVAL
        } else if (queued) {
            policy.markSent(progress, elapsed)
            nextAttempt = null
        } else {
            nextAttempt = elapsed + RETRY_INTERVAL
        }
    }

    private fun nextTimestamp(): Long {
        val now = clock.now().toEpochMilli()
        // A lock and unlock can produce messages in the same wall-clock millisecond.
        val gap = lastMessageTime - now
        lastMessageTime = if (gap >= 0L && gap < 1.seconds.inWholeMilliseconds) lastMessageTime + 1L else now
        return lastMessageTime
    }

    private fun message(progress: GarminPlaybackSnapshot?, at: Long): Map<String, Any> = buildMap {
        put("v", 1)
        put("at", at)
        put("clear", progress == null)
        if (progress != null) {
            put("playing", progress.playing)
            progress.durationMs?.let { put("book", percentage(progress.positionMs, it)) }
            val chapterPosition = progress.chapterPositionMs
            val chapterDuration = progress.chapterDurationMs
            if (chapterPosition != null && chapterDuration != null) {
                put("chapter", percentage(chapterPosition, chapterDuration))
            }
        }
    }

    private fun percentage(position: Long, duration: Long): Int =
        (MAX_PERCENT.toDouble() * position / duration).roundToInt().coerceIn(0, MAX_PERCENT)

    private companion object {
        const val MAX_CLEAR_ATTEMPTS = 3
        const val MAX_PERCENT = 100
        val RETRY_INTERVAL = 5.seconds
    }
}
