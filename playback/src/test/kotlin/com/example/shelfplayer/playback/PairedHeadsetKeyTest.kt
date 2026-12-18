package com.example.shelfplayer.playback

import android.view.KeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PairedHeadsetKeyTest {
    @Test
    fun `explicit Bluetooth commands affect only the headset player`() {
        assertEquals(HeadsetTransport.Play, pairedHeadsetKey(KeyEvent.KEYCODE_MEDIA_PLAY, true, false, true))
        assertEquals(HeadsetTransport.Pause, pairedHeadsetKey(KeyEvent.KEYCODE_MEDIA_PAUSE, true, false, true))
    }

    @Test
    fun `an anonymous toggle cannot pause the car or guess the headset player state`() {
        assertNull(pairedHeadsetKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, true, false, true))
        assertEquals(HeadsetTransport.Toggle, pairedHeadsetKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, false, true, true))
        assertNull(pairedHeadsetKey(KeyEvent.KEYCODE_MEDIA_PLAY, true, false, false))
        assertNull(pairedHeadsetKey(KeyEvent.KEYCODE_MEDIA_PAUSE, false, false, true))
    }
}
