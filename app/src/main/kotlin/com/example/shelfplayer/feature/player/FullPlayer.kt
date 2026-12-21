package com.example.shelfplayer.feature.player

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.shelfplayer.R
import com.example.shelfplayer.core.designsystem.layout.BookWaveLayout
import com.example.shelfplayer.core.designsystem.layout.hasRoomForTwoPanes
import com.example.shelfplayer.core.designsystem.layout.windowSize
import com.example.shelfplayer.core.designsystem.layout.windowWidth
import com.example.shelfplayer.core.designsystem.theme.BookWaveDesign
import com.example.shelfplayer.core.designsystem.theme.LocalBookWaveDesign
import com.example.shelfplayer.core.model.playback.PlaybackSpeed
import com.example.shelfplayer.core.model.playback.SleepTimerState
import com.example.shelfplayer.domain.playback.ChapterProgress
import com.example.shelfplayer.feature.tv.RequestTvFocus
import com.example.shelfplayer.feature.tv.isBookWaveTv
import com.example.shelfplayer.feature.tv.tvFocusOutline
import com.example.shelfplayer.playback.PlaybackUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * PRODUCT_SPEC PLAY-001 / PLAY-003 — the full-screen player.
 *
 * ### The layout, and why it is this one
 *
 * It follows the shape audiobook players have converged on, and each part earns its place rather than
 * being copied:
 *
 *  - **A tinted ground, not a flat surface.** A vertical wash from the container colour down to the
 *    background gives the artwork something to sit against and stops the screen reading as a form.
 *  - **The artwork is the biggest thing on screen**, because it is how a listener recognises where they
 *    are before reading a word.
 *  - **Title, author and chapter form a left-aligned editorial block.** They identify the book while the
 *    mechanical transport remains centred below.
 *  - **The scrubber sits directly above the transport**, elapsed left, remaining right. That pair is what
 *    a listener actually reads: how far in, and how much is left.
 *  - **Transport is one large primary button flanked by two skips**, and nothing else shares the row. The
 *    play button is deliberately much larger — it is the control pressed in the dark.
 *  - **Secondary actions are a quieter row underneath.** One tap away and visually subordinate, which is
 *    the right weight for controls used once a session rather than once a minute.
 *
 * ### Why an overlay rather than a navigation destination
 *
 * The two forms are one thing in two sizes rather than two screens. As an overlay with a
 * [PredictiveBackHandler] that collapses it, Back reveals the bar and the screen underneath keeps its
 * scroll position — which a destination would have to restore. It also means the player cannot end up in
 * the back stack twice, which is the usual bug with a player reachable from several screens.
 */
