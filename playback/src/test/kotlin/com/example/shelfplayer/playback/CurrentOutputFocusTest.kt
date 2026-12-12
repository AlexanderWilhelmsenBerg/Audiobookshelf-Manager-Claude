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
    private var output: FocusOutput? = FocusOutput(1, "headset")
    private var resumeCurrent = true
    private var abandoned = 0
    private val resumeRequests = mutableListOf<Boolean>()
    private val decisions = mutableListOf<String>()
    private val focus = CurrentOutputFocus(
        Handler(Looper.getMainLooper()),
        { output },
        { device ->
            if (device == 1) other else CompetingOutput.Unknown
        },
        { transition },
        { false },
        { listener ->
            callback = listener;
            { callback = null }
        },
        { action, reason -> decisions.add("$action:$reason") },
        { route ->
            pauses++
            // Android no longer reports an actual playing route after Pause.
            output = null
            route?.let {
                CurrentOutputFocus.Resume({ resumeCurrent }) { requestFocus ->
                    resumeRequests.add(requestFocus)
                }
            }
        },
        { abandoned++ },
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
        focus.clear()
        output = FocusOutput(1, "headset")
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
    fun permanentLossWithoutAVisiblePlayerAndTemporaryLossWithUnknownRouteStayPaused() {
        focus.changed(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(0, pauses)
        settle()
        assertEquals(1, pauses)
        focus.changed(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(listOf("Pause:NoneVisible"), decisions)
        transition = true
        other = CompetingOutput.Unknown
        output = FocusOutput(1, "headset")
        focus.changed(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        focus.changed(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(2, pauses)
        assertTrue(resumeRequests.isEmpty())
    }

    @Test
    fun garminPromptAppearsAfterBookWavePausesAndEndsBeforeAndroidReturnsFocus() {
        focus.changed(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        settle()
        assertEquals(listOf("Pause:NoneVisible"), decisions)
        other = CompetingOutput.Same
        callback?.invoke()
        other = CompetingOutput.NoneVisible
        callback?.invoke()
        settle()
        assertTrue(resumeRequests.isEmpty(), "A quiet output alone cannot resume a transient interruption")

        focus.changed(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(listOf(false), resumeRequests, "Resume once on the held request after the late prompt")
        focus.changed(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(listOf("Pause:NoneVisible", "ResumeRequested:NoneVisible"), decisions)
    }

    @Test
    fun focusGainDuringALatePromptWaitsForItsPlaybackToEnd() {
        focus.changed(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        settle()
        other = CompetingOutput.Same
        callback?.invoke()
        focus.changed(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue(resumeRequests.isEmpty())
        other = CompetingOutput.NoneVisible
        callback?.invoke()
        assertEquals(listOf(false), resumeRequests)
    }

    @Test
    fun latePromptCannotReacquireAfterAnUnconfirmedLossBecomesPermanent() {
        focus.changed(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        settle()
        focus.changed(AudioManager.AUDIOFOCUS_LOSS)
        settle()
        focus.changed(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(1, abandoned)
        assertTrue(resumeRequests.isEmpty())
    }

    @Test
    fun transientPromptWaitsForFocusReturnAndSilenceOnTheOriginalOutput() {
        other = CompetingOutput.Same
        focus.changed(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertEquals(1, pauses)
        other = CompetingOutput.NoneVisible
        callback!!.invoke()
        settle()
        assertTrue(resumeRequests.isEmpty())

        other = CompetingOutput.Same
        focus.changed(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue(resumeRequests.isEmpty())
        other = CompetingOutput.Different
        callback!!.invoke()
        assertEquals(listOf(false), resumeRequests)
        assertEquals(0, abandoned)
    }

    @Test
    fun permanentLossAfterDifferentOutputOnlyReacquiresAfterConfirmedCompetitionEnds() {
        other = CompetingOutput.Different
        focus.changed(AudioManager.AUDIOFOCUS_LOSS)
        settle()
        assertEquals(0, pauses)

        other = CompetingOutput.Same
        callback!!.invoke()
        assertEquals(1, pauses)
        other = CompetingOutput.NoneVisible
        callback!!.invoke()
        other = CompetingOutput.Same
        callback!!.invoke()
        settle()
        assertTrue(resumeRequests.isEmpty())

        other = CompetingOutput.Different
        callback!!.invoke()
        settle()
        assertTrue(resumeRequests.isEmpty())

        other = CompetingOutput.NoneVisible
        callback!!.invoke()
        settle()
        assertEquals(listOf(true), resumeRequests)
    }

    @Test
    fun userPauseOrChangedOutputCancelsPendingResume() {
        other = CompetingOutput.Same
        focus.changed(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        val beforePause = callback!!
        focus.cancelResume()
        other = CompetingOutput.NoneVisible
        focus.changed(AudioManager.AUDIOFOCUS_GAIN)
        beforePause()
        settle()
        assertTrue(resumeRequests.isEmpty())
        assertEquals(1, abandoned)

        output = FocusOutput(1, "headset")
        other = CompetingOutput.Same
        focus.changed(AudioManager.AUDIOFOCUS_LOSS)
        resumeCurrent = false
        other = CompetingOutput.NoneVisible
        callback!!.invoke()
        settle()
        assertTrue(resumeRequests.isEmpty())
        assertEquals(2, abandoned)
    }

    @Test
    fun transientCallWaitsForCallEndAndFocusReturn() {
        other = CompetingOutput.Call
        focus.changed(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(1, pauses)
        focus.changed(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue(resumeRequests.isEmpty())
        other = CompetingOutput.NoneVisible
        callback!!.invoke()
        assertEquals(listOf(false), resumeRequests)
    }

    @Test
    fun callAfterPermanentLossResumesAlongsideAnotherOutputWithoutRequestingItsFocus() {
        other = CompetingOutput.Different
        focus.changed(AudioManager.AUDIOFOCUS_LOSS)
        other = CompetingOutput.Call
        callback?.invoke()
        assertEquals(1, pauses)
        settle()
        assertTrue(resumeRequests.isEmpty())

        other = CompetingOutput.NoneVisible
        callback?.invoke()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(800))
        assertTrue(resumeRequests.isEmpty(), "Give the other output time to resume before requesting focus")

        other = CompetingOutput.Different
        callback?.invoke()
        settle()
        assertEquals(listOf(false), resumeRequests)

        output = FocusOutput(1, "headset")
        callback?.invoke()
        settle()
        assertEquals(listOf(false), resumeRequests, "The call gets one resume")
        other = CompetingOutput.Call
        callback?.invoke()
        assertEquals(2, pauses, "Keep watching for calls while the other output owns focus")
    }

    @Test
    fun callEndWithoutGainAllowsOneFocusRequestAfterTheOriginalOutputClears() {
        other = CompetingOutput.Call
        focus.changed(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        other = CompetingOutput.NoneVisible
        callback?.invoke()
        other = CompetingOutput.Same
        callback?.invoke()
        settle()
        assertTrue(resumeRequests.isEmpty())

        other = CompetingOutput.NoneVisible
        val observed = callback!!
        observed()
        settle()
        observed()
        focus.changed(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(listOf(true), resumeRequests)
    }

    @Test
    fun callEndDoesNotResumeAfterListenerPauseOrLossOfTheOriginalOutput() {
        for (listenerPaused in listOf(true, false)) {
            output = FocusOutput(1, "headset")
            resumeCurrent = true
            other = CompetingOutput.Call
            focus.changed(AudioManager.AUDIOFOCUS_LOSS)
            other = CompetingOutput.NoneVisible
            callback?.invoke()
            if (listenerPaused) focus.cancelResume() else resumeCurrent = false
            settle()
            assertTrue(resumeRequests.isEmpty())
        }
        assertEquals(2, abandoned)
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
