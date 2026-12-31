package com.example.shelfplayer.playback

import androidx.media3.common.Player
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AudioTrackProgressEvidenceTest {
    private val evidence = AudioTrackProgressEvidence()
    private val playing = AudioTrackPlaybackSnapshot(true, Player.STATE_READY, 0, false, 100, 5_000, false, 1, 0)

    @Test
    fun `healthy output clock movement records progress without repeating it`() {
        assertEquals(AudioTrackProgressEvidence.Kind.Baseline, observe(0, 100)?.kind)
        assertEquals(AudioTrackProgressEvidence.Kind.Advancing, observe(250, 200)?.kind)
        assertNull(observe(500, 300))
        assertNull(observe(2_000, 400))
    }

    @Test
    fun `ready and buffering oscillations retain a stationary output clock`() {
        observe(0, 100)
        assertNull(observe(750, 100, playing.copy(state = Player.STATE_BUFFERING)))
        assertNull(observe(1_500, 100))
        val stalled = observe(2_000, 100, playing.copy(state = Player.STATE_BUFFERING))
        assertEquals(AudioTrackProgressEvidence.Kind.NoOutputProgress, stalled?.kind)
        assertEquals(2_000L, stalled?.stationaryMs)
        assertNull(observe(3_000, 100))
        assertEquals(AudioTrackProgressEvidence.Kind.Advancing, observe(3_250, 120)?.kind)
    }

    @Test
    fun `listener pause suppression mute and idle do not report a stall`() {
        for (snapshot in listOf(
            playing.copy(playWhenReady = false),
            playing.copy(suppression = 1),
            playing.copy(muted = true),
            playing.copy(state = Player.STATE_IDLE),
            null,
        )) {
            observe(0, 100)
            assertNull(observe(5_000, 100, snapshot))
            assertEquals(AudioTrackProgressEvidence.Kind.Baseline, observe(6_000, 100)?.kind)
        }
    }

    @Test
    fun `new track generation selection capture or comparison mode starts fresh evidence`() {
        observe(0, 100)
        assertEquals(AudioTrackProgressEvidence.Kind.Baseline, observe(3_000, 0, epoch = 2)?.kind)
        assertEquals(AudioTrackProgressEvidence.Kind.Baseline, observe(6_000, 0, playing.copy(generation = 2))?.kind)
        assertEquals(AudioTrackProgressEvidence.Kind.Baseline, observe(9_000, 0, playing.copy(selection = 1))?.kind)
        assertEquals(AudioTrackProgressEvidence.Kind.Baseline, observe(12_000, 0, capture = 2)?.kind)
        assertEquals(
            AudioTrackProgressEvidence.Kind.Baseline,
            observe(15_000, 0, playing.copy(automaticTakeBack = false))?.kind,
        )
    }

    @Test
    fun `counter reset unknown counter and backwards time never become a giant delta`() {
        observe(1_000, 100)
        assertEquals(AudioTrackProgressEvidence.Kind.PositionReset, observe(2_000, 10)?.kind)
        assertNull(observe(3_000, null))
        assertEquals(AudioTrackProgressEvidence.Kind.Baseline, observe(4_000, 10)?.kind)
        assertEquals(AudioTrackProgressEvidence.Kind.Baseline, observe(500, 10)?.kind)
    }

    @Test
    fun `an advancing clock at ninety percent reports one gap until it recovers`() {
        observe(0, 0)
        assertEquals(AudioTrackProgressEvidence.Kind.Advancing, observe(1_000, 900_000)?.kind)
        assertNull(observe(2_000, 1_800_000))
        assertNull(observe(3_000, 2_700_000))
        val lag = observe(4_000, 3_600_000)
        assertEquals(AudioTrackProgressEvidence.Kind.OutputClockLag, lag?.kind)
        assertEquals(400_000L, lag?.lagUs)
        assertNull(observe(5_000, 4_500_000))
        assertEquals(AudioTrackProgressEvidence.Kind.Advancing, observe(6_000, 5_500_000)?.kind)
    }

    @Test
    fun `a gap between sampling bursts does not contribute to sustained lag`() {
        observe(0, 0)
        observe(1_000, 900_000)
        observe(2_000, 1_800_000)
        observe(3_000, 2_700_000)
        assertNull(observe(10_000, 9_000_000))
        assertNull(observe(11_000, 9_900_000))
    }

    @Test
    fun `nonunit speed does not report rate based lag`() {
        val slower = playing.copy(speed = 0.9f)
        observe(0, 0, slower)
        assertEquals(AudioTrackProgressEvidence.Kind.Advancing, observe(1_000, 900_000, slower)?.kind)
        for (second in 2..6) assertNull(observe(second * 1_000L, second * 900_000L, slower))
    }

    private fun observe(
        ms: Long,
        positionUs: Long?,
        snapshot: AudioTrackPlaybackSnapshot? = playing,
        epoch: Long = 1,
        capture: Long = 1,
    ) = evidence.observe(capture, AudioTrackTimingSample(epoch, ms * 1_000_000, positionUs), snapshot)
}
