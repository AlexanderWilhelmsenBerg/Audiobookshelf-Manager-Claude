package com.example.shelfplayer.widget

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.Dp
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
import androidx.glance.appwidget.cornerRadius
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
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val data = EntryPointAccessors.fromApplication(context, WidgetEntryPoint::class.java).widgetPlayback()
        val fontScale = context.resources.configuration.fontScale
        provideContent {
            val state by data.state.collectAsState()
            GlanceTheme { WidgetContent(state, fontScale) }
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
private fun WidgetContent(state: WidgetPlayback, fontScale: Float) {
    val context = LocalContext.current
    val size = LocalSize.current
    val openApp = Intent(context, MainActivity::class.java)
    val background = GlanceModifier.fillMaxSize()
        .appWidgetBackground()
        .background(GlanceTheme.colors.surface)
    val modifier = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        background.cornerRadius(android.R.dimen.system_app_widget_background_radius)
    } else {
        background
    }
    if (state !is WidgetPlayback.BookCard) {
        QuietWidget(state == WidgetPlayback.Private, openApp, modifier)
        return
    }
    val openBook = SystemActionIntents.trusted(context, Command.OpenCurrentBook, state.profileId)
    val extraTextSpace = widgetExtraTextSpace(fontScale)
    when (widgetLayout(size, fontScale)) {
        WidgetLayout.Strip -> HorizontalBookWidget(state, openBook, modifier, compact = true)
        WidgetLayout.Landscape -> HorizontalBookWidget(state, openBook, modifier, compact = false)
        WidgetLayout.Portrait -> PortraitBookWidget(state, openBook, modifier, size.height - extraTextSpace)
        WidgetLayout.Card -> FullBookWidget(state, openBook, openApp, modifier, size.height - extraTextSpace)
    }
}

@Composable
private fun FullBookWidget(
    book: WidgetPlayback.BookCard,
    openBook: Intent,
    openApp: Intent,
    modifier: GlanceModifier,
    contentHeight: Dp,
) {
    val roomy = contentHeight >= 188.dp
    val coverSize = if (roomy) minOf(LocalSize.current.width / 3, contentHeight - 116.dp, 100.dp) else 48.dp
    Column(
        modifier.padding(horizontal = if (roomy) 14.dp else 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = GlanceModifier.fillMaxWidth().clickable(actionStartActivity(openBook)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WidgetCover(book, coverSize)
            Spacer(GlanceModifier.width(10.dp))
            Column(GlanceModifier.defaultWeight()) {
                WidgetTitle(book.title, maxLines = if (roomy) 2 else 1, large = roomy)
                book.author?.let { WidgetByline(it) }
                book.series?.let { WidgetByline(it) }
            }
        }
        book.progress?.let {
            Spacer(GlanceModifier.height(if (roomy) 8.dp else 6.dp))
            BookProgress(it, labelled = true, showTimes = true)
        }
        Spacer(GlanceModifier.height(4.dp))
        Row(modifier = GlanceModifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            WidgetIcon(R.drawable.ic_widget_open, R.string.widget_open_app, openApp)
            Spacer(GlanceModifier.width(8.dp))
            WidgetTransport(book)
            Spacer(GlanceModifier.width(8.dp))
            WidgetSleep(book)
        }
    }
}

@Composable
private fun HorizontalBookWidget(
    book: WidgetPlayback.BookCard,
    openBook: Intent,
    modifier: GlanceModifier,
    compact: Boolean,
) {
    val size = LocalSize.current
    Column(modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = GlanceModifier.defaultWeight().clickable(actionStartActivity(openBook)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!compact || size.width >= 176.dp) {
                    WidgetCover(book, if (compact) 32.dp else 44.dp)
                    Spacer(GlanceModifier.width(8.dp))
                }
                Column(GlanceModifier.defaultWeight()) {
                    WidgetTitle(book.title)
                    if (!compact) (book.author ?: book.series)?.let { WidgetByline(it) }
                }
            }
            Spacer(GlanceModifier.width(4.dp))
            WidgetTransport(book)
            if (!compact && size.width >= 264.dp) WidgetSleep(book)
        }
        if (size.height >= 64.dp) {
            book.progress?.let {
                Spacer(GlanceModifier.height(4.dp))
                BookProgress(it, labelled = !compact, showTimes = size.width >= 190.dp)
            }
        }
    }
}

