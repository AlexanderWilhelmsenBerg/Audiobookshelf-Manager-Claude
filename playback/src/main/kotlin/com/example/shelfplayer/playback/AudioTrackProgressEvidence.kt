package com.example.shelfplayer.playback

import androidx.media3.common.Player

/** Diagnostic snapshot only; never authorizes playback, routing, focus or progress writes. */
internal data class AudioTrackPlaybackSnapshot(
    val playWhenReady: Boolean,
    val state: Int,
    val suppression: Int,
    val muted: Boolean,
    val positionMs: Long,
    val bufferedMs: Long,
    val loading: Boolean,
    val generation: Long?,
    val selection: Long,
    val automaticTakeBack: Boolean? = null,
    val itemIndex: Int? = null,
    val speed: Float = 1f,
) {
    fun timingEvidence(): String = "playerState=$state playWhenReady=$playWhenReady " +
        "suppression=$suppression muted=$muted positionMs=$positionMs bufferedMs=$bufferedMs loading=$loading " +
        "itemIndex=${itemIndex ?: "unknown"} generation=${generation ?: "unknown"} selectionSequence=$selection"
}

/** Classifies successive positions that the output reported to Media3 while playback was requested. */
internal class AudioTrackProgressEvidence {
    enum class Kind(val captureWrites: Boolean = false) {
        Baseline,
        Advancing,
        PositionReset(captureWrites = true),
        NoOutputProgress(captureWrites = true),
        OutputClockLag(captureWrites = true),
    }

    data class Observation(
        val kind: Kind,
        val sample: AudioTrackTimingSample,
        val playback: AudioTrackPlaybackSnapshot,
        val stationaryMs: Long,
        val deltaUs: Long,
        val lagUs: Long = 0,
    ) {
        fun evidence(): String = "track-progress event=${kind.name} epoch=${sample.observerEpoch} " +
            "stationaryMs=$stationaryMs outputPositionUs=${sample.outputPositionUs.measured()} deltaUs=$deltaUs " +
            "lagUs=$lagUs monotonicNs=${sample.monotonicNs} " +
            "playerState=${playback.state} " +
            "playWhenReady=${playback.playWhenReady} suppression=${playback.suppression} muted=${playback.muted} " +
            "positionMs=${playback.positionMs} bufferedMs=${playback.bufferedMs} loading=${playback.loading} " +
            "generation=${playback.generation.measured()} selectionSequence=${playback.selection} " +
            "automaticTakeBack=${playback.automaticTakeBack.measured()} evidence=media3-output-clock"

        private fun Any?.measured(): String = this?.toString() ?: "unknown"
    }

    private data class Scope(
        val capture: Long,
        val epoch: Long,
        val generation: Long?,
        val selection: Long,
        val automaticTakeBack: Boolean?,
        val itemIndex: Int?,
        val speed: Float,
    )
    private var scope: Scope? = null
    private var positionUs: Long? = null
    private var advancedAt = 0L
    private var sampledAt = 0L
    private var slowForNs = 0L
    private var lagUs = 0L
    private var kind: Kind? = null

    @Synchronized
    fun observe(capture: Long, sample: AudioTrackTimingSample, playback: AudioTrackPlaybackSnapshot?): Observation? =
        when {
            playback == null -> reset()
            sample.outputPositionUs == null -> reset()
            !eligible(playback) -> reset()
            else -> update(capture, sample, playback)
        }

    private fun update(capture: Long, sample: AudioTrackTimingSample, state: AudioTrackPlaybackSnapshot): Observation? {
        val position = requireNotNull(sample.outputPositionUs)
        val next = Scope(
            capture,
            sample.observerEpoch,
            state.generation,
            state.selection,
            state.automaticTakeBack,
            state.itemIndex,
            state.speed,
        )
        if (needsBaseline(next, sample.monotonicNs)) return baseline(next, sample, state, Kind.Baseline)
        val delta = position - requireNotNull(positionUs)
        if (delta < 0) return baseline(next, sample, state, Kind.PositionReset, delta)
        return movement(sample, state, position)
    }

    private fun needsBaseline(next: Scope, now: Long): Boolean = scope != next || positionUs == null || now < sampledAt

    @Synchronized
    fun invalidate() {
        reset()
    }

    private fun reset(): Observation? {
        scope = null
        positionUs = null
        kind = null
        resetLag()
        return null
    }

    private fun baseline(
        next: Scope,
        sample: AudioTrackTimingSample,
        state: AudioTrackPlaybackSnapshot,
        observed: Kind,
        deltaUs: Long = 0,
    ): Observation {
        scope = next
        positionUs = sample.outputPositionUs
        advancedAt = sample.monotonicNs
        sampledAt = sample.monotonicNs
        resetLag()
        kind = observed
        return Observation(observed, sample, state, 0, deltaUs)
    }

    private fun movement(
        sample: AudioTrackTimingSample,
        state: AudioTrackPlaybackSnapshot,
        position: Long,
    ): Observation? {
        val delta = position - requireNotNull(positionUs)
        val stationary = sample.monotonicNs - advancedAt
        val lagging = detectLag(sample.monotonicNs - sampledAt, delta, state)
        sampledAt = sample.monotonicNs
        positionUs = position
        val observed = when {
            lagging -> Kind.OutputClockLag
            delta > 0 -> Kind.Advancing
            stationary >= STATIONARY_NS -> Kind.NoOutputProgress
            else -> return null
        }
        if (delta > 0) advancedAt = sample.monotonicNs
        if (kind == observed) return null
        kind = observed
        return Observation(observed, sample, state, if (delta > 0) 0 else stationary / NS_PER_MS, delta, lagUs)
    }

    private fun detectLag(elapsedNs: Long, deltaUs: Long, state: AudioTrackPlaybackSnapshot): Boolean {
        // AudioTrack may run at a different rate from media time at non-unit playback speeds.
        val playingAtNormalRate = state.speed == 1f && state.state == Player.STATE_READY
        if (!playingAtNormalRate || elapsedNs !in 1..STATIONARY_NS || deltaUs <= 0) {
            resetLag()
            return false
        }
        val elapsedUs = elapsedNs / NS_PER_US
        val shortfallUs = elapsedUs - deltaUs
        if (shortfallUs >= elapsedUs / SLOW_FRACTION_DENOMINATOR) {
            slowForNs += elapsedNs
            lagUs += shortfallUs
        } else {
            resetLag()
        }
        return slowForNs >= MIN_SLOW_NS && lagUs >= MIN_LAG_US
    }

    private fun resetLag() {
        slowForNs = 0
        lagUs = 0
    }

    private fun eligible(playback: AudioTrackPlaybackSnapshot): Boolean =
        playback.playWhenReady && !playback.muted && playback.suppression == Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
            playback.state in PLAYABLE_STATES

    private companion object {
        const val STATIONARY_NS = 2_000_000_000L
        const val MIN_SLOW_NS = 3_000_000_000L
        const val MIN_LAG_US = 400_000L
        const val SLOW_FRACTION_DENOMINATOR = 20
        const val NS_PER_US = 1_000L
        const val NS_PER_MS = 1_000_000L
        val PLAYABLE_STATES = setOf(Player.STATE_READY, Player.STATE_BUFFERING)
    }
}
