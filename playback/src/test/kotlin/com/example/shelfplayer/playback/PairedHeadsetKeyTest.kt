package com.example.shelfplayer.playback

import android.os.Bundle
import android.view.KeyEvent
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNull

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PairedHeadsetKeyTest {
    @Test
    fun `explicit Bluetooth commands affect only the headset player`() {
        val bluetooth = dispatcher("com.android.bluetooth")
        assertEquals(HeadsetTransport.Play, pairedHeadsetKey(bluetooth, down(KeyEvent.KEYCODE_MEDIA_PLAY)))
        assertEquals(HeadsetTransport.Pause, pairedHeadsetKey(bluetooth, down(KeyEvent.KEYCODE_MEDIA_PAUSE)))
    }

    @Test
    fun `anonymous toggles and track changes cannot be forwarded as headset playback`() {
        val bluetooth = dispatcher("com.android.bluetooth")
        assertNull(pairedHeadsetKey(dispatcher("unknown"), down(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)))
        assertEquals(HeadsetTransport.Toggle, pairedHeadsetKey(bluetooth, down(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)))
        assertNull(pairedHeadsetKey(bluetooth, down(KeyEvent.KEYCODE_MEDIA_NEXT)))
        assertNull(pairedHeadsetKey(bluetooth, down(KeyEvent.KEYCODE_MEDIA_PREVIOUS)))
    }

    private fun down(code: Int) = KeyEvent(KeyEvent.ACTION_DOWN, code)

    private fun dispatcher(name: String) =
        MediaSession.ControllerInfo.createTestOnlyControllerInfo(name, 0, 0, 1, 1, false, Bundle.EMPTY, true)
}
