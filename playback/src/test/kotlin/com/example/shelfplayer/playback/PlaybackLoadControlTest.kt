package com.example.shelfplayer.playback

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import com.example.shelfplayer.core.model.playback.BufferPreset
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackLoadControlTest {
    @Test
    fun `local files and content refill below fifteen seconds regardless of streaming preset`() {
        for (preset in BufferPreset.entries) {
            for (uri in listOf("file:///book", "content://test/book")) {
                val control = prepared(preset)
                assertFalse(control.shouldContinueLoading(params(uri, 15_000)), "$preset $uri")
                assertTrue(control.shouldContinueLoading(params(uri, 14_999)), "$preset $uri")
                assertFalse(control.shouldContinueLoading(params(uri, 50_000)), "$preset $uri")
                assertTrue(control.shouldStartPlayback(params(uri, 1_000)), "$preset $uri")
            }
        }
    }

    @Test
    fun `remote playback still follows each streaming preset`() {
        for (preset in BufferPreset.entries) {
            val control = prepared(preset)
            val uri = "https://example.invalid/book"
            val minimum = preset.minimumBuffer.inWholeMilliseconds
            assertFalse(control.shouldContinueLoading(params(uri, minimum)), preset.name)
            assertTrue(control.shouldContinueLoading(params(uri, minimum - 1)), preset.name)
            assertFalse(
                control.shouldContinueLoading(params(uri, preset.maximumBuffer.inWholeMilliseconds)),
                preset.name,
            )
        }
    }

    private fun prepared(preset: BufferPreset): DefaultLoadControl =
        loadControlFor(preset).also { it.onPrepared(PlayerId.UNSET) }

    private fun params(uri: String, bufferedMs: Long): LoadControl.Parameters {
        val timeline = SinglePeriodTimeline(C.TIME_UNSET, true, false, false, null, MediaItem.fromUri(uri))
        return LoadControl.Parameters(
            PlayerId.UNSET, timeline, MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0)),
            0, bufferedMs * 1_000, 1f, true, false, C.TIME_UNSET, C.TIME_UNSET,
        )
    }
}