@Composable
fun FullPlayer(
    state: PlaybackUiState,
    timer: SleepTimerState,
    actions: PlayerActions,
    modifier: Modifier = Modifier,
    skips: SkipControls = SkipControls.Inert,
    /** PRODUCT_SPEC PLAY-002 — the output chooser. Inert by default so a preview needs no audio devices. */
    outputs: OutputControls = OutputControls.Inert,
    isNotificationBlocked: Boolean = false,
    /** False while a player-owned modal surface should consume Back before the player itself. */
    backEnabled: Boolean = true,
    onPredictiveCollapse: () -> Unit = actions.onCollapse,
    upNext: String? = null,
    pauseReview: @Composable () -> Unit = {},
) {
    var isMoreMenuOpen by remember { mutableStateOf(false) }
    var isOutputMenuOpen by remember { mutableStateOf(false) }
    val predictiveBackProgress = remember { Animatable(0f) }

    PredictiveBackHandler(enabled = backEnabled && !isMoreMenuOpen && !isOutputMenuOpen) { progress ->
        try {
            progress.collect { backEvent ->
                predictiveBackProgress.snapTo(backEvent.progress.coerceIn(0f, 1f))
            }
            predictiveBackProgress.snapTo(1f)
            onPredictiveCollapse()
        } catch (_: CancellationException) {
            predictiveBackProgress.animateTo(
                targetValue = 0f,
                animationSpec = PlayerMotion.predictiveCancel(),
            )
        }
    }

    Surface(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                val progress = predictiveBackProgress.value
                translationY = size.height * progress
                alpha = 1f - (progress * PREDICTIVE_BACK_FADE_FRACTION)
            },
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(playerBackground())
                .safeDrawingPadding()
                .padding(horizontal = BookWaveLayout.PlayerGutter),
        ) {
            TopBar(
                outputs = outputs,
                actions = actions,
                isOutputMenuOpen = isOutputMenuOpen,
                onOutputMenuOpenChange = { isOutputMenuOpen = it },
                isMoreMenuOpen = isMoreMenuOpen,
                onMoreMenuOpenChange = { isMoreMenuOpen = it },
            )
            pauseReview()
            if (isBookWaveTv()) {
                TvPlayerBody(state, actions, skips, timer, upNext)
                return@Column
            }
            if (upNext != null) NextBookLabel(upNext)

            // In short windows the title and transport can need more height than the entire viewport.
            // Keep the top bar fixed and place the artwork beside the title in the scrolling control stack.
            val availableHeight = windowSize().height / LocalDensity.current.fontScale.coerceAtLeast(1f)
            if (availableHeight < SHORT_PLAYER_HEIGHT) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    PlayerNotices(isNotificationBlocked, state.hasFailed, actions.onRetry)
                    PlayerControls(
                        state = state,
                        timer = timer,
                        actions = actions,
                        skips = skips,
                        pushesToBottom = false,
                        shortLayout = true,
                    )
                }
                return@Column
            }

            PlayerNotices(isNotificationBlocked, state.hasFailed, actions.onRetry)
            // PRODUCT_SPEC 4 / §129 — the cover moves beside the controls when there is width for it.
            //
            // Stacked vertically in a landscape tablet window the artwork either dominates the screen or
            // squeezes the transport against the bottom edge; on a phone in landscape it does both. Side
            // by side, the cover takes the height it has and the controls keep theirs.
            if (windowWidth().hasRoomForTwoPanes) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    PlayerArtwork(
                        state = state,
                        modifier = Modifier
                            .weight(ARTWORK_WEIGHT)
                            .align(Alignment.CenterVertically),
                    )
                    Column(modifier = Modifier.weight(CONTROLS_WEIGHT).fillMaxHeight()) {
                        // `pushesToBottom`: this column owns a fixed height of its own and the transport
                        // belongs at the foot of it. The one-column arrangement is the opposite case —
                        // there the *artwork* absorbs the slack.
                        PlayerControls(
                            state = state,
                            timer = timer,
                            actions = actions,
                            skips = skips,
                            pushesToBottom = true,
                        )
                    }
                }
                return@Column
            }

            Spacer(modifier = Modifier.height(8.dp))
            // PRODUCT_SPEC 2.10 — **the artwork yields, the controls do not.**
            //
            // This was `fillMaxWidth()`, which on a square cover means "take the column's whole width as
            // your height" — a fixed claim on vertical space that ignores what is left for anything else.
            // At a doubled font scale the title and chapter lines grow, the total exceeds the screen, and
            // the children measured last are the ones that lose: `PlayerAccessibilityScreenTest` found the
            // secondary row of controls laid out **four density-independent pixels tall**. Not clipped, not
            // scrolled off — present, announced, and impossible to hit.
            //
            // Weighted, the artwork is measured from what remains *after* every control has taken its
            // intrinsic height, so large text shrinks the cover instead of crushing the transport.
            // `fill = false` keeps it from stretching past square when there is room to spare, and
            // `aspectRatio` falls back to matching the height when the width it would need does not fit.
            PlayerArtwork(
                state = state,
                modifier = Modifier
                    .weight(WEIGHT_FILL, fill = false)
                    .then(
                        if (LocalBookWaveDesign.current.compactPlayer) {
                            Modifier
                        } else {
                            Modifier.fillMaxWidth()
                        },
                    )
                    .align(Alignment.CenterHorizontally),
            )
            PlayerControls(
                state = state,
                timer = timer,
                actions = actions,
                skips = skips,
                pushesToBottom = false,
            )
        }
    }
}

