package com.example.shelfplayer.playback

import android.media.AudioManager
import android.os.Looper
import com.example.shelfplayer.core.model.playback.FocusBehaviour
import com.example.shelfplayer.core.model.playback.PlaybackSettings
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackServiceCurrentOutputFocusTest {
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
            val listener = ReflectionHelpers.callInstanceMethod<AudioManager.OnAudioFocusChangeListener>(
                request,
                "getOnAudioFocusChangeListener",
            )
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
}
