package com.example.shelfplayer.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import androidx.glance.appwidget.updateAll
import com.example.shelfplayer.core.common.dispatcher.ApplicationScope
import com.example.shelfplayer.playback.PlaybackController
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
internal class WidgetUpdates @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:ApplicationScope private val scope: CoroutineScope,
    private val playback: PlaybackController,
    private val projection: WidgetPlaybackProjection,
) {
    private var updates: Job? = null

    fun startIfInstalled() {
        val receiver = ComponentName(context, BookWaveWidgetReceiver::class.java)
        if (AppWidgetManager.getInstance(context).getAppWidgetIds(receiver).isNotEmpty()) start()
    }

    fun start() {
        if (updates?.isActive == true) return
        updates = scope.launch {
            launch { playback.observeExistingSessions() }
            projection.state.collect { BookWaveWidget().updateAll(context) }
        }
    }

    fun stop() {
        updates?.cancel()
        updates = null
    }
}
