package com.example.shelfplayer.playback

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Presentation timestamp from a specific native AudioTrack, expressed in the app's elapsed clock. */
internal data class HeadsetFrameTime(val epoch: Long, val frame: Long, val rate: Int, val at: Duration) {
    data class Mapped(val stamp: HeadsetFrameTime, val position: Duration, val speed: Float, val advancing: Boolean)

    fun map(now: Duration, book: Duration, speed: Float, previous: Mapped?): Mapped? {
        val age = now - at
        if (!readable(age) || !speed.isFinite() || speed <= 0f) return null
        val seed = Mapped(this, (book - age * speed.toDouble()).coerceAtLeast(Duration.ZERO), speed, false)
        val prior = previous?.takeIf { it.stamp.epoch == epoch && it.stamp.rate == rate && it.speed == speed }
            ?: return seed
        if (frame == prior.stamp.frame) return prior
        val position = advanceFrom(prior)?.plus(prior.position)
        return if (position != null && (position - seed.position).absoluteValue <= MAX_CURSOR_DIFFERENCE) {
            Mapped(this, position, speed, true)
        } else {
            seed
        }
    }

    private fun readable(age: Duration): Boolean = age in Duration.ZERO..MAX_TIMESTAMP_AGE && frame >= 0 && rate > 0

    private fun advanceFrom(prior: Mapped): Duration? {
        val interval = at - prior.stamp.at
        if (frame < prior.stamp.frame || interval <= Duration.ZERO || interval > MAX_PAIR_INTERVAL) return null
        val framesTime = ((frame - prior.stamp.frame).toDouble() / rate).seconds
        val mediaTime = interval * prior.speed.toDouble()
        // Media3 can apply speed in software or on the track. Reject stalls, resets and implausible jumps.
        val softwareError = (framesTime - interval).absoluteValue
        val hardwareError = (framesTime - mediaTime).absoluteValue
        if (minOf(softwareError, hardwareError) > FRAME_TOLERANCE) return null
        return if (softwareError <= hardwareError) framesTime * prior.speed.toDouble() else framesTime
    }

    private companion object {
        val MAX_TIMESTAMP_AGE = 250.milliseconds
        val MAX_CURSOR_DIFFERENCE = 250.milliseconds
        val MAX_PAIR_INTERVAL = 750.milliseconds
        val FRAME_TOLERANCE = 30.milliseconds
    }
}
