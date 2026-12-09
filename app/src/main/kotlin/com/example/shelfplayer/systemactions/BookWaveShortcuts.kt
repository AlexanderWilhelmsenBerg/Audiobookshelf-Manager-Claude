package com.example.shelfplayer.systemactions

import android.content.ComponentName
import android.content.Context
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.example.shelfplayer.R
import com.example.shelfplayer.launcher.LauncherIcon
import com.example.shelfplayer.launcher.LauncherIcons
import com.example.shelfplayer.systemactions.BookWaveAction.Command
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
internal class BookWaveShortcuts @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val launcherIcons: LauncherIcons,
) {
    private var publishedFor: LauncherIcon? = null

    fun publish() {
        val launcher = launcherIcons.current()
        if (publishedFor == launcher) return
        val activity = ComponentName(context.packageName, launcher.component)
        val shortcuts = listOf(
            Command.ContinueListening to R.string.system_actions_continue,
            Command.OpenPlayer to R.string.system_actions_player,
            Command.OpenSearch to R.string.system_actions_search,
            Command.OpenDownloads to R.string.system_actions_downloads,
        ).take(ShortcutManagerCompat.getMaxShortcutCountPerActivity(context)).map { (action, label) ->
            ShortcutInfoCompat.Builder(context, "bookwave-${action.path}")
                .setActivity(activity)
                .setShortLabel(context.getString(label))
                .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
                .setIntent(SystemActionIntents.trusted(context, action))
                .build()
        }
        if (runCatching { ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts) }.getOrDefault(false)) {
            publishedFor = launcher
        }
    }
}
