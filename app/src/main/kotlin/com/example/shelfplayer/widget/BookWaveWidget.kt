package com.example.shelfplayer.widget

import android.content.Context
import android.content.Intent
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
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
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import com.example.shelfplayer.MainActivity
import com.example.shelfplayer.R
import com.example.shelfplayer.systemactions.BookWaveAction.Command
import com.example.shelfplayer.systemactions.SystemActionIntents
import com.example.shelfplayer.systemactions.SystemBookProgress
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import kotlin.time.Duration

internal class BookWaveWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Responsive(setOf(CompactWidgetSize, FullWidgetSize, TallWidgetSize))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val data = EntryPointAccessors.fromApplication(context, WidgetEntryPoint::class.java).widgetPlayback()
        provideContent {
            val state by data.state.collectAsState()
            GlanceTheme { WidgetContent(state) }
        }
    }
}

private val CompactWidgetSize = DpSize(120.dp, 48.dp)
private val FullWidgetSize = DpSize(190.dp, 140.dp)
private val TallWidgetSize = DpSize(190.dp, 176.dp)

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
    val size = LocalSize.current
    val full = size.width >= FullWidgetSize.width && size.height >= FullWidgetSize.height
    val book = state as? WidgetPlayback.BookCard
    val openApp = Intent(context, MainActivity::class.java)
    val modifier = GlanceModifier.fillMaxSize().appWidgetBackground().background(GlanceTheme.colors.surface)
    if (book != null && full) {
        FullBookWidget(book, openApp, modifier)
    } else {
        CompactBookWidget(state, openApp, modifier)
    }
}

@Composable
private fun FullBookWidget(book: WidgetPlayback.BookCard, openApp: Intent, modifier: GlanceModifier) {
    val context = LocalContext.current
    val tall = LocalSize.current.height >= TallWidgetSize.height
    val openBook = SystemActionIntents.trusted(context, Command.OpenCurrentBook, book.profileId)
    Column(modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            modifier = GlanceModifier.fillMaxWidth().clickable(actionStartActivity(openBook)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(
                provider = book.cover?.let(::ImageProvider) ?: ImageProvider(R.mipmap.ic_launcher),
                contentDescription = null,
                modifier = GlanceModifier.size(if (tall) 64.dp else 48.dp),
            )
            Spacer(GlanceModifier.width(8.dp))
            Column(GlanceModifier.defaultWeight()) {
                WidgetTitle(book.title, maxLines = if (tall) 2 else 1)
                book.author?.let { WidgetByline(it) }
                book.series?.let { WidgetByline(it) }
            }
        }
        book.progress?.let {
            Spacer(GlanceModifier.height(if (tall) 10.dp else 4.dp))
            BookProgress(it)
        }
        Spacer(GlanceModifier.height(if (tall) 6.dp else 2.dp))
        Row(modifier = GlanceModifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            WidgetIcon(R.drawable.ic_widget_open, R.string.widget_open_app, openApp)
            Spacer(GlanceModifier.width(12.dp))
            WidgetTransport(book)
            Spacer(GlanceModifier.width(12.dp))
            val timer = SystemActionIntents.trusted(context, Command.OpenSleepTimer, book.profileId)
            WidgetIcon(R.drawable.ic_widget_sleep, R.string.sleep_timer_title, timer)
        }
    }
}

@Composable
private fun CompactBookWidget(state: WidgetPlayback, openApp: Intent, modifier: GlanceModifier) {
    val context = LocalContext.current
    val book = state as? WidgetPlayback.BookCard
    val open = book?.let { SystemActionIntents.trusted(context, Command.OpenCurrentBook, it.profileId) } ?: openApp
    val title = when (state) {
        WidgetPlayback.Private -> context.getString(R.string.widget_private)
        WidgetPlayback.Empty -> context.getString(R.string.widget_no_book)
        is WidgetPlayback.BookCard -> state.title
    }
    Row(
        modifier = modifier.padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WidgetTitle(title, GlanceModifier.defaultWeight().clickable(actionStartActivity(open)))
        if (book != null) WidgetTransport(book)
    }
}

@Composable
private fun WidgetTitle(title: String, modifier: GlanceModifier = GlanceModifier, maxLines: Int = 1) = Text(
    title,
    modifier = modifier,
    maxLines = maxLines,
    style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 14.sp, fontWeight = FontWeight.Medium),
)

@Composable
private fun WidgetByline(text: String) = Text(
    text,
    maxLines = 1,
    style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 12.sp),
)

@Composable
private fun BookProgress(progress: SystemBookProgress) {
    val context = LocalContext.current
    val elapsed = context.widgetClock(progress.elapsed)
    val percent = context.getString(R.string.shelf_progress_percent, progress.percent)
    val remaining = context.getString(R.string.player_remaining, context.widgetClock(progress.remaining))
    LinearProgressIndicator(
        progress.fraction,
        modifier = GlanceModifier.fillMaxWidth().height(4.dp),
        color = GlanceTheme.colors.primary,
        backgroundColor = GlanceTheme.colors.surfaceVariant,
    )
    Row(modifier = GlanceModifier.fillMaxWidth()) {
        ProgressLabel(elapsed, TextAlign.Start, GlanceModifier.defaultWeight())
        ProgressLabel(percent, TextAlign.Center, GlanceModifier.defaultWeight())
        ProgressLabel(remaining, TextAlign.End, GlanceModifier.defaultWeight())
    }
}

@Composable
private fun ProgressLabel(text: String, alignment: TextAlign, modifier: GlanceModifier) = Text(
    text,
    modifier = modifier,
    maxLines = 1,
    style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 12.sp, textAlign = alignment),
)

private fun Context.widgetClock(duration: Duration): String = duration.toComponents { hours, minutes, seconds, _ ->
    if (hours > 0) {
        getString(R.string.player_clock_hours, hours, minutes, seconds)
    } else {
        getString(R.string.player_clock, minutes, seconds)
    }
}

@Composable
private fun WidgetTransport(book: WidgetPlayback.BookCard) {
    val context = LocalContext.current
    val command = if (book.isPlaying) Command.Pause else Command.Play
    val label = if (book.isPlaying) R.string.widget_pause else R.string.player_play
    val icon = if (book.isPlaying) R.drawable.ic_widget_pause else R.drawable.ic_widget_play
    WidgetIcon(icon, label, SystemActionIntents.trusted(context, command, book.profileId))
}

@Composable
private fun WidgetIcon(@DrawableRes icon: Int, @StringRes label: Int, intent: Intent) {
    Image(
        provider = ImageProvider(icon),
        contentDescription = LocalContext.current.getString(label),
        modifier = GlanceModifier.size(48.dp).padding(12.dp).clickable(actionStartActivity(intent)),
        colorFilter = ColorFilter.tint(GlanceTheme.colors.primary),
    )
}