@Composable
private fun PortraitBookWidget(
    book: WidgetPlayback.BookCard,
    openBook: Intent,
    modifier: GlanceModifier,
    contentHeight: Dp,
) {
    val size = LocalSize.current
    Column(modifier.padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(
            modifier = GlanceModifier.fillMaxWidth().clickable(actionStartActivity(openBook)),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            WidgetCover(book, (contentHeight - 132.dp).coerceIn(32.dp, 76.dp))
            Spacer(GlanceModifier.height(4.dp))
            WidgetTitle(book.title, maxLines = if (contentHeight >= 186.dp) 2 else 1, alignment = TextAlign.Center)
            if (contentHeight >= 224.dp) (book.author ?: book.series)?.let { WidgetByline(it) }
        }
        book.progress?.let {
            Spacer(GlanceModifier.height(6.dp))
            BookProgress(it, labelled = contentHeight >= 176.dp, showTimes = size.width >= 172.dp)
        }
        Spacer(GlanceModifier.height(4.dp))
        Row(modifier = GlanceModifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            WidgetTransport(book)
            WidgetSleep(book)
        }
    }
}

@Composable
private fun QuietWidget(privateProfile: Boolean, openApp: Intent, modifier: GlanceModifier) {
    val label = if (privateProfile) R.string.widget_private else R.string.widget_no_book
    Row(
        modifier = modifier.clickable(actionStartActivity(openApp)).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (LocalSize.current.width >= 172.dp) {
            WidgetCover(null, 32.dp)
            Spacer(GlanceModifier.width(8.dp))
        }
        WidgetTitle(LocalContext.current.getString(label), maxLines = 2)
    }
}

@Composable
private fun WidgetCover(book: WidgetPlayback.BookCard?, size: Dp) = Image(
    provider = book?.cover?.let(::ImageProvider) ?: ImageProvider(R.mipmap.ic_launcher),
    contentDescription = null,
    modifier = GlanceModifier.size(size).cornerRadius(8.dp),
)

@Composable
private fun WidgetTitle(
    title: String,
    maxLines: Int = 1,
    large: Boolean = false,
    alignment: TextAlign = TextAlign.Start,
) = Text(
    title,
    maxLines = maxLines,
    style = TextStyle(
        color = GlanceTheme.colors.onSurface,
        fontSize = if (large) 17.sp else 14.sp,
        fontWeight = FontWeight.Bold,
        textAlign = alignment,
    ),
)

@Composable
private fun WidgetByline(text: String) = Text(
    text,
    maxLines = 1,
    style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 12.sp),
)

@Composable
private fun BookProgress(progress: SystemBookProgress, labelled: Boolean, showTimes: Boolean) {
    val context = LocalContext.current
    LinearProgressIndicator(
        progress.fraction,
        modifier = GlanceModifier.fillMaxWidth().height(4.dp).cornerRadius(2.dp),
        color = GlanceTheme.colors.primary,
        backgroundColor = GlanceTheme.colors.surfaceVariant,
    )
    if (labelled) {
        Spacer(GlanceModifier.height(2.dp))
        Row(modifier = GlanceModifier.fillMaxWidth()) {
            if (showTimes) {
                ProgressLabel(context.widgetClock(progress.elapsed), TextAlign.Start, GlanceModifier.defaultWeight())
            }
            val percent = context.getString(R.string.shelf_progress_percent, progress.percent)
            ProgressLabel(percent, TextAlign.Center, GlanceModifier.defaultWeight(), accent = true)
            if (showTimes) {
                val remaining = context.getString(R.string.player_remaining, context.widgetClock(progress.remaining))
                ProgressLabel(remaining, TextAlign.End, GlanceModifier.defaultWeight())
            }
        }
    }
}

@Composable
private fun ProgressLabel(text: String, alignment: TextAlign, modifier: GlanceModifier, accent: Boolean = false) = Text(
    text,
    modifier = modifier,
    maxLines = 1,
    style = TextStyle(
        color = if (accent) GlanceTheme.colors.primary else GlanceTheme.colors.onSurfaceVariant,
        fontSize = 11.sp,
        textAlign = alignment,
    ),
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
    WidgetIcon(icon, label, SystemActionIntents.trusted(context, command, book.profileId), primary = true)
}

@Composable
private fun WidgetSleep(book: WidgetPlayback.BookCard) {
    val timer = WidgetSleepTimerActivity.intent(LocalContext.current, book.profileId)
    WidgetIcon(R.drawable.ic_widget_sleep, R.string.sleep_timer_title, timer)
}

@Composable
private fun WidgetIcon(@DrawableRes icon: Int, @StringRes label: Int, intent: Intent, primary: Boolean = false) {
    val colors = GlanceTheme.colors
    val surface = if (primary) GlanceModifier.background(colors.primary).cornerRadius(16.dp) else GlanceModifier
    Image(
        provider = ImageProvider(icon),
        contentDescription = LocalContext.current.getString(label),
        modifier = GlanceModifier.size(48.dp).then(surface).padding(12.dp).clickable(actionStartActivity(intent)),
        colorFilter = ColorFilter.tint(if (primary) colors.onPrimary else colors.onSurfaceVariant),
    )
}
