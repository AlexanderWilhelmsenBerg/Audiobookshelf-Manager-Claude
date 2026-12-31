package com.example.shelfplayer.playback

import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import java.io.IOException

/** Associates the player's loading and transport decisions with the native track's reset timeline. */
@OptIn(UnstableApi::class)
internal class StartupTraceListener(
    private val trace: AudioOutputWriteTrace,
    private val isCurrentPlayer: () -> Boolean,
) : AnalyticsListener {
    override fun onLoadStarted(
        eventTime: AnalyticsListener.EventTime,
        loadEventInfo: LoadEventInfo,
        mediaLoadData: MediaLoadData,
        retryCount: Int,
    ) {
        trace.startupEvent("load-started") { "${loadFields(loadEventInfo, mediaLoadData)} retryCount=$retryCount" }
    }

    override fun onLoadCompleted(
        eventTime: AnalyticsListener.EventTime,
        loadEventInfo: LoadEventInfo,
        mediaLoadData: MediaLoadData,
    ) {
        load("load-completed", loadEventInfo, mediaLoadData)
    }

    override fun onLoadCanceled(
        eventTime: AnalyticsListener.EventTime,
        loadEventInfo: LoadEventInfo,
        mediaLoadData: MediaLoadData,
    ) {
        load("load-canceled", loadEventInfo, mediaLoadData)
    }

    override fun onLoadError(
        eventTime: AnalyticsListener.EventTime,
        loadEventInfo: LoadEventInfo,
        mediaLoadData: MediaLoadData,
        error: IOException,
        wasCanceled: Boolean,
    ) {
        trace.startupEvent("load-error") {
            val httpStatus = (error as? HttpDataSource.InvalidResponseCodeException)?.responseCode?.toString() ?: "none"
            val fields = loadFields(loadEventInfo, mediaLoadData)
            "$fields type=${error.javaClass.name} httpStatus=$httpStatus canceled=$wasCanceled"
        }
    }

    override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
        trace.startupEvent("playback-state") { "state=$state" }
    }

    override fun onPlayWhenReadyChanged(eventTime: AnalyticsListener.EventTime, playWhenReady: Boolean, reason: Int) {
        trace.startupEvent("transport") { "play=$playWhenReady reason=$reason" }
    }

    override fun onPositionDiscontinuity(
        eventTime: AnalyticsListener.EventTime,
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        trace.startupEvent("position-discontinuity") {
            "reason=$reason oldPositionMs=${oldPosition.positionMs} newPositionMs=${newPosition.positionMs}"
        }
    }

    override fun onPlayerError(eventTime: AnalyticsListener.EventTime, error: PlaybackException) {
        trace.startupEvent("player-error") { "code=${error.errorCodeName}" }
    }

    override fun onAudioSinkError(eventTime: AnalyticsListener.EventTime, audioSinkError: Exception) {
        trace.startupEvent("sink-error") { "type=${audioSinkError.javaClass.name}" }
    }

    override fun onAudioUnderrun(
        eventTime: AnalyticsListener.EventTime,
        bufferSize: Int,
        bufferSizeMs: Long,
        elapsedSinceLastFeedMs: Long,
    ) {
        if (isCurrentPlayer()) {
            trace.underrun(
                bufferSize,
                bufferSizeMs,
                elapsedSinceLastFeedMs,
                eventTime.realtimeMs,
                eventTime.currentPlaybackPositionMs,
                eventTime.totalBufferedDurationMs,
            )
        }
    }

    private fun load(event: String, info: LoadEventInfo, data: MediaLoadData) {
        trace.startupEvent(event) { loadFields(info, data) }
    }

    // Load IDs correlate starts/cancellations without serializing DataSpec, URI, headers or errors.
    private fun loadFields(info: LoadEventInfo, data: MediaLoadData): String =
        "task=${info.loadTaskId} dataType=${data.dataType} trackType=${data.trackType} " +
            "loadElapsedMs=${info.elapsedRealtimeMs} bytes=${info.bytesLoaded}"
}