/** PLAY-003. The upcoming item is a preview, never a second media session. */
@Composable
private fun NextBookLabel(title: String) {
    Text(
        text = stringResource(R.string.player_queue_next, title),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(vertical = 4.dp),
    )
}

@Composable
private fun TvPlayerBody(
    state: PlaybackUiState,
    actions: PlayerActions,
    skips: SkipControls,
    timer: SleepTimerState,
    upNext: String?,
) {
    Row(
        modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(36.dp),
    ) {
        PlayerArtwork(state, modifier = Modifier.weight(ARTWORK_WEIGHT))
        Column(
            modifier = Modifier.weight(CONTROLS_WEIGHT).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PlayerNotices(isNotificationBlocked = false, hasFailed = state.hasFailed, onRetry = actions.onRetry)
            NowPlaying(state)
            SeekBar(state, actions.onSeekTo)
            TransportRow(state, skips, actions.onTogglePlayPause)
            if (upNext != null) NextBookLabel(upNext)
            HorizontalDivider()
            SecondaryRow(state, timer, actions)
        }
    }
}

@Composable
private fun PlayerNotices(isNotificationBlocked: Boolean, hasFailed: Boolean, onRetry: () -> Unit) {
    if (isNotificationBlocked) NotificationBlockedNotice()
    if (hasFailed) PlaybackFailedNotice(onRetry = onRetry)
}

/**
 * Everything below the artwork: the title block, the seek bar and the two rows of controls.
 *
 * Extracted so the one-column and two-pane arrangements share it rather than each holding a copy. A
 * duplicated control stack is how a button ends up on a phone and not on a tablet — and this file already
 * has a device run's worth of evidence that a control nobody can reach reads as a control nobody built.
 *
 * `ColumnScope` because the spacer between the title and the seek bar is a `weight`: it is what pushes
 * the transport to the bottom of whatever height the arrangement gave it.
 */
@Composable
private fun ColumnScope.PlayerControls(
    state: PlaybackUiState,
    timer: SleepTimerState,
    actions: PlayerActions,
    skips: SkipControls,
    pushesToBottom: Boolean,
    shortLayout: Boolean = false,
) {
    Spacer(modifier = Modifier.height(if (shortLayout) 8.dp else 20.dp))
    if (shortLayout) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PlayerArtwork(state = state, modifier = Modifier.size(64.dp))
            NowPlaying(state = state, modifier = Modifier.weight(WEIGHT_FILL))
        }
    } else {
        NowPlaying(state = state)
    }

    Spacer(modifier = Modifier.height(8.dp))
    // Only where this column owns the slack. In the one-column arrangement the artwork above is the
    // weighted child, and a second weighted sibling would split the leftover with it — halving the cover
    // and putting the gap back between the title and the seek bar.
    if (pushesToBottom) Spacer(modifier = Modifier.weight(WEIGHT_FILL))
    SeekBar(state = state, onSeekTo = actions.onSeekTo)

    Spacer(modifier = Modifier.height(4.dp))
    if (LocalBookWaveDesign.current == BookWaveDesign.Editorial) {
        HorizontalDivider()
        Spacer(modifier = Modifier.height(8.dp))
    }
    TransportRow(state = state, skips = skips, onTogglePlayPause = actions.onTogglePlayPause)

    Spacer(modifier = Modifier.height(4.dp))
    SecondaryRow(state = state, timer = timer, actions = actions)

    Spacer(modifier = Modifier.height(8.dp))
}

/**
 * How the two panes divide a wide window.
 *
 * Weights rather than a fixed artwork width, because a cover is square and its height is what constrains
 * it: given 45% of a landscape window it lands at roughly the height available, which a fixed dp value
 * would only match on one device.
 */
private const val ARTWORK_WEIGHT = 0.45f
private const val CONTROLS_WEIGHT = 0.55f
private val SHORT_PLAYER_HEIGHT = 480.dp

/**
 * The wash behind the player.
 *
 * A gradient rather than a colour sampled from the cover. Sampling is what these players usually do and
 * it is a bad trade: it needs the bitmap decoded before the first frame, and it produces unpredictable
 * contrast against the text on top of it, which PRODUCT_SPEC 21's contrast requirement cannot promise for
 * an arbitrary book. The theme's own container colour gives the same lift with none of that.
 */
