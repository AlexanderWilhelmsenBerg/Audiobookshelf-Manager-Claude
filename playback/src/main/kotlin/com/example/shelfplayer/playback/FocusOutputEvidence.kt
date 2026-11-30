package com.example.shelfplayer.playback

import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Build
import android.os.Handler
import androidx.annotation.RequiresApi

/** Android exposes anonymous players and predicts routes for attributes. No device IDs leave this comparison. */
internal class FocusOutputEvidence(
    private val audio: AudioManager?,
    private val handler: Handler,
    private val trackDevice: () -> Int?,
    private val ownPlayerActive: () -> Boolean,
) {
    fun read(): CompetingOutput {
        val manager = audio ?: return CompetingOutput.Unknown
        val mode = manager.mode
        if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION ||
            mode == AudioManager.MODE_RINGTONE
        ) {
            return CompetingOutput.Call
        }
        val players = runCatching { manager.activePlaybackConfigurations.map { it.audioAttributes } }.getOrNull()
            ?: return CompetingOutput.NoneVisible
        val device = trackDevice()
        return compare(players, ownPlayerActive() || device != null, device) { attributes ->
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                emptySet()
            } else {
                runCatching { manager.getAudioDevicesForAttributes(attributes).map { it.id }.toSet() }
                    .getOrDefault(emptySet())
            }
        }
    }

    fun observe(changed: () -> Unit): (() -> Unit)? {
        val manager = audio ?: return null
        val callback = object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) = changed()
        }
        if (runCatching { manager.registerAudioPlaybackCallback(callback, handler) }.isFailure) return null
        val stopMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) observeMode(manager, changed) else null
        return {
            stopMode?.invoke()
            manager.unregisterAudioPlaybackCallback(callback)
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun observeMode(manager: AudioManager, changed: () -> Unit): (() -> Unit)? {
        val listener = AudioManager.OnModeChangedListener { changed() }
        if (runCatching { manager.addOnModeChangedListener({ handler.post(it) }, listener) }.isFailure) return null
        return { manager.removeOnModeChangedListener(listener) }
    }

    internal companion object {
        fun compare(
            players: List<AudioAttributes>,
            ownPlaying: Boolean,
            device: Int?,
            predicted: (AudioAttributes) -> Set<Int>,
        ): CompetingOutput {
            var excludeBook = ownPlaying
            val others = players.filter { attributes ->
                val book = excludeBook && attributes.usage == AudioAttributes.USAGE_MEDIA &&
                    attributes.contentType == AudioAttributes.CONTENT_TYPE_SPEECH
                if (book) excludeBook = false
                !book
            }
            if (others.isEmpty()) return CompetingOutput.NoneVisible
            if (device == null) return CompetingOutput.Unknown
            val outputs = others.map(predicted)
            return when {
                outputs.any { device in it } -> CompetingOutput.Same
                outputs.any { it.isEmpty() } -> CompetingOutput.Unknown
                else -> CompetingOutput.Different
            }
        }
    }
}
