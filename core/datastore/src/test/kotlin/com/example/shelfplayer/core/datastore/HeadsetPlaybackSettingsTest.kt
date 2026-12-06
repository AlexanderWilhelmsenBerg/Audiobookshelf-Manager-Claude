package com.example.shelfplayer.core.datastore

import androidx.datastore.core.DataStore
import com.example.shelfplayer.core.common.log.LogEvent
import com.example.shelfplayer.core.common.log.Logger
import com.example.shelfplayer.core.model.playback.FocusBehaviour
import com.example.shelfplayer.core.model.playback.PlaybackEqualizer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** ROUTE-001 / SET-002 — stored defaults and opt-in survive upgrades and a fresh reader. */
class HeadsetPlaybackSettingsTest {
    @Test
    fun `older serialized preferences enable routing and leave Sony detection off`() = runTest {
        // Field 48 belonged to the retired keep_sound_in_headset flag; neither value is the new switch.
        for (retiredValue in byteArrayOf(0, 1)) {
            val older = AppSettings.parseFrom(byteArrayOf(0x80.toByte(), 0x03, retiredValue))
            val settings = source(MemoryStore(older)).playback.first()
            assertTrue(settings.headsetButtonRouting)
            assertTrue(settings.lockPlayingHeadset)
            assertEquals(FocusBehaviour.Pause, settings.focusBehaviour)
            assertFalse(settings.sonyTapDetection)
        }
    }

    @Test
    fun `explicit choices round trip without changing other preferences`() = runTest {
        val store = MemoryStore(AppSettings.newBuilder().setDynamicColor(true).build())
        val writer = source(store)
        writer.setHeadsetButtonRouting(false)
        writer.setSonyTapDetection(true)
        val restored = source(MemoryStore(AppSettings.parseFrom(writer.current().toByteArray())))
        assertFalse(restored.playback.first().headsetButtonRouting)
        assertTrue(restored.playback.first().sonyTapDetection)
        assertTrue(restored.current().dynamicColor)

        writer.setHeadsetButtonRouting(true)
        writer.setSonyTapDetection(false)
        assertTrue(writer.playback.first().headsetButtonRouting)
        assertFalse(writer.playback.first().sonyTapDetection)
        assertTrue(writer.current().dynamicColor)
    }

    @Test
    fun `headset lock and manual focus persist independently`() = runTest {
        val writer = source(MemoryStore(AppSettings.getDefaultInstance()))
        writer.setLockPlayingHeadset(false)
        writer.setFocusBehaviour(FocusBehaviour.Ignore)

        val restored = source(MemoryStore(AppSettings.parseFrom(writer.current().toByteArray())))
        val afterRestart = restored.playback.first()
        assertFalse(afterRestart.lockPlayingHeadset)
        assertTrue(afterRestart.headsetButtonRouting)
        assertEquals(FocusBehaviour.Ignore, afterRestart.focusBehaviour)
        restored.setLockPlayingHeadset(true)
        assertTrue(restored.playback.first().lockPlayingHeadset)
        assertEquals(FocusBehaviour.Ignore, restored.playback.first().focusBehaviour)
    }

    @Test
    fun `current output focus is a distinct persisted choice`() = runTest {
        val writer = source(MemoryStore(AppSettings.getDefaultInstance()))
        val focus = FocusBehaviour.valueOf("CurrentOutput")
        writer.setFocusBehaviour(focus)
        val restored = source(MemoryStore(AppSettings.parseFrom(writer.current().toByteArray())))
        assertEquals(focus, restored.playback.first().focusBehaviour)
        assertTrue(restored.playback.first().lockPlayingHeadset)
    }

    @Test
    fun `old settings stay flat and custom equalizer gains survive a new reader`() = runTest {
        val writer = source(MemoryStore(AppSettings.newBuilder().setDynamicColor(true).build()))
        assertEquals(PlaybackEqualizer.Original, writer.playback.first().equalizer)
        writer.setEqualizer(PlaybackEqualizer(bass = 4, presence = -2, treble = 50))

        val restored = source(MemoryStore(AppSettings.parseFrom(writer.current().toByteArray())))
        assertEquals(PlaybackEqualizer(bass = 4, presence = -2, treble = 6), restored.playback.first().equalizer)
        assertTrue(restored.current().dynamicColor)
        restored.setEqualizer(PlaybackEqualizer.Original)
        assertEquals(PlaybackEqualizer.Original, restored.playback.first().equalizer)
    }

    private fun source(store: DataStore<AppSettings>) = AppSettingsDataSource(
        dataStore = store,
        logger = object : Logger {
            override fun log(event: LogEvent) = Unit
        },
    )

    private class MemoryStore(initial: AppSettings) : DataStore<AppSettings> {
        private val state = MutableStateFlow(initial)
        override val data: Flow<AppSettings> = state

        override suspend fun updateData(transform: suspend (t: AppSettings) -> AppSettings): AppSettings =
            transform(state.value).also { state.value = it }
    }
}