@Composable
private fun playerBackground(): Brush {
    val scheme = MaterialTheme.colorScheme
    return if (LocalBookWaveDesign.current.usesGlass) {
        Brush.verticalGradient(listOf(scheme.surfaceContainerHigh, scheme.surface))
    } else {
        SolidColor(scheme.surface)
    }
}

/**
 * PRODUCT_SPEC PLAY-001 — one line and one action, shown only while something is blocking the notification.
 *
 * The action leaves the app, because the runtime permission cannot be asked for twice: once declined,
 * `launch` silently does nothing, and the system settings page is the only route back. Deep-linked to this
 * app's own page rather than the general list — a user who has to find the app among two hundred will not.
 */
@Composable
private fun NotificationBlockedNotice(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.player_notifications_blocked),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(WEIGHT_FILL),
        )
        TextButton(
            onClick = {
                context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                )
            },
        ) {
            Text(text = stringResource(R.string.player_notifications_fix))
        }
    }
}

/**
 * PRODUCT_SPEC PLAY-001 / PLAY-003 — "playback stops safely and offers repair".
 *
 * The error itself is deliberately not shown. Media3's message can carry the failing URL, which is a path
 * on somebody's private server (14.5), and the code means nothing to a listener anyway — it is in the event
 * log under Settings → About, which is where a diagnosis belongs.
 *
 * What the listener gets instead is the two facts they can act on: it stopped, and this button starts it
 * again.
 */
@Composable
private fun PlaybackFailedNotice(onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.player_failed),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.weight(WEIGHT_FILL),
        )
        TextButton(onClick = onRetry) {
            Text(text = stringResource(R.string.player_failed_retry))
        }
    }
}

/**
 * PRODUCT_SPEC PLAY-007 — the speed control, showing the speed.
 *
 * The number rather than the glyph alone, and coloured when it is not 1.0×. A listener who left a book at
 * 2× three weeks ago and comes back to it needs to be told, not asked to remember; the icon on its own
 * looks identical either way.
 */
@Composable
private fun SpeedAction(speed: PlaybackSpeed, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.player_speed_value, speed.label())
    IconButton(onClick = onClick, modifier = modifier.size(48.dp)) {
        if (speed.isDefault) {
            Icon(
                imageVector = Icons.Filled.Speed,
                contentDescription = label,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun TopBar(
    outputs: OutputControls,
    actions: PlayerActions,
    isOutputMenuOpen: Boolean,
    onOutputMenuOpenChange: (Boolean) -> Unit,
    isMoreMenuOpen: Boolean,
    onMoreMenuOpenChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = actions.onCollapse) {
            Icon(
                // A chevron down, not a back arrow: the gesture puts the player away into the bar rather
                // than returning to some previous screen.
                imageVector = Icons.Filled.KeyboardArrowDown,
                contentDescription = stringResource(R.string.player_collapse),
            )
        }
        Spacer(modifier = Modifier.weight(WEIGHT_FILL))
        // PRODUCT_SPEC PLAY-002 — output selection remains a top-level player utility. Its popup reports
        // whether it is open so player-level Back yields to the modal before collapsing the overlay.
        AudioOutputAction(
            controls = outputs,
            expanded = isOutputMenuOpen,
            onExpandedChange = onOutputMenuOpenChange,
        )
        Box {
            IconButton(onClick = { onMoreMenuOpenChange(true) }) {
                Icon(
                    imageVector = Icons.Filled.MoreVert,
                    contentDescription = stringResource(R.string.player_more_actions),
                )
            }
            DropdownMenu(
                expanded = isMoreMenuOpen,
                onDismissRequest = { onMoreMenuOpenChange(false) },
            ) {
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.player_bookmarks)) },
                    leadingIcon = {
                        Icon(imageVector = Icons.Filled.Bookmark, contentDescription = null)
                    },
                    onClick = {
                        onMoreMenuOpenChange(false)
                        actions.onOpenBookmarks()
                    },
                )
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.player_bookmark_add)) },
                    leadingIcon = {
                        Icon(imageVector = Icons.Filled.BookmarkAdd, contentDescription = null)
                    },
                    onClick = {
                        onMoreMenuOpenChange(false)
                        actions.onAddBookmark()
                    },
                )
            }
        }
    }
}

