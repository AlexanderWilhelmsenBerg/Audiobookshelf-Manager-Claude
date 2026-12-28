package com.example.shelfplayer.playback

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Looper
import com.example.shelfplayer.core.model.playback.FocusBehaviour
import com.example.shelfplayer.core.model.playback.PlaybackSettings
import com.google.common.collect.ImmutableList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.AudioDeviceInfoBuilder
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [AudioTrackRouteQueryTest.QueryAudioTrack::class])
@OptIn(ExperimentalCoroutinesApi::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackServiceCurrentOutputFocusTest {
    @Test
    fun `a TV transfer during transient focus loss prevents phone resume even when the TV reply is lost`() = runTest {
        val service = Robolectric.buildService(PlaybackService::class.java).get()
        val f = PlaybackServiceCommandContinuityFixture(this, service = service)
        TvTransferCheckpointTest.Phone(this, f).use { phone ->
            f.configureNoManualGuard()
            f.installServiceContinuityCallbacks()
            f.returnMeasuredHeadset()
            service.setPlaybackField(
                "currentPlayerSettings",
                PlaybackSettings(focusBehaviour = FocusBehaviour.CurrentOutput),
            )
            val monitor = service.audioTrackRouteMonitor
            val track = Shadow.newInstanceOf(AudioTrack::class.java)
            val native = Shadow.extract<AudioTrackRouteQueryTest.QueryAudioTrack>(track).apply { route = f.device }
            monitor.setPlaybackField("active", track)
            service.audioOutputs.setPlaybackField("currentTrackRoutes", monitor::currentRouteIds)
            f.reportedIsPlaying = true

            assertTrue(service.governor.transport(true, f.player))
            assertTrue(f.commands.play(f.player, { true }))
            val audio = shadowOf(service.getSystemService(AudioManager::class.java))
            val request = audio.lastAudioFocusRequest.audioFocusRequest
            val listener = listener(request)
            val book = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            val prompt = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            audio.setAudioDevicesForAttributes(prompt, ImmutableList.of(f.device))
            audio.setActivePlaybackConfigurationsFor(listOf(book, prompt), false)

            listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
            native.trackPlayState = AudioTrack.PLAYSTATE_PAUSED
            assertFalse(f.player.playWhenReady)
            audio.setActivePlaybackConfigurationsFor(emptyList(), true)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
            assertFalse(f.player.playWhenReady)

            phone.flushSessionCommands()
            val playsBeforeTransfer = f.rawPlayCalls
            phone.release()
            phone.flushSessionCommands()
            listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            native.trackPlayState = AudioTrack.PLAYSTATE_PLAYING
            audio.setActivePlaybackConfigurationsFor(listOf(book), false)
            service.audioOutputs.onActualTrackRouteChanged()
            runCurrent()
            assertEquals(playsBeforeTransfer, f.rawPlayCalls)
            assertFalse(f.player.playWhenReady, "Focus gain must not resume the phone after a lost TV reply")
            assertFalse(f.isRouteMuted())
            assertEquals(12_000L, f.player.currentPosition)
        }
    }

    @Test
    fun explicitPlayRequestsFocusAndOrdinaryLossPausesUntilAnotherExplicitPlay() = runTest {
        val service = Robolectric.buildService(PlaybackService::class.java).get()
        PlaybackServiceCommandContinuityFixture(this, service = service).use { f ->
            f.configureNoManualGuard()
            f.installServiceContinuityCallbacks()
            service.setPlaybackField(
                "currentPlayerSettings",
                PlaybackSettings(focusBehaviour = FocusBehaviour.CurrentOutput),
            )
            assertTrue(service.governor.transport(true, f.player))
            assertTrue(f.commands.play(f.player, { true }))
            val audio = shadowOf(service.getSystemService(AudioManager::class.java))
            val request = audio.lastAudioFocusRequest.audioFocusRequest
            val listener = listener(request)
            listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
            assertFalse(f.player.playWhenReady)
            assertSame(request, audio.lastAbandonedAudioFocusRequest)
            listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            assertFalse(f.commands.play(f.player, { true }))
            assertEquals(1, f.rawPlayCalls)
            assertEquals(0, f.headsetPreferenceRequests)
            assertTrue(service.governor.transport(true, f.player))
            assertTrue(f.commands.play(f.player, { true }))
            assertTrue(service.governor.transport(false, f.player))
        }
    }

    @Test
    fun transientPromptReturnsToTheSameVerifiedOutputWithoutChangingPreference() =
        checkPromptResume(monitoredRouteReturns = true)

    @Test
    fun audioRemainsPausedIfTheOriginalOutputCannotBeVerified() = checkPromptResume(monitoredRouteReturns = false)

    @Test
    fun listenerPauseWhileInterruptedDefeatsLateFocusGainOnTheSameHeadset() =
        checkPromptResume(monitoredRouteReturns = true, pauseBeforeGain = true)

    @Test
    fun callEndRestoresTheVerifiedHeadsetWithoutTakingTheCarPlayersFocus() = runTest {
        val service = Robolectric.buildService(PlaybackService::class.java).get()
        PlaybackServiceCommandContinuityFixture(this, service = service).use { f ->
            f.configureNoManualGuard()
            f.installServiceContinuityCallbacks()
            f.returnMeasuredHeadset()
            service.setPlaybackField(
                "currentPlayerSettings",
                PlaybackSettings(focusBehaviour = FocusBehaviour.CurrentOutput),
            )
            val monitor = service.audioTrackRouteMonitor
            val track = Shadow.newInstanceOf(AudioTrack::class.java)
            val native = Shadow.extract<AudioTrackRouteQueryTest.QueryAudioTrack>(track).apply { route = f.device }
            monitor.setPlaybackField("active", track)
            service.audioOutputs.setPlaybackField("currentTrackRoutes", monitor::currentRouteIds)
            f.reportedIsPlaying = true
            assertTrue(service.governor.transport(true, f.player))
            assertTrue(f.commands.play(f.player, { true }))

            val manager = service.getSystemService(AudioManager::class.java)
            val audio = shadowOf(manager)
            val request = audio.lastAudioFocusRequest.audioFocusRequest
            val book = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            audio.setAudioDevicesForAttributes(book, ImmutableList.of(carOutput(f.device.id + 1)))
            audio.setActivePlaybackConfigurationsFor(listOf(book, book), false)
            listener(request).onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
            assertTrue(f.player.playWhenReady)

            manager.mode = AudioManager.MODE_IN_CALL
            audio.setActivePlaybackConfigurationsFor(listOf(book), true)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
            assertFalse(f.player.playWhenReady)
            native.trackPlayState = AudioTrack.PLAYSTATE_PAUSED

            manager.mode = AudioManager.MODE_NORMAL
            audio.setActivePlaybackConfigurationsFor(listOf(book), true)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_200))
            assertTrue(f.player.playWhenReady)
            assertTrue(f.isRouteMuted(), "Reconfirm the headset before restoring volume")
            assertSame(request, audio.lastAudioFocusRequest.audioFocusRequest)
            assertEquals(2, f.rawPlayCalls)

            f.reportedIsPlaying = false
            audio.setActivePlaybackConfigurationsFor(listOf(book), true)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(f.player.playWhenReady, "The car player is still separate while the headset is being verified")
            assertTrue(f.isRouteMuted())

            f.reportedIsPlaying = true
            native.trackPlayState = AudioTrack.PLAYSTATE_PLAYING
            audio.setActivePlaybackConfigurationsFor(listOf(book, book), false)
            service.audioOutputs.onActualTrackRouteChanged()
            runCurrent()
            assertTrue(f.player.playWhenReady)
            assertFalse(f.isRouteMuted())
            assertEquals(0, f.headsetPreferenceRequests)
        }
    }

    private fun carOutput(deviceId: Int): AudioDeviceInfo {
        val car = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_REMOTE_SUBMIX).build()
        } else {
            error("The car route fixture requires Android 12 or later")
        }
        val port = ReflectionHelpers.getField<Any>(car, "mPort")
        val handle = ReflectionHelpers.getField<Any>(port, "mHandle")
        ReflectionHelpers.setField(handle, "mId", deviceId)
        return car
    }

    private fun checkPromptResume(monitoredRouteReturns: Boolean, pauseBeforeGain: Boolean = false) = runTest {
        val service = Robolectric.buildService(PlaybackService::class.java).get()
        PlaybackServiceCommandContinuityFixture(this, service = service).use { f ->
            f.configureNoManualGuard()
            f.installServiceContinuityCallbacks()
            f.returnMeasuredHeadset()
            service.setPlaybackField(
                "currentPlayerSettings",
                PlaybackSettings(focusBehaviour = FocusBehaviour.CurrentOutput),
            )
            val monitor = service.audioTrackRouteMonitor
            val track = Shadow.newInstanceOf(AudioTrack::class.java)
            val native = Shadow.extract<AudioTrackRouteQueryTest.QueryAudioTrack>(track).apply { route = f.device }
            monitor.setPlaybackField("active", track)
            service.audioOutputs.setPlaybackField("currentTrackRoutes", monitor::currentRouteIds)
            f.reportedIsPlaying = true

            assertTrue(service.governor.transport(true, f.player))
            assertTrue(f.commands.play(f.player, { true }))
            val audio = shadowOf(service.getSystemService(AudioManager::class.java))
            val request = audio.lastAudioFocusRequest.audioFocusRequest
            val listener = listener(request)
            val book = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            val prompt = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            audio.setAudioDevicesForAttributes(prompt, ImmutableList.of(f.device))
            audio.setActivePlaybackConfigurationsFor(listOf(book, prompt), false)

            listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
            native.trackPlayState = AudioTrack.PLAYSTATE_PAUSED
            assertFalse(f.player.playWhenReady)
            audio.setActivePlaybackConfigurationsFor(emptyList(), true)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
            assertFalse(f.player.playWhenReady)

            if (pauseBeforeGain) {
                checkPausedAtGain(f, listener, native)
                return@use
            }
            listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            assertTrue(f.player.playWhenReady)
            assertTrue(f.isRouteMuted())
            assertSame(request, audio.lastAudioFocusRequest.audioFocusRequest)
            assertEquals(2, f.rawPlayCalls)
            assertEquals(0, f.headsetPreferenceRequests)

            native.trackPlayState = AudioTrack.PLAYSTATE_PLAYING
            if (!monitoredRouteReturns) native.route = null
            audio.setActivePlaybackConfigurationsFor(listOf(book), false)
            service.audioOutputs.onActualTrackRouteChanged()
            runCurrent()
            if (!monitoredRouteReturns) {
                advanceTimeBy(1_001)
                runCurrent()
            }
            assertEquals(monitoredRouteReturns, f.player.playWhenReady)
            assertFalse(f.isRouteMuted())
            assertEquals(12_000L, f.player.currentPosition)
        }
    }

    private fun TestScope.checkPausedAtGain(
        f: PlaybackServiceCommandContinuityFixture,
        listener: AudioManager.OnAudioFocusChangeListener,
        native: AudioTrackRouteQueryTest.QueryAudioTrack,
    ) {
        assertNull(f.forwarding.handleSetPlayWhenReady(false).get())
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        native.trackPlayState = AudioTrack.PLAYSTATE_PLAYING
        f.service.audioOutputs.onActualTrackRouteChanged()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        runCurrent()
        assertFalse(f.player.playWhenReady)
        assertEquals(1, f.rawPlayCalls, "Only the original explicit Play may reach the player")
        assertEquals(0, f.headsetPreferenceRequests)
        assertEquals(12_000L, f.player.currentPosition)
    }

    private fun listener(request: AudioFocusRequest): AudioManager.OnAudioFocusChangeListener =
        ReflectionHelpers.callInstanceMethod(request, "getOnAudioFocusChangeListener")
}
