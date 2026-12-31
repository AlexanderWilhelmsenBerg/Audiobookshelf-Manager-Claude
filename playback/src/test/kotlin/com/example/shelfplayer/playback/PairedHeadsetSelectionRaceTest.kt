package com.example.shelfplayer.playback

import android.media.AudioDeviceInfo
import android.os.Bundle
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import com.example.shelfplayer.core.model.playback.OutputDestination
import com.example.shelfplayer.domain.lock.ProfileLockGuard
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.locks.LockSupport
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** PLAY-002 / ROUTE-001. A delayed green headset action must respect a newer output choice. */
@OptIn(ExperimentalCoroutinesApi::class)
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class PairedHeadsetSelectionRaceTest {
    @Test
    fun `Car selected during profile check defeats an older headset start`() = runTest {
        replay(OutputDestination.Car)
    }

    @Test
    fun `Automatic selected during profile check defeats an older headset start`() = runTest {
        replay(OutputDestination.Automatic)
    }

    @Test
    fun `selecting the same headset again during profile check still retires the older start`() = runTest {
        replay(OutputDestination.Output)
    }

    @Test
    fun `unchanged intent selects the headset and reaches the paired focus request`() = runTest {
        replay(null)
    }

    @Test
    fun `dashboard connecting before the Companion observer runs receives the current play button`() = runTest {
        PlaybackServiceCommandContinuityFixture(this, AudioDeviceInfo.TYPE_WIRED_HEADSET).use { fixture ->
            fixture.configurePostConnectRace()
            fixture.returnHeadset()
            val service = fixture.service
            val pairing = FocusBoundary()
            pairing.attach(service)
            ReflectionHelpers.setField(service, "mBase", RuntimeEnvironment.getApplication())
            pairing.companionPlaying.value = false
            service.playbackCall("republishOutputButtons")
            pairing.companionPlaying.value = true
            fixture.fromController("com.google.android.projection.gearhead") { session, caller ->
                val connection = fixture.libraryCallback().onConnect(session, caller)
                val buttons = checkNotNull(connection.mediaButtonPreferences)
                val headset = buttons.single { it.sessionCommand?.customAction in HEADSET_ACTIONS }
                assertEquals(NotificationButtons.ACTION_PLAY_IN_HEADSET, headset.sessionCommand?.customAction)
                // The fixture reports a currently active headset, so Play must retain the route underline.
                assertEquals(R.drawable.ic_headset_output_play_active, headset.iconResId)
            }
        }
    }

    @Test
    fun `dashboard distinguishes Companion playback without a headset and clears the indicator on pause`() = runTest {
        PlaybackServiceCommandContinuityFixture(this, AudioDeviceInfo.TYPE_WIRED_HEADSET).use { fixture ->
            fixture.configurePostConnectRace()
            fixture.removeHeadsetFromInventory()
            val service = fixture.service
            val pairing = FocusBoundary()
            pairing.attach(service)
            ReflectionHelpers.setField(service, "mBase", RuntimeEnvironment.getApplication())
            fixture.fromController("com.google.android.projection.gearhead") { session, caller ->
                val connection = fixture.libraryCallback().onConnect(session, caller)
                val initial = checkNotNull(connection.mediaButtonPreferences)
                assertTrue(initial.none { it.sessionCommand?.customAction in HEADSET_ACTIONS })
                val detected = initial.single {
                    it.sessionCommand?.customAction in NotificationButtons.carOutputActions
                }
                fun carButton(playing: Boolean): CommandButton {
                    pairing.companionPlaying.value = playing
                    service.playbackCall("republishOutputButtons")
                    val buttons = service.playbackCall("outputCommandButtons") as List<*>
                    return buttons.filterIsInstance<CommandButton>().single()
                }
                val paused = carButton(false)
                assertNotEquals(paused.iconResId, detected.iconResId)
                assertNotEquals(paused.sessionCommand, detected.sessionCommand)
                assertTrue("Companion" in detected.displayName)
                assertFalse("Companion" in paused.displayName)
                assertEquals(detected.iconResId, carButton(true).iconResId)
                assertEquals(paused.iconResId, carButton(false).iconResId)
                assertEquals(0, fixture.rawPlayCalls)
            }
        }
    }

    @Test
    fun `cached dashboard headset command reaches paired focus when Companion is now playing`() = runTest {
        replay(null, cached = true)
    }

    @Test
    fun `cached dashboard headset command yields to a newer Car choice`() = runTest {
        replay(OutputDestination.Car, cached = true)
    }

    @Test
    fun `paused Companion keeps grey selection and a stale green command cannot start a book`() = runTest {
        PlaybackServiceCommandContinuityFixture(this, AudioDeviceInfo.TYPE_WIRED_HEADSET).use { fixture ->
            fixture.configurePostConnectRace()
            fixture.returnHeadset()
            val pairing = FocusBoundary()
            pairing.attach(fixture.service)
            pairing.companionPlaying.value = false
            runCurrent()
            fixture.fromController(RuntimeEnvironment.getApplication().packageName) { session, _ ->
                withConnectedController(session, notification = true) { caller ->
                    fun tap(action: String) {
                        val result = fixture.libraryCallback().onCustomCommand(
                            session,
                            caller,
                            SessionCommand(action, Bundle.EMPTY),
                            Bundle.EMPTY,
                        )
                        runCurrent()
                        assertTrue(result.isDone)
                        assertFalse(pairing.checking.isCompleted)
                        assertEquals(0, fixture.rawPlayCalls)
                    }
                    tap(NotificationButtons.ACTION_PLAY_IN_HEADSET)
                    tap(NotificationButtons.ACTION_CYCLE_HEADSET_OUTPUT)
                    assertEquals(fixture.endpointId, fixture.service.audioOutputs.selectedId.value)
                    fixture.removeHeadsetFromInventory()
                    pairing.companionPlaying.value = true
                    tap(NotificationButtons.ACTION_CYCLE_HEADSET_OUTPUT)
                    tap(NotificationButtons.ACTION_PLAY_IN_HEADSET)
                }
            }
        }
    }

    private fun TestScope.replay(choice: OutputDestination?, cached: Boolean = false) {
        PlaybackServiceCommandContinuityFixture(this, AudioDeviceInfo.TYPE_WIRED_HEADSET).use { fixture ->
            fixture.configurePostConnectRace()
            fixture.configureNoManualGuard()
            fixture.returnHeadset()
            val service = fixture.service
            val pairing = FocusBoundary()
            pairing.attach(service)
            if (choice == OutputDestination.Output) {
                assertTrue(service.audioOutputs.commands.select(fixture.endpointId, choice))
            }
            runCurrent()

            fixture.fromController(RuntimeEnvironment.getApplication().packageName) { session, _ ->
                withConnectedController(session, cached) { caller ->
                    val action = if (cached) {
                        assertTrue(session.isMediaNotificationController(caller))
                        NotificationButtons.ACTION_CYCLE_HEADSET_OUTPUT
                    } else {
                        NotificationButtons.ACTION_PLAY_IN_HEADSET
                    }
                    val request = fixture.libraryCallback().onCustomCommand(
                        session,
                        caller,
                        SessionCommand(action, Bundle.EMPTY),
                        Bundle.EMPTY,
                    )
                    runCurrent()
                    assertTrue(pairing.checking.isCompleted)
                    assertFalse(request.isDone)
                    if (choice != null) choose(fixture, choice)
                    runCurrent()
                    val selection = service.audioOutputs.explicitSelection.value
                    val generation = fixture.commandGeneration()
                    val preferences = fixture.headsetPreferenceRequests
                    val position = fixture.player.currentPosition
                    assertEquals(0, pairing.lookups)

                    pairing.unlocked.complete(Unit)
                    runCurrent()
                    assertTrue(request.isDone)
                    assertEquals(SessionError.ERROR_INVALID_STATE, request.get().resultCode)
                    if (choice == null) {
                        assertEquals(fixture.endpointId, service.audioOutputs.explicitSelection.value?.outputId)
                        assertEquals(1, pairing.lookups)
                    } else {
                        assertEquals(selection, service.audioOutputs.explicitSelection.value)
                        assertEquals(generation, fixture.commandGeneration())
                        assertEquals(preferences, fixture.headsetPreferenceRequests)
                        assertEquals(0, pairing.lookups)
                    }
                    assertEquals(0, fixture.rawPlayCalls)
                    assertFalse(fixture.player.playWhenReady)
                    assertEquals(position, fixture.player.currentPosition)
                }
            }
        }
    }

    private fun choose(fixture: PlaybackServiceCommandContinuityFixture, choice: OutputDestination) {
        val before = fixture.explicitSelectionSequence()
        val endpoint = fixture.endpointId.takeIf { choice == OutputDestination.Output }
        assertTrue(fixture.service.audioOutputs.commands.select(endpoint, choice))
        assertTrue(fixture.explicitSelectionSequence() > before)
        assertEquals(choice.name, fixture.explicitDestination()?.name)
    }

    // Stop at acquireHeadsetLease's peer lookup, before an external service connection is possible.
    private class FocusBoundary : PairedPlaybackIdentity {
        override val isCompanion = false
        override val companionPlaying = MutableStateFlow(true)
        val checking = CompletableDeferred<Unit>()
        val unlocked = CompletableDeferred<Unit>()
        var lookups = 0
            private set

        fun attach(service: PlaybackService) {
            service.pairedPlaybackIdentity = this
            service.peerSessionConnector = SessionConnector(
                RuntimeEnvironment.getApplication(),
                service.logger,
                LivePlaybackSession(),
            )
            service.lock = ProfileLockGuard {
                checking.complete(Unit)
                unlocked.await()
                false
            }
        }

        override fun peer(): PairedPlaybackPeer? {
            lookups++
            return null
        }
    }

    // The green action requires a connected local controller at both sides of the profile check.
    private fun withConnectedController(
        session: MediaSession,
        notification: Boolean,
        action: (MediaSession.ControllerInfo) -> Unit,
    ) {
        val hints = Bundle().apply { putBoolean(MediaController.KEY_MEDIA_NOTIFICATION_CONTROLLER_FLAG, notification) }
        val connection = MediaController.Builder(RuntimeEnvironment.getApplication(), session.token)
            .setConnectionHints(hints)
            .buildAsync()
        try {
            val looper = shadowOf(Looper.getMainLooper())
            var remaining = MAX_POLLS
            while (!connection.isDone && remaining-- > 0) {
                looper.idle()
                LockSupport.parkNanos(POLL_NANOS)
            }
            assertTrue(connection.isDone)
            assertTrue(connection.get().isConnected)
            action(session.connectedControllers.single())
        } finally {
            MediaController.releaseFuture(connection)
        }
    }

    private companion object {
        val HEADSET_ACTIONS = setOf(
            NotificationButtons.ACTION_CYCLE_HEADSET_OUTPUT,
            NotificationButtons.ACTION_PLAY_IN_HEADSET,
        )
        const val MAX_POLLS = 5_000
        const val POLL_NANOS = 1_000_000L
    }
}
