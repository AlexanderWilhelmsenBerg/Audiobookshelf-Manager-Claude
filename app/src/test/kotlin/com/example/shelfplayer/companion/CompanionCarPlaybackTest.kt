package com.example.shelfplayer.companion

import android.os.Binder
import android.os.IBinder
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CompanionCarPlaybackTest {
    @Test
    fun `play pause and grant revocation change the indicator and a different install cannot set it`() {
        val status = CompanionCarPlayback()
        val token = Binder()
        assertFalse(status.playing.value)
        status.update("old", "linked", token)
        assertFalse(status.playing.value)
        status.update("linked", "linked", token)
        assertTrue(status.playing.value)
        status.update("linked", "linked", null)
        assertFalse(status.playing.value)
        status.update("linked", "linked", token)
        status.clear()
        status.update("linked", null, token)
        assertFalse(status.playing.value)
    }

    @Test
    fun `only the current reporter dying clears playback`() {
        val status = CompanionCarPlayback()
        val first = Reporter()
        val second = Reporter()
        status.update("linked", "linked", first)
        status.update("linked", "linked", second)
        first.recipient.binderDied()
        assertTrue(status.playing.value)
        second.recipient.binderDied()
        assertFalse(status.playing.value)
    }

    private class Reporter : Binder() {
        lateinit var recipient: IBinder.DeathRecipient
        override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) {
            this.recipient = recipient
        }
    }
}
