package com.example.shelfplayer.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import com.example.shelfplayer.core.common.log.Logger
import com.example.shelfplayer.core.model.playback.BufferPreset
import com.example.shelfplayer.core.model.playback.FocusBehaviour
import com.example.shelfplayer.core.model.playback.PlaybackEqualizer
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/**
 * Builds the player, so [PlaybackService] does not have to know how.
 *
 * A seam rather than construction inline: the audio attributes and the data source are the two
 * decisions in this module with a requirement attached to each, and this lets both be asserted without
 * starting a `Service`.
 */
@OptIn(UnstableApi::class)
interface PlayerFactory {
    /**
     * @param buffer PRODUCT_SPEC PLAY-006 — the preset in force when this player is built. A change takes
     *   effect on the next player, which is what "applied on the next player preparation" means: recreating a
     *   live player mid-book is the one thing product priority 1 forbids doing for a setting.
     */
    fun create(buffer: BufferPreset = BufferPreset.Default, focus: FocusBehaviour = FocusBehaviour.Default): ExoPlayer

    /** Update the current decoded-audio tone without replacing the player or its output. */
    fun setEqualizer(equalizer: PlaybackEqualizer)

    /** How the notification and lock screen load cover art. See [DefaultPlayerFactory]. */
    fun bitmapLoader(): BitmapLoader
}

/**
 * PRODUCT_SPEC PLAY-001 / PLAY-002 — the player, with the settings the requirements name.
 *
 * @param dataSourceFactory the app's **authenticated** HTTP stack. The server sends credential-free
 *   track URLs (PRODUCT_SPEC 14.5), so the `Authorization` header is what fetches them, and it comes
 *   from the same OkHttp client every other request uses — same connection pool, same host, same
 *   redacting log interceptor.
 */
@OptIn(UnstableApi::class)
internal class DefaultPlayerFactory @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:MediaDataSource private val dataSourceFactory: DataSource.Factory,
    private val artwork: BitmapLoader,
    private val logger: Logger,
    private val audioTrackRouteMonitor: AudioTrackRouteMonitor,
) : PlayerFactory {

    @Volatile
    private var equalizer = PlaybackEqualizer.Original

    override fun setEqualizer(equalizer: PlaybackEqualizer) {
        this.equalizer = equalizer
    }

    override fun create(buffer: BufferPreset, focus: FocusBehaviour): ExoPlayer {
        val probe = audioTrackRouteMonitor.driveFlush.Player()
        return ExoPlayer.Builder(context, renderers(probe))
            // ADR-0016 — a book is one timeline window, so its item becomes a concatenated source rather
            // than a playlist. Everything that is not one of our book items falls through to the default.
            .setMediaSourceFactory(BookMediaSourceFactory(dataSourceFactory, logger))
            .setLoadControl(loadControlFor(buffer))
            .setAudioAttributes(
                playbackAudioAttributes(focus, audioTrackRouteMonitor.headsetTrials.active.value),
                !focus.manual,
            )
            // Standard Media3 AudioTrack provider, observed in memory for route safety even without
            // diagnostic capture. Null fallback retains Media3's original output provider.
            .apply { audioTrackRouteMonitor.providerForPlayer(probe)?.let(::setAudioOutputProvider) }
            // PRODUCT_SPEC PLAY-002 — headphones out pauses, and audio never moves to the phone speaker.
            .setHandleAudioBecomingNoisy(true)
            // The stream keeps arriving with the screen off. `WAKE_MODE_NETWORK` also holds a WifiLock,
            // which is what stops a doze-happy device dropping the connection mid-chapter.
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
    }

    override fun bitmapLoader(): BitmapLoader = artwork

    private fun renderers(probe: DriveFlushProbe.Player): DefaultRenderersFactory =
        object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioOutputPlaybackParameters: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParameters)
                .setAudioProcessors(arrayOf(BookWaveEqualizer { equalizer }))
                .build()
                .let { audioTrackRouteMonitor.diagnosticSink(it, probe) }
        }
}

private const val LOCAL_REFILL_MS = 15_000

/** PLAY-006 — start refilling downloaded audio earlier without making the listener wait longer for Play. */
@OptIn(UnstableApi::class)
internal fun loadControlFor(buffer: BufferPreset): DefaultLoadControl {
    val builder = DefaultLoadControl.Builder().setBufferDurationsMsForLocalPlayback(
        LOCAL_REFILL_MS,
        DefaultLoadControl.DEFAULT_MAX_BUFFER_FOR_LOCAL_PLAYBACK_MS,
        DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_FOR_LOCAL_PLAYBACK_MS,
        DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_FOR_LOCAL_PLAYBACK_MS,
    )
    // The generic setter also overwrites the local thresholds. Automatic keeps the streaming defaults.
    if (buffer != BufferPreset.Automatic && buffer.isValid) {
        builder.setBufferDurationsMsForStreaming(
            buffer.minimumBuffer.inWholeMilliseconds.toInt(),
            buffer.maximumBuffer.inWholeMilliseconds.toInt(),
            buffer.bufferForPlayback.inWholeMilliseconds.toInt(),
            buffer.bufferForRebuffer.inWholeMilliseconds.toInt(),
        )
    }
    return builder.build()
}

/** Media3 uses the declared content type to decide whether to duck a duckable interruption. */
internal fun playbackAudioAttributes(
    focus: FocusBehaviour,
    test: HeadsetOutputCase = HeadsetOutputCase.Normal,
): AudioAttributes = AudioAttributes.Builder()
    .setUsage(C.USAGE_MEDIA)
    .setContentType(if (focus == FocusBehaviour.Duck) C.AUDIO_CONTENT_TYPE_MUSIC else C.AUDIO_CONTENT_TYPE_SPEECH)
    .apply { if (test.blockCapture) setAllowedCapturePolicy(C.ALLOW_CAPTURE_BY_NONE) }
    .build()
