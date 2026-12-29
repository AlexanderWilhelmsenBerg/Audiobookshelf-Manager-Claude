package com.example.shelfplayer.domain.playback

import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * PLAY-004 / PLAY-005. A delayed sync must carry the last movement time even if a paused
 * decoder jitters. A deliberate short seek counts. One instance belongs to one session.
 */
class PositionObservation(private var position: Duration, private var observedAt: Instant) {
    fun observe(current: Duration, now: Instant, seek: Boolean = false): Instant {
        val movement = (current - position).absoluteValue
        if (movement >= DRIFT_TOLERANCE || (seek && movement > Duration.ZERO)) {
            position = current
            observedAt = now
        }
        return observedAt
    }

    private companion object {
        val DRIFT_TOLERANCE = 1.seconds
    }
}
