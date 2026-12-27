package com.example.shelfplayer.playback

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import com.example.shelfplayer.core.common.log.LogCategory
import com.example.shelfplayer.core.common.log.LogField
import com.example.shelfplayer.core.common.log.Logger
import com.example.shelfplayer.core.common.log.info

/** A Play or an authorized resume may request focus. The policy receives callbacks for this request alone. */
internal class ManualPlaybackFocus(
    private val audio: AudioManager?,
    private val logger: Logger,
    private val changed: (Int) -> Unit = {},
    private val released: () -> Unit = {},
) {
    private var request: AudioFocusRequest? = null
    private var hasFocus = false
    private var generation = 0L

    fun play(explicit: Boolean): Boolean = if (explicit) requestFocus() else request != null

    fun playAlongsideCompanion(explicit: Boolean): Boolean = hasFocus || (explicit && requestFocus())

    fun requestFocus(): Boolean {
        val manager = audio ?: return false
        release()
        val expectedGeneration = generation
        val next = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener({ change ->
                if (generation == expectedGeneration && request != null) {
                    hasFocus = change == AudioManager.AUDIOFOCUS_GAIN
                    logger.info(
                        LogCategory.Playback,
                        "Manual audio focus changed",
                        LogField.Public("focusEvidence", "manual-android-callback"),
                        LogField.Public("androidFocusChange", change),
                    )
                    changed(change)
                }
            }, Handler(Looper.getMainLooper()))
            .build()
        request = next
        val result = manager.requestAudioFocus(next)
        if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            hasFocus = true
            return true
        }
        release()
        logger.info(LogCategory.Playback, "Manual audio focus request declined", LogField.Public("result", result))
        return false
    }

    fun release() {
        generation += 1
        hasFocus = false
        val retired = request ?: return
        request = null
        released()
        audio?.abandonAudioFocusRequest(retired)
    }
}
