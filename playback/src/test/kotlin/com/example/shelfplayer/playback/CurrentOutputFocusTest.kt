package com.example.shelfplayer.playback

import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CurrentOutputFocusTest {
    private var other = CompetingOutput.NoneVisible
    private var transition = false
    private var callback: (() -> Unit)? = null
    private var pauses = 0
    private val decisions = mutableListOf<String>()
    private val focus = CurrentOutputFocus(
        Handler(Looper.getMainLooper()),
        { other },
        { transition },
        { listener ->
            callback = listener;
            { callback = null }
        },
        { action, reason -> decisions.add("$action:$reason") },
        { pauses++ },
    )

    @Test
    fun carHandshakeAloneContinuesAndLaterHeadsetVideoPausesEvenWithoutASecondFocusLoss() {
        transition = true
        focus.changed(AudioManager.AUDIOFOCUS_LOSS)
        settle()
        assertEquals(0, pauses)
        transition = false
        callback!!.invoke()
        assertEquals(0, pauses)
        other = CompetingOutput.Same
        callback!!.invoke()
        assertEquals(listOf("Keep:NoneVisible", "Pause:Same"), decisions)
        assertEquals(1, pauses)
    }

    @Test
    fun aSecondOutputMayPlayButCallOrOverlappingPlaybackWinsEvenDuringCarArrival() {
        transition = true
        other = CompetingOutput.Different
        focus.changed(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertEquals(0, pauses)
        other = CompetingOutput.Call
        callback!!.invoke()
        other = CompetingOutput.Same
        focus.changed(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(listOf("Keep:Different", "Pause:Call", "Pause:Same"), decisions)
    }

    @Test
    fun routeEdgeArrivingJustAfterTheFocusCallbackProtectsPlayingOutput() {
        focus.changed(AudioManager.AUDIOFOCUS_LOSS)
        transition = true
        settle()
        assertEquals(listOf("Keep:NoneVisible"), decisions)
        assertEquals(0, pauses)
        focus.clear()
    }

    @Test
    fun unclassifiedOrdinaryLossPausesAndASubsequentGainCannotResume() {
        focus.changed(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(0, pauses)
        settle()
        assertEquals(1, pauses)
        focus.changed(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(listOf("Pause:NoneVisible"), decisions)
        transition = true
        other = CompetingOutput.Unknown
        focus.changed(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(2, pauses)
    }

    @Test
    fun releaseAndGainInvalidatePendingTimersAndQueuedObserversFromAnOlderRequest() {
        focus.changed(AudioManager.AUDIOFOCUS_LOSS)
        val stale = callback!!
        focus.clear()
        focus.changed(AudioManager.AUDIOFOCUS_LOSS)
        val retired = callback!!
        focus.changed(AudioManager.AUDIOFOCUS_GAIN)
        other = CompetingOutput.Same
        stale()
        retired()
        settle()
        assertTrue(decisions.isEmpty())
    }

    @Test
    fun excludesOneBookAndComparesTheRemainingPublicAttributesWithThePlayingTrack() {
        fun attributes(content: Int) = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(content).build()
        val book = attributes(AudioAttributes.CONTENT_TYPE_SPEECH)
        val film = attributes(AudioAttributes.CONTENT_TYPE_MOVIE)
        fun compare(vararg players: AudioAttributes, predictions: Set<Int> = setOf(1)) =
            FocusOutputEvidence.compare(players.toList(), true, 1) { predictions }
        assertEquals(CompetingOutput.NoneVisible, compare(book))
        assertEquals(CompetingOutput.Same, compare(book, book))
        assertEquals(CompetingOutput.Same, compare(book, film, predictions = setOf(1, 2)))
        assertEquals(CompetingOutput.Different, compare(book, film, predictions = setOf(2)))
        assertEquals(CompetingOutput.Unknown, compare(book, film, predictions = emptySet()))
        assertEquals(CompetingOutput.Unknown, FocusOutputEvidence.compare(listOf(film), false, null) { setOf(1) })
    }

    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
}
