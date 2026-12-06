package com.example.shelfplayer.playback

import android.content.Context
import androidx.core.content.edit

/** A phone-wide route transfer requires an explicit experiment choice. */
object AutomaticHeadsetTakeBackSetting {
    private const val PREFERENCES = "system-route-comparison"
    private const val ENABLED = "automatic-headset-take-back"

    fun enabled(context: Context): Boolean =
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getBoolean(ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit { putBoolean(ENABLED, enabled) }
    }
}