/**
 * The artwork, and the empty square that stands in for it.
 *
 * The square is drawn whether or not there is anything to put in it, so the layout does not move when the
 * image arrives. `contentDescription` is null because the title is directly beneath it — the same
 * reasoning `BookCover` records.
 */
@Composable
private fun PlayerArtwork(state: PlaybackUiState, modifier: Modifier = Modifier) {
    val design = LocalBookWaveDesign.current
    val shape = design.surfaceShape(MaterialTheme.shapes.extraLarge)
    Box(
        modifier = modifier
            .widthIn(
                max = if (design.compactPlayer) {
                    BookWaveLayout.MinimalPlayerArtworkMax
                } else {
                    BookWaveLayout.PlayerArtworkMax
                },
            )
            .aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest, shape),
        contentAlignment = Alignment.Center,
    ) {
        val uri = state.artworkUri
        if (uri == null) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.MenuBook,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(72.dp),
            )
        } else {
            // The same Coil loader the shelves use, so the artwork goes over the authenticated client.
            AsyncImage(
                model = uri,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().then(LocalPlayerCoverArtwork.current).clip(shape),
            )
        }
    }
}

@Composable
private fun NowPlaying(state: PlaybackUiState, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = state.title,
            style = LocalBookWaveDesign.current.bookTitle(MaterialTheme.typography.headlineSmall),
            minLines = 1,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Start,
            modifier = Modifier.fillMaxWidth(),
        )
        state.author?.takeIf { it.isNotBlank() }?.let { author ->
            Text(
                text = author,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Start,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        state.currentChapter?.title?.takeIf { it.isNotBlank() }?.let { chapter ->
            Text(
                text = chapter,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Start,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * PRODUCT_SPEC PLAY-003 — the position bar, with a draggable dot.
 *
 * `dragged` is the whole trick. Without it the ticker's next emission overwrites the thumb mid-gesture
 * and the dot springs back under the finger; with it the bar is the drag's own state until the finger
 * lifts, and only then does a seek happen — once, rather than on every pixel of the drag.
 *
 * Elapsed on the left, **remaining** on the right rather than the total. A listener checking a player
 * wants to know whether to keep going; the book's length is on its detail screen.
 */
@Composable
private fun SeekBar(state: PlaybackUiState, onSeekTo: (Duration) -> Unit, modifier: Modifier = Modifier) {
    var dragged by remember { mutableStateOf<Float?>(null) }
    val inProgress = dragged
    val totalMs = state.duration.inWholeMilliseconds
    val shownPosition = if (inProgress == null) {
        state.position
    } else {
        (inProgress * totalMs).toLong().milliseconds
    }

    val shownRemaining = (state.duration - shownPosition).coerceAtLeast(Duration.ZERO)
    val bookProgressDescription = stringResource(
        R.string.player_book_progress,
        shownPosition.asChapterClock(),
        shownRemaining.asChapterClock(),
    )

    Column(modifier = modifier.fillMaxWidth()) {
        ThinSlider(
            fraction = (inProgress ?: state.fractionComplete).coerceIn(0f, 1f),
            onFractionChange = { value -> dragged = value },
            onFractionSettled = {
                dragged?.let { value -> onSeekTo((value * totalMs).toLong().milliseconds) }
                dragged = null
            },
            // A book whose duration is not known yet cannot be seeked in, and a bar that moves but does
            // nothing is worse than one that is plainly not ready.
            enabled = totalMs > 0,
            color = MaterialTheme.colorScheme.primary,
            contentDescription = bookProgressDescription,
        )
        Row(modifier = Modifier.fillMaxWidth()) {
            TimeLabel(
                text = stringResource(R.string.player_book_position, shownPosition.asChapterClock()),
            )
            Spacer(modifier = Modifier.weight(WEIGHT_FILL))
            TimeLabel(
                text = stringResource(R.string.player_remaining, shownRemaining.asChapterClock()),
            )
        }

        // Read from the *shown* position rather than the state's, so the chapter bar follows the finger
        // during a drag on the book's bar instead of jumping when it lifts.
        ChapterBar(progress = ChapterProgress.at(state.chapters, shownPosition), onSeekTo = onSeekTo)
    }
}

/**
 * PRODUCT_SPEC PLAY-003 — the second bar: where the listener is in *this chapter*, and how to move there.
 *
 * The book's bar above answers "how much is left". On a twenty-hour book it barely moves within a chapter,
 * so it cannot answer the question somebody actually asks before deciding to stop — "can I finish this bit
 * first?". This one can.
 *
 * **It seeks, and that is its second reason to exist.** A chapter is a hundredth of the book's bar, so
 * finding a spot inside one by dragging the book's bar means moving a thumb by a pixel or two. Dragging
 * this one spends the whole screen width on the chapter, which is roughly a hundred times finer.
 *
 * Same thickness and same thumb as the bar above, in the secondary colour. Two bars of *different*
 * thickness read as one control and one indicator; two of the same read as two controls, which is what
 * they now are.
 *
 * Nothing is drawn for a book with no chapter metadata, which is common in a self-hosted library. An empty
 * bar that will never move is worse than no bar — it reads as a book that is not loading.
 */
@Composable
private fun ChapterBar(progress: ChapterProgress?, onSeekTo: (Duration) -> Unit, modifier: Modifier = Modifier) {
    if (progress == null) return
    var dragged by remember(progress.chapter.index) { mutableStateOf<Float?>(null) }
    val inProgress = dragged
    val length = progress.elapsed + progress.remaining
    val shownRemaining = if (inProgress == null) {
        progress.remaining
    } else {
        (length * (1.0 - inProgress)).coerceAtLeast(Duration.ZERO)
    }
    val remaining = shownRemaining.asChapterClock()
    val spoken = stringResource(R.string.player_chapter_progress, progress.chapter.title, remaining)

    Column(modifier = modifier.fillMaxWidth().padding(top = 6.dp)) {
        ThinSlider(
            fraction = (inProgress ?: progress.fraction).coerceIn(0f, 1f),
            onFractionChange = { value -> dragged = value },
            onFractionSettled = {
                dragged?.let { value -> onSeekTo(progress.chapter.start + length * value.toDouble()) }
                dragged = null
            },
            // A chapter with no length cannot be seeked in, and neither can one on a book still loading.
            enabled = length > Duration.ZERO,
            color = MaterialTheme.colorScheme.secondary,
            // A bar is a shape, and the only thing Compose gives it by default is a percentage. Naming it
            // is the difference between "twenty-five percent" and "The Flood, 15:00 left in this chapter".
            contentDescription = spoken,
        )
        Row(modifier = Modifier.fillMaxWidth()) {
            TimeLabel(text = stringResource(R.string.player_chapter_ordinal, progress.ordinal, progress.count))
            Spacer(modifier = Modifier.weight(WEIGHT_FILL))
            TimeLabel(text = stringResource(R.string.player_remaining, remaining))
        }
    }
}

/**
 * The one slider shape both bars use.
 *
 * Material 3's default `Slider` draws a sixteen-dp track and a thumb that is a rounded *bar* rather than a
 * dot. On a screen with two of them stacked that reads as two heavy stripes with two tally marks, and the
 * owner's device report said exactly that: too thick, and the thumb should be a dot. So the track is thin,
 * both bars are the same thickness, and the thumb is a circle.
 *
 * The gap and the stop indicator Material draws around the thumb go too: at three dp they read as a
 * rendering fault rather than as a style.
 *
 * The component keeps Material's full touch target regardless — the *visual* is thin, the drag area is the
 * whole row — so a thin bar does not become a thin thing to hit.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ThinSlider(
    fraction: Float,
    onFractionChange: (Float) -> Unit,
    onFractionSettled: () -> Unit,
    enabled: Boolean,
    color: Color,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val colors = SliderDefaults.colors(
        thumbColor = color,
        activeTrackColor = color,
        inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant,
    )
    Slider(
        value = fraction,
        onValueChange = onFractionChange,
        onValueChangeFinished = onFractionSettled,
        enabled = enabled,
        interactionSource = interaction,
        colors = colors,
        thumb = {
            Spacer(
                modifier = Modifier
                    .size(THUMB_SIZE)
                    .background(
                        color = if (enabled) color else colors.disabledThumbColor,
                        shape = LocalBookWaveDesign.current.surfaceShape(CircleShape),
                    ),
            )
        },
        track = { sliderState ->
            SliderDefaults.Track(
                sliderState = sliderState,
                enabled = enabled,
                colors = colors,
                thumbTrackGapSize = 0.dp,
                trackInsideCornerSize = 0.dp,
                drawStopIndicator = null,
                modifier = Modifier.height(TRACK_HEIGHT),
            )
        },
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (contentDescription == null) {
                    Modifier
                } else {
                    Modifier.semantics { this.contentDescription = contentDescription }
                },
            ),
    )
}

@Composable
private fun TimeLabel(text: String, modifier: Modifier = Modifier) {
    val style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
    Text(
        text = text,
        style = if (LocalBookWaveDesign.current == BookWaveDesign.Editorial) {
            style.copy(fontFamily = FontFamily.Monospace)
        } else {
            style
        },
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

/** PRODUCT_SPEC PLAY-001 / PLAY-007 — the row used once a minute, and nothing else in it. */
@Composable
private fun TransportRow(
    state: PlaybackUiState,
    skips: SkipControls,
    onTogglePlayPause: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val backSeconds = skips.intervals.back.inWholeSeconds.toInt()
    val forwardSeconds = skips.intervals.forward.inWholeSeconds.toInt()
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SkipButton(
            // PRODUCT_SPEC PLAY-007 — the glyph follows the interval, and drops its number rather than
            // printing a wrong one. See `SkipIcons`.
            icon = SkipIcons.back(skips.intervals.back),
            description = pluralStringResource(R.plurals.player_skip_back, backSeconds, backSeconds),
            onClick = skips.onBack,
        )
        PlayPauseButton(state = state, onClick = onTogglePlayPause, modifier = Modifier.tvTransportFocus(skips))
        SkipButton(
            icon = SkipIcons.forward(skips.intervals.forward),
            description = pluralStringResource(R.plurals.player_skip_forward, forwardSeconds, forwardSeconds),
            onClick = skips.onForward,
        )
    }
}

@Composable
private fun Modifier.tvTransportFocus(skips: SkipControls): Modifier {
    if (!isBookWaveTv()) return this
    val focus = remember { FocusRequester() }
    RequestTvFocus(focus)
    return focusRequester(focus).tvFocusOutline(CircleShape).onPreviewKeyEvent { event ->
        val skip = when (event.key) {
            Key.DirectionLeft -> skips.onBack
            Key.DirectionRight -> skips.onForward
            else -> return@onPreviewKeyEvent false
        }
        if (event.type == KeyEventType.KeyDown) skip()
        true
    }
}

/**
 * A filled circle, drawn rather than assembled from a filled-button component.
 *
 * `FilledIconButton` sizes itself to the Material touch target and will not grow to
 * [PLAY_BUTTON_SIZE], so the circle is the button's own background. The `IconButton` still supplies the
 * role and the ripple, so a screen reader and a finger both see a button.
 */
@Composable
private fun PlayPauseButton(state: PlaybackUiState, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val label = when {
        state.isLoading -> stringResource(R.string.player_starting)
        state.isPlaying -> stringResource(R.string.player_pause)
        else -> stringResource(R.string.player_resume)
    }
    IconButton(
        onClick = onClick,
        modifier = modifier
            .size(PLAY_BUTTON_SIZE)
            .clip(LocalBookWaveDesign.current.surfaceShape(MaterialTheme.shapes.extraLarge))
            .background(MaterialTheme.colorScheme.primary),
    ) {
        if (state.isLoading) {
            CircularProgressIndicator(
                color = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier
                    .size(32.dp)
                    .semantics { contentDescription = label },
            )
        } else {
            Icon(
                imageVector = if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = label,
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(40.dp),
            )
        }
    }
}

@Composable
private fun SkipButton(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    IconButton(onClick = onClick, modifier = modifier.size(56.dp)) {
        Icon(imageVector = icon, contentDescription = description, modifier = Modifier.size(34.dp))
    }
}

/**
 * Audiobook actions used less often than the primary transport.
 *
 * History is deliberately first and visually strongest. Sleep Timer and Speed stay direct; Chapters joins
 * the row only when chapter metadata exists. Bookmark actions remain supported in the top-bar overflow,
 * which keeps them reachable without giving them equal permanent weight.
 */
@Composable
private fun SecondaryRow(
    state: PlaybackUiState,
    timer: SleepTimerState,
    actions: PlayerActions,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // History is the audiobook navigation action the listener reaches for most often, so it is first
        // and receives the only filled treatment in this secondary row.
        HistoryAction(onClick = actions.onOpenHistory)
        SleepTimerAction(timer = timer, onClick = actions.onOpenSleepTimer)
        SpeedAction(speed = state.speed, onClick = actions.onOpenSpeed)
        if (state.chapters.isNotEmpty()) {
            SecondaryAction(
                icon = Icons.AutoMirrored.Filled.MenuBook,
                description = stringResource(R.string.player_chapters),
                enabled = true,
                onClick = actions.onOpenChapters,
            )
        }
    }
}

@Composable
private fun HistoryAction(onClick: () -> Unit) {
    val label = stringResource(R.string.player_history)
    if (!LocalBookWaveDesign.current.compactPlayer) {
        FilledTonalIconButton(onClick = onClick, modifier = Modifier.size(48.dp)) {
            Icon(imageVector = Icons.Filled.History, contentDescription = label)
        }
    } else {
        FilledTonalButton(
            onClick = onClick,
            shape = MaterialTheme.shapes.small,
            contentPadding = PaddingValues(horizontal = 8.dp),
        ) {
            Text(text = label, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun SecondaryAction(
    icon: ImageVector,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    IconButton(onClick = onClick, enabled = enabled, modifier = modifier.size(48.dp)) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * PLAY-008 / BW-SLEEP-01 — one sleep-timer control in one stable position.
 *
 * Idle uses the familiar Bedtime glyph. Active replaces that presentation with the authoritative remaining
 * time instead of adding a second readout elsewhere on the player. Both states invoke the same sheet action,
 * and the active semantics include the spoken remaining time for TalkBack.
 */
@Composable
private fun SleepTimerAction(timer: SleepTimerState, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val description = if (timer.isActive) {
        stringResource(R.string.sleep_timer_active, timer.remaining.asShortLabel())
    } else {
        stringResource(R.string.sleep_timer_open)
    }
    IconButton(
        onClick = onClick,
        modifier = modifier
            .size(48.dp)
            .semantics { contentDescription = description },
    ) {
        if (timer.isActive) {
            Text(
                text = timer.remaining.asCountdownLabel(),
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.primary,
            )
        } else {
            Icon(
                imageVector = Icons.Filled.Bedtime,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private const val WEIGHT_FILL = 1f
private const val PREDICTIVE_BACK_FADE_FRACTION = 0.12f

/** Both bars. Thin, because Material's sixteen-dp default is a stripe rather than a scrubber. */
private val TRACK_HEIGHT = 4.dp

/** A dot, not Material's rounded bar. Big enough to see against the track, small enough not to hide it. */
private val THUMB_SIZE = 14.dp

/**
 * Big enough to press without looking, small enough to leave the rows below it room.
 *
 * Was 88 dp, which a device run found squeezing the secondary row off a phone screen — the transport row
 * and the actions under it were competing for the same vertical space, and the actions lost. 72 dp is still
 * two and a half times the skip buttons, which is what the hierarchy needs, and gives back sixteen dp.
 */
private val PLAY_BUTTON_SIZE = 72.dp
