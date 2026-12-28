package com.example.shelfplayer.playback

import android.content.Intent
import android.media.AudioDeviceInfo
import android.os.Bundle
import android.view.KeyEvent
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import com.example.shelfplayer.core.model.playback.PlaybackSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PairedHeadsetPauseTest {
    @Test
    fun `headset pause and single button toggles bypass the car only for a verified dispatcher`() {
        val bluetooth = controller("com.android.bluetooth")
        for ((code, command) in mapOf(
            KeyEvent.KEYCODE_MEDIA_PAUSE to HeadsetTransport.Pause,
            KeyEvent.KEYCODE_MEDIA_PLAY to HeadsetTransport.Play,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE to HeadsetTransport.Toggle,
            KeyEvent.KEYCODE_HEADSETHOOK to HeadsetTransport.Toggle,
        )) {
            val key = KeyEvent(KeyEvent.ACTION_DOWN, code)
            assertEquals(command, pairedHeadsetKey(bluetooth, key))
            assertEquals(command, pairedHeadsetKey(controller("com.google.android.googlequicksearchbox"), key))
            assertNull(pairedHeadsetKey(controller("com.google.android.projection.gearhead"), key))
            assertNull(pairedHeadsetKey(controller("com.android.bluetooth", verified = false), key))
        }
    }

    @Test
    fun `only the current paired installation can pause an audible headset`() {
        val peer = PairedPlaybackPeer("org.homebord.bookwave.companion", "fixture")
        val valid = controller(peer.packageName)
        assertTrue(PairedPlayback.acceptsPeer(valid, peer))
        assertFalse(PairedPlayback.acceptsPeer(valid, null))
        assertFalse(PairedPlayback.acceptsPeer(controller("other"), peer))
        assertFalse(PairedPlayback.acceptsPeer(controller(peer.packageName, verified = false), peer))
        assertFalse(PairedPlayback.acceptsPeer(controller(peer.packageName, installation = "revoked"), peer))

        assertTrue(PairedHeadsetPause.canPause("Pause", "headset", "headset", playing = true))
        assertTrue(PairedHeadsetPause.canPause("Toggle", "headset", "headset", playing = true))
        assertFalse(PairedHeadsetPause.canPause("Play", "headset", "headset", playing = true))
        assertFalse(PairedHeadsetPause.canPause("Toggle", "headset", "headset", playing = false))
        assertFalse(PairedHeadsetPause.canPause("Pause", "headset", "car", playing = true))
        assertFalse(PairedHeadsetPause.canPause("Pause", null, null, playing = true))
    }

    @Test
    fun `a forwarded pause stops only the player heard through the headset`() = runTest {
        PlaybackServiceCommandContinuityFixture(this).use { fixture ->
            fixture.player.playWhenReady = true
            fixture.reportedIsPlaying = true
            val player = fixture.player
            assertFalse(PairedHeadsetPause.apply(player, "Pause", "headset", "car"))
            assertTrue(player.playWhenReady)
            assertTrue(PairedHeadsetPause.apply(player, "Pause", "headset", "headset"))
            assertFalse(player.playWhenReady)
            fixture.reportedIsPlaying = false
            assertFalse(PairedHeadsetPause.apply(player, "Toggle", "headset", "headset"))
            assertFalse(player.playWhenReady)
        }
    }

    @Test
    fun `the service grants the linked installation a headset channel with no player or library controls`() = runTest {
        PlaybackServiceCommandContinuityFixture(this).use { fixture ->
            ReflectionHelpers.setField(fixture.service, "mBase", RuntimeEnvironment.getApplication())
            fixture.configurePostConnectRace()
            val peer = PairedPlaybackPeer("org.homebord.bookwave.companion", "fixture")
            fixture.service.pairedPlaybackIdentity = object : PairedPlaybackIdentity {
                override val isCompanion = false
                override fun peer() = peer
            }
            fixture.service.peerSessionConnector = SessionConnector(
                RuntimeEnvironment.getApplication(),
                fixture.service.logger,
                LivePlaybackSession(),
            )
            fixture.fromController(peer.packageName) { session, _ ->
                val result = fixture.libraryCallback().onConnect(session, controller(peer.packageName))
                val revoked = controller(peer.packageName, installation = "stale")
                assertFalse(fixture.libraryCallback().onConnect(session, revoked).isAccepted)
                assertTrue(result.isAccepted)
                assertTrue(result.availablePlayerCommands.size() == 0)
                assertTrue(result.availableSessionCommands.commands.size == 1)
                assertTrue(
                    result.availableSessionCommands.contains(
                        SessionCommand("bookwave.playback.paired_headset_transport.v1", Bundle.EMPTY),
                    ),
                )
            }
        }
    }

    @Test
    fun `Companion consumes the headset key before Media3 can pause the car but leaves dashboard pause alone`() =
        runTest {
            PlaybackServiceCommandContinuityFixture(this, AudioDeviceInfo.TYPE_WIRED_HEADSET).use { fixture ->
                configurePairedCar(fixture)
                val service = fixture.service
                runCurrent()
                val pause = Intent(Intent.ACTION_MEDIA_BUTTON)
                    .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
                fixture.fromController("com.android.bluetooth") { session, caller ->
                    assertTrue(fixture.libraryCallback().onMediaButtonEvent(session, caller, pause))
                    val play = Intent(Intent.ACTION_MEDIA_BUTTON)
                        .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
                    assertTrue(fixture.libraryCallback().onMediaButtonEvent(session, caller, play))
                }
                // Opening the main app can unbind the car UI while the projected car session keeps playing.
                service.carLifecycle.onControllerDisconnected()
                fixture.fromController("com.android.bluetooth") { session, caller ->
                    assertTrue(fixture.libraryCallback().onMediaButtonEvent(session, caller, pause))
                }
                fixture.fromController("com.google.android.projection.gearhead") { session, caller ->
                    assertFalse(fixture.libraryCallback().onMediaButtonEvent(session, caller, pause))
                }
            }
        }

    @Test
    fun `disabled headset routing leaves paired keys to the current Media3 session`() = runTest {
        PlaybackServiceCommandContinuityFixture(this, AudioDeviceInfo.TYPE_WIRED_HEADSET).use { fixture ->
            configurePairedCar(fixture)
            runCurrent()
            val settings = PlaybackSettings(headsetButtonRouting = false)
            fixture.service.setPlaybackField("currentPlayerSettings", settings)
            (fixture.service.playbackCall("getButtonRouting") as ServiceButtonRouting).settings(settings)
            fixture.fromController("com.android.bluetooth") { session, caller ->
                for (code in listOf(KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE)) {
                    val intent = Intent(Intent.ACTION_MEDIA_BUTTON)
                        .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, code))
                    assertFalse(fixture.libraryCallback().onMediaButtonEvent(session, caller, intent))
                }
            }
            assertEquals(OutputIntentOwner.Destination.Car, fixture.explicitDestination())
        }
    }

    @Test
    fun `ending a call cannot resume Companion after the main installation is unlinked`() = runTest {
        PlaybackServiceCommandContinuityFixture(this, AudioDeviceInfo.TYPE_WIRED_HEADSET).use { fixture ->
            val main = PairedPlaybackPeer("org.homebord.bookwave.debug", "fixture")
            var linked: PairedPlaybackPeer? = main
            configurePairedCar(fixture) { linked }
            runCurrent()
            val pairing = fixture.service.playbackCall("getPairedPlayback") as PairedPlayback
            pairing.authorizeCarLease(controller(main.packageName))
            val resume = interruptCar(fixture)
            assertTrue(resume())
            linked = null
            assertFalse(resume())
        }
    }

    @Test
    fun `a replacement main connection cannot inherit the old call resume`() = runTest {
        PlaybackServiceCommandContinuityFixture(this, AudioDeviceInfo.TYPE_WIRED_HEADSET).use { fixture ->
            configurePairedCar(fixture)
            runCurrent()
            val pairing = fixture.service.playbackCall("getPairedPlayback") as PairedPlayback
            val main = controller("org.homebord.bookwave.debug")
            pairing.authorizeCarLease(main)
            val resume = interruptCar(fixture)
            assertTrue(resume())
            pairing.retireCarLease(main)
            pairing.authorizeCarLease(controller(main.packageName))
            assertFalse(resume())
        }
    }

    private fun interruptCar(fixture: PlaybackServiceCommandContinuityFixture): () -> Boolean {
        fixture.player.playWhenReady = true
        fixture.service.playbackCall("pausePairedCarForCall", ExoPlayer::class.java, fixture.player)
        assertFalse(fixture.player.playWhenReady)
        return fixture.service.playbackField("pausedPairedCar")
    }

    @Test
    fun `Companion grants a linked main player only focus handoff and no general playback commands`() = runTest {
        PlaybackServiceCommandContinuityFixture(this).use { fixture ->
            fixture.configurePostConnectRace()
            val peer = PairedPlaybackPeer("org.homebord.bookwave.debug", "fixture")
            fixture.service.pairedPlaybackIdentity = object : PairedPlaybackIdentity {
                override val isCompanion = true
                override fun peer() = peer
            }
            fixture.service.peerSessionConnector = SessionConnector(
                RuntimeEnvironment.getApplication(),
                fixture.service.logger,
                LivePlaybackSession(),
            )
            fixture.fromController(peer.packageName) { session, _ ->
                val result = fixture.libraryCallback().onConnect(session, controller(peer.packageName))
                assertTrue(result.isAccepted)
                assertTrue(result.availablePlayerCommands.size() == 0)
                assertTrue(result.availableSessionCommands.commands.size == 1)
                assertTrue(
                    result.availableSessionCommands.contains(
                        SessionCommand("bookwave.playback.paired_share_focus.v1", Bundle.EMPTY),
                    ),
                )
            }
        }
    }

    @Test
    fun `dashboard headset action keeps the explicit endpoint instead of applying ordinary dashboard Play`() = runTest {
        PlaybackServiceCommandContinuityFixture(this, AudioDeviceInfo.TYPE_WIRED_HEADSET).use { fixture ->
            fixture.configurePostConnectRace()
            fixture.returnHeadset()
            fixture.selectCar()
            runCurrent()
            fixture.fromCarController {
                val selected = ReflectionHelpers.callInstanceMethod<Boolean>(
                    fixture.service,
                    "selectPairedHeadset",
                    ReflectionHelpers.ClassParameter.from(ExoPlayer::class.java, fixture.player),
                    ReflectionHelpers.ClassParameter.from(String::class.java, fixture.endpointId),
                )
                assertTrue(selected)
                assertEquals(OutputIntentOwner.Destination.Output, fixture.explicitDestination())
                assertEquals(fixture.endpointId, fixture.service.audioOutputs.selectedId.value)
                assertEquals(0, fixture.rawPlayCalls)
            }
        }
    }

    @Test
    fun `main session publishes play only for a live Companion with a recognizable headset`() = runTest {
        PlaybackServiceCommandContinuityFixture(this, AudioDeviceInfo.TYPE_WIRED_HEADSET).use { fixture ->
            val service = fixture.service
            val live = MutableStateFlow(false)
            service.pairedPlaybackIdentity = object : PairedPlaybackIdentity {
                override val isCompanion = false
                override val companionPlaying = live
                override fun peer() = PairedPlaybackPeer("org.homebord.bookwave.companion", "fixture")
            }
            service.peerSessionConnector = SessionConnector(
                RuntimeEnvironment.getApplication(),
                service.logger,
                LivePlaybackSession(),
            )
            fun action(): String {
                service.playbackCall("republishOutputButtons")
                return service.playbackField<OutputButtons>("outputButtons").headsetAction
            }
            fixture.returnHeadset()
            assertEquals(NotificationButtons.ACTION_CYCLE_HEADSET_OUTPUT, action())
            live.value = true
            assertEquals(NotificationButtons.ACTION_PLAY_IN_HEADSET, action())
            fixture.removeHeadsetFromInventory()
            assertEquals(NotificationButtons.ACTION_CYCLE_HEADSET_OUTPUT, action())
            fixture.returnHeadset()
            live.value = false
            assertEquals(NotificationButtons.ACTION_CYCLE_HEADSET_OUTPUT, action())
        }
    }

    private fun configurePairedCar(
        fixture: PlaybackServiceCommandContinuityFixture,
        currentPeer: () -> PairedPlaybackPeer? = { PairedPlaybackPeer("org.homebord.bookwave.debug", "fixture") },
    ) {
        fixture.configurePostConnectRace()
        val service = fixture.service
        service.pairedPlaybackIdentity = object : PairedPlaybackIdentity {
            override val isCompanion = true
            override fun peer() = currentPeer()
        }
        service.peerSessionConnector = SessionConnector(
            RuntimeEnvironment.getApplication(),
            service.logger,
            LivePlaybackSession(),
        )
        val projected = AndroidAutoProjectionMonitor.State.Projection
        service.carConnections.onConnected()
        service.carLifecycle.onProjectionReported(projected)
        service.carLifecycle.onProjectionBoundary(AndroidAutoProjectionMonitor.Update(null, projected))
        fixture.returnHeadset()
        fixture.selectCar()
    }

    private fun controller(pkg: String, verified: Boolean = true, installation: String = "fixture") =
        MediaSession.ControllerInfo.createTestOnlyControllerInfo(
            pkg,
            0,
            0,
            1,
            1,
            false,
            Bundle().apply { putString("bookwave.paired_installation", installation) },
            verified,
        )
}
