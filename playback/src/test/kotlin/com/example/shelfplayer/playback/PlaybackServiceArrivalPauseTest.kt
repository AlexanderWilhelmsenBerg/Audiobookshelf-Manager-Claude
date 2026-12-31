package com.example.shelfplayer.playback

import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** PLAY-002 / #392. A second Pause can arrive without another raw player state change. */
@OptIn(ExperimentalCoroutinesApi::class)
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaybackServiceArrivalPauseTest {
    @Test
    fun `Pause after focus loss then Auto bind survives departure and headset return`() = runTest {
        checkListenerPause(focusFirst = true)
    }

    @Test
    fun `Pause after Auto bind then focus loss survives departure and headset return`() = runTest {
        checkListenerPause(focusFirst = false)
    }

    @Test
    fun `without listener Pause the same headset can resume once after either arrival order`() = runTest {
        for (focusFirst in listOf(true, false)) {
            PlaybackServiceCommandContinuityFixture(this, seedActualPlayback = true).use { f ->
                interruptDuringArrival(f, focusFirst)
                f.returnMeasuredHeadset()
                runCurrent()
                assertEquals(1, f.rawPlayCalls)
                f.observeAudibleServiceRoute()
                f.returnMeasuredHeadset()
                runCurrent()
                assertTrue(f.player.playWhenReady)
                assertEquals(1, f.rawPlayCalls)
            }
        }
    }

    private fun TestScope.checkListenerPause(focusFirst: Boolean) {
        PlaybackServiceCommandContinuityFixture(this, seedActualPlayback = true).use { f ->
            interruptDuringArrival(f, focusFirst)
            val checkpoint = assertNotNull(f.positionSnapshotPosition())
            val transitions = f.rawPlayTransitions
            val selection = f.explicitSelectionSequence()

            assertNull(f.forwarding.handleSetPlayWhenReady(false).get())
            assertNull(f.pendingEffectsTarget())
            f.projection(AndroidAutoProjectionMonitor.State.Projection, AndroidAutoProjectionMonitor.State.NotConnected)
            assertFalse(f.service.carLifecycle.sessionEstablished)
            f.returnMeasuredHeadset()
            f.advanceElapsedClock(1.seconds)
            advanceTimeBy(1_000)
            runCurrent()

            assertEquals(0, f.rawPlayCalls)
            assertEquals(transitions, f.rawPlayTransitions)
            assertFalse(f.player.playWhenReady)
            assertEquals(selection, f.explicitSelectionSequence())
            assertEquals(f.endpointId, f.service.audioOutputs.selectedId.value)
            assertEquals(checkpoint, f.positionSnapshotPosition())
        }
    }

    private fun TestScope.interruptDuringArrival(f: PlaybackServiceCommandContinuityFixture, focusFirst: Boolean) {
        f.installServiceContinuityCallbacks()
        f.startHealthyHeadsetWithoutCar()
        // The shared command fixture seeds a prior arrival. Cancelling that recovery clears its
        // claim, but only a departure retires the first-bind latch for the next car session.
        f.service.playbackField<CarContinuityRecoveryCoordinator>("carRecovery").carDeparture(
            at = f.service.clock.elapsed(),
            generation = f.service.routeOwnership.currentGeneration,
            sequence = f.explicitSelectionSequence(),
            physicalProjection = false,
        )
        if (focusFirst) f.interruptUnconfirmedPlayForFocusLoss()
        f.service.playbackCall("onCarControllerConnected", String::class.java, "com.google.android.projection.gearhead")
        if (!focusFirst) f.interruptUnconfirmedPlayForFocusLoss()
        val target = assertNotNull(f.pendingEffectsTarget(), "The first bind and focus loss must issue a claim")
        // The first provider snapshot confirms projection without creating a second arrival.
        f.projection(null, AndroidAutoProjectionMonitor.State.Projection)
        f.removeHeadsetFromInventory()
        runCurrent()
        assertTrue(f.service.carLifecycle.sessionEstablished)
        assertFalse(f.player.playWhenReady)
        assertEquals(0, f.rawPlayCalls)
        assertTrue(target === f.pendingEffectsTarget(), "The same claim must remain pending for the absent headset")
        assertEquals(CarArrivalResumeGate.Phase.Arrival, target.phase)
        assertEquals(f.endpointId, target.outputId)
    }

    private fun PlaybackServiceCommandContinuityFixture.projection(
        previous: AndroidAutoProjectionMonitor.State?,
        current: AndroidAutoProjectionMonitor.State,
    ) {
        service.playbackCall(
            "onCarProjectionUpdate",
            AndroidAutoProjectionMonitor.Update::class.java,
            AndroidAutoProjectionMonitor.Update(previous, current),
        )
    }
}
