package com.example.shelfplayer.widget

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.example.shelfplayer.MainActivity
import com.example.shelfplayer.R
import com.example.shelfplayer.systemactions.BookWaveAction.Command
import com.example.shelfplayer.systemactions.SystemActionIntents
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject

internal class BookWaveWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Responsive(setOf(DpSize(120.dp, 48.dp), DpSize(230.dp, 96.dp)))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val data = EntryPointAccessors.fromApplication(context, WidgetEntryPoint::class.java).widgetPlayback()
        provideContent {
            val state by data.state.collectAsState()
            GlanceTheme { WidgetContent(state) }
        }
    }
}

@AndroidEntryPoint
internal class BookWaveWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = BookWaveWidget()

    @Inject lateinit var updates: WidgetUpdates

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        updates.start()
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        updates.stop()
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface WidgetEntryPoint {
    fun widgetPlayback(): WidgetPlaybackProjection
}

@Composable
private fun WidgetContent(state: WidgetPlayback) {
    val context = LocalContext.current
    val standard = LocalSize.current.width >= 230.dp && LocalSize.current.height >= 96.dp
    val book = state as? WidgetPlayback.BookCard
    val open = if (book == null) {
        Intent(context, MainActivity::class.java)
    } else {
        SystemActionIntents.trusted(context, Command.OpenCurrentBook, book.profileId)
    }
    val openAction = actionStartActivity(open)
    Row(
        modifier = GlanceModifier.fillMaxSize().appWidgetBackground()
            .background(GlanceTheme.colors.surface).padding(if (standard) 12.dp else 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (standard) {
            Image(
                provider = book?.cover?.let(::ImageProvider) ?: ImageProvider(R.mipmap.ic_launcher),
                contentDescription = null,
                modifier = GlanceModifier.size(58.dp)
                    .clickable(openAction),
            )
            Spacer(GlanceModifier.width(10.dp))
        }
        WidgetText(state, standard, GlanceModifier.defaultWeight().clickable(openAction))
        if (book != null) WidgetTransport(book)
    }
}

@Composable
private fun WidgetText(state: WidgetPlayback, standard: Boolean, modifier: GlanceModifier) {
    val context = LocalContext.current
    val book = state as? WidgetPlayback.BookCard
    val subtitle = when (state) {
        WidgetPlayback.Private -> context.getString(R.string.widget_private)
        WidgetPlayback.Empty -> context.getString(R.string.widget_no_book)
        is WidgetPlayback.BookCard -> state.author
    }
    val title = book?.title ?: if (standard) context.getString(R.string.app_name) else subtitle.orEmpty()
    Column(modifier = modifier) {
        Text(
            title,
            maxLines = if (standard) 2 else 1,
            style = TextStyle(
                color = GlanceTheme.colors.onSurface,
                fontWeight = FontWeight.Medium,
                fontSize = 14.sp,
            ),
        )
        if (standard && subtitle != null) {
            Text(
                subtitle,
                maxLines = 1,
                style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 12.sp),
            )
        }
        if (standard && book?.progress != null) {
            Spacer(GlanceModifier.height(6.dp))
            LinearProgressIndicator(
                book.progress,
                modifier = GlanceModifier.fillMaxWidth(),
                color = GlanceTheme.colors.primary,
            )
        }
    }
}

@Composable
private fun WidgetTransport(book: WidgetPlayback.BookCard) {
    val isPlaying = book.isPlaying
    val context = LocalContext.current
    val command = if (isPlaying) Command.Pause else Command.Play
    val a11y = if (isPlaying) R.string.widget_pause else R.string.system_actions_continue
    val icon = if (isPlaying) R.drawable.ic_widget_pause else R.drawable.ic_widget_play
    Image(
        provider = ImageProvider(icon),
        contentDescription = context.getString(a11y),
        modifier = GlanceModifier.size(48.dp).padding(10.dp)
            .clickable(actionStartActivity(SystemActionIntents.trusted(context, command, book.profileId))),
    )
}
