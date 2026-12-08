package com.example.shelfplayer.feature.home

import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProgressIndicatorDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.shelfplayer.R
import com.example.shelfplayer.core.designsystem.layout.BookWaveLayout
import com.example.shelfplayer.core.designsystem.theme.BookWaveDesign
import com.example.shelfplayer.core.designsystem.theme.LocalBookWaveDesign
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.SeriesId
import com.example.shelfplayer.core.model.library.Book
import com.example.shelfplayer.core.model.library.MediaProgress
import com.example.shelfplayer.core.model.settings.ChildCardLabel
import com.example.shelfplayer.core.model.settings.ChildCoverSize
import com.example.shelfplayer.core.model.settings.ChildModeSettings
import com.example.shelfplayer.domain.library.HomeShelves
import com.example.shelfplayer.domain.library.SeriesProgress
import com.example.shelfplayer.domain.library.SeriesShelf
import com.example.shelfplayer.feature.browse.BookCover
import com.example.shelfplayer.feature.browse.LocalCoverUrls
import com.example.shelfplayer.feature.browse.completedInnerEdge
import com.example.shelfplayer.feature.browse.readable
import com.example.shelfplayer.navigation.BookCoverSlot
import com.example.shelfplayer.navigation.bookCoverLink
import com.example.shelfplayer.ui.LocalShelfCardAppearance
import com.example.shelfplayer.ui.glass.GlassCard
import kotlin.math.roundToInt
import kotlin.time.Duration

/**
 * PRODUCT_SPEC LIB-002 — the three horizontal shelves the app opens on.
 *
 * A shelf is a *preview*, capped in the domain at twenty. The axis destinations in the bottom bar are
 * where an exhaustive list lives, and a row that scrolls for a minute is neither a preview nor a list.
 *
 * Each shelf is omitted entirely when it is empty rather than rendered with a placeholder. A new
 * account has nothing in progress and no finished series, and three headings over three blank strips
 * is a worse first screen than one heading over the books that do exist.
 */
internal fun LazyListScope.homeShelves(
    shelves: HomeShelves,
    onBookSelected: (LibraryItemId) -> Unit,
    onBookPlaySelected: (LibraryItemId) -> Unit,
    onSeriesSelected: (SeriesId) -> Unit,
    profileId: ProfileId? = null,
    childMode: ChildModeSettings = ChildModeSettings(),
) {
    if (shelves.continueListening.isNotEmpty()) {
        item(key = "shelf-continue") {
            ContinueListeningShelf(shelves.continueListening, profileId, onBookSelected, onBookPlaySelected, childMode)
        }
    }
    if (shelves.continueSeries.isNotEmpty()) {
        item(key = "shelf-series") {
            SeriesShelfRow(shelves.continueSeries, onSeriesSelected, onBookSelected, onBookPlaySelected, childMode)
        }
    }
    if (shelves.recentlyAdded.isNotEmpty()) {
        item(key = "shelf-recent") {
            BookShelfRow(
                titleRes = R.string.shelf_recently_added,
                slot = BookCoverSlot.Recent,
                profileId = profileId,
                books = shelves.recentlyAdded,
                onBookSelected = onBookSelected,
                onBookPlaySelected = onBookPlaySelected,
                childMode = childMode,
            )
        }
    }
    // Last on purpose. The first three answer "what was I doing"; these two answer "what now", which is
    // the question a user only reaches once the first three have failed to interest them — except on a
    // brand-new account, where the first three are absent and these are the whole screen.
    if (shelves.listenAgain.isNotEmpty()) {
        item(key = "shelf-again") {
            BookShelfRow(
                titleRes = R.string.shelf_listen_again,
                slot = BookCoverSlot.ListenAgain,
                profileId = profileId,
                books = shelves.listenAgain,
                onBookSelected = onBookSelected,
                onBookPlaySelected = onBookPlaySelected,
                childMode = childMode,
            )
        }
    }
    if (shelves.discover.isNotEmpty()) {
        item(key = "shelf-discover") {
            BookShelfRow(
                titleRes = R.string.shelf_discover,
                slot = BookCoverSlot.Discover,
                profileId = profileId,
                books = shelves.discover,
                onBookSelected = onBookSelected,
                onBookPlaySelected = onBookPlaySelected,
                childMode = childMode,
            )
        }
    }
}

@Composable
private fun ContinueListeningShelf(
    books: List<Book>,
    profileId: ProfileId?,
    onBookSelected: (LibraryItemId) -> Unit,
    onBookPlaySelected: (LibraryItemId) -> Unit,
    childMode: ChildModeSettings,
) {
    val design = LocalBookWaveDesign.current
    if (childMode.enabled || !design.featuredResume) {
        BookShelfRow(
            R.string.shelf_continue_listening,
            BookCoverSlot.ContinueShelf,
            profileId,
            books,
            onBookSelected,
            onBookPlaySelected,
            childMode,
        )
        return
    }

    val book = books.first()
    val cover = bookCoverLink(book, profileId, BookCoverSlot.ContinueFeatured, isVisible = true, onBookSelected)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ShelfHeading(text = stringResource(R.string.shelf_continue_listening))
        Column(modifier = Modifier.padding(horizontal = BookWaveLayout.ShelfGutter)) {
            Row(
                modifier = Modifier.fillMaxWidth().clickable(onClick = cover.open),
                horizontalArrangement = Arrangement.spacedBy(BookWaveLayout.ShelfCardGap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val coverWidth = if (design == BookWaveDesign.Editorial) {
                    BookWaveLayout.EditorialResumeCoverWidth
                } else {
                    BookWaveLayout.ResumeCoverWidth
                }
                BookCover(book, modifier = Modifier.width(coverWidth).then(cover.artwork), shape = RectangleShape)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = book.title,
                        style = design.bookTitle(
                            if (design == BookWaveDesign.Editorial) {
                                MaterialTheme.typography.headlineSmall
                            } else {
                                MaterialTheme.typography.titleMedium
                            },
                        ),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val author = book.authors.firstOrNull()
                    if (author != null) Text(text = author.name, style = MaterialTheme.typography.bodyMedium)
                    book.listeningProgress()?.let { progress ->
                        val remaining = (progress.duration - progress.position).coerceAtLeast(Duration.ZERO)
                        Text(
                            text = stringResource(R.string.shelf_remaining_time, remaining.readable()),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Button(onClick = { onBookPlaySelected(book.id) }, shape = MaterialTheme.shapes.small) {
                        Text(stringResource(R.string.player_resume))
                    }
                }
            }
            HorizontalDivider()
        }
        val moreBooks = books.drop(1)
        if (moreBooks.isNotEmpty()) {
            MoreListeningBooks(moreBooks, profileId, onBookSelected, onBookPlaySelected)
        }
    }
}

@Composable
private fun MoreListeningBooks(
    books: List<Book>,
    profileId: ProfileId?,
    onBookSelected: (LibraryItemId) -> Unit,
    onBookPlaySelected: (LibraryItemId) -> Unit,
) {
    val rowState = rememberLazyListState()
    LazyRow(
        state = rowState,
        contentPadding = PaddingValues(horizontal = BookWaveLayout.ShelfGutter),
        horizontalArrangement = Arrangement.spacedBy(BookWaveLayout.ShelfCardGap),
    ) {
        items(items = books, key = { it.id.value }) { book ->
            val cover = bookCoverLink(
                book,
                profileId,
                BookCoverSlot.ContinueCompact,
                isCoverCardFullyVisible(rowState, book.id),
                onBookSelected,
            )
            Row(
                modifier = Modifier.width(216.dp).clickable(onClick = cover.open),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BookCover(book, modifier = Modifier.width(44.dp).then(cover.artwork))
                Text(
                    text = book.title,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    minLines = 2,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                FilledIconButton(onClick = { onBookPlaySelected(book.id) }, shape = RectangleShape) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = stringResource(R.string.shelf_resume_book, book.title),
                    )
                }
            }
        }
    }
}

@Composable
private fun BookShelfRow(
    titleRes: Int,
    slot: BookCoverSlot,
    profileId: ProfileId?,
    books: List<Book>,
    onBookSelected: (LibraryItemId) -> Unit,
    onBookPlaySelected: (LibraryItemId) -> Unit,
    childMode: ChildModeSettings,
) {
    val rowState = rememberLazyListState()
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ShelfHeading(text = stringResource(titleRes))
        LazyRow(
            state = rowState,
            contentPadding = PaddingValues(horizontal = BookWaveLayout.ShelfGutter),
            horizontalArrangement = Arrangement.spacedBy(BookWaveLayout.ShelfCardGap),
        ) {
            // Reserve the readings strip across the shelf so titles start at the same baseline.
            val reserveStatus = books.any { it.progress?.isFinished == true || it.listeningProgress() != null }
            items(items = books, key = { it.id.value }) { book ->
                val artwork = bookCoverLink(
                    book,
                    profileId,
                    slot,
                    isCoverCardFullyVisible(rowState, book.id),
                    onBookSelected,
                )
                if (childMode.enabled) {
                    ChildModeBookCard(
                        book = book,
                        mode = childMode,
                        onOpenDetails = artwork.open,
                        onPlay = { onBookPlaySelected(book.id) },
                        coverModifier = artwork.artwork,
                    )
                    return@items
                }
                ShelfCard(
                    progress = book.listeningProgress()?.fractionComplete,
                    onClick = artwork.open,
                    modifier = Modifier.completedInnerEdge(
                        book.progress?.isFinished == true,
                        cornerRadius = BookWaveLayout.ShelfCardCorner,
                    ),
                    playLabel = stringResource(
                        if (book.listeningProgress() != null) {
                            R.string.shelf_resume_book
                        } else {
                            R.string.shelf_play_book
                        },
                        book.title,
                    ),
                    onPlay = { onBookPlaySelected(book.id) },
                    cover = {
                        BookCover(
                            book = book,
                            modifier = Modifier.fillMaxWidth().then(artwork.artwork),
                            shape = RectangleShape,
                        )
                    },
                    labels = { BookShelfLabels(book = book, reserveReadings = reserveStatus) },
                )
            }
        }
    }
}

@Composable
internal fun isCoverCardFullyVisible(state: LazyListState, id: LibraryItemId): Boolean {
    val visible by remember(state, id) {
        derivedStateOf {
            val layout = state.layoutInfo
            layout.visibleItemsInfo.any {
                it.key == id.value && it.offset >= layout.viewportStartOffset &&
                    it.offset + it.size <= layout.viewportEndOffset
            }
        }
    }
    return visible
}

@Composable
private fun SeriesShelfRow(
    entries: List<SeriesProgress>,
    onSeriesSelected: (SeriesId) -> Unit,
    onBookSelected: (LibraryItemId) -> Unit,
    onBookPlaySelected: (LibraryItemId) -> Unit,
    childMode: ChildModeSettings,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ShelfHeading(text = stringResource(R.string.shelf_continue_series))
        LazyRow(
            contentPadding = PaddingValues(horizontal = BookWaveLayout.ShelfGutter),
            horizontalArrangement = Arrangement.spacedBy(BookWaveLayout.ShelfCardGap),
        ) {
            items(items = entries, key = { it.series.id.value }) { entry ->
                if (childMode.enabled) {
                    ChildModeBookCard(
                        book = entry.nextBook,
                        mode = childMode,
                        onOpenDetails = { onBookSelected(entry.nextBook.id) },
                        onPlay = { onBookPlaySelected(entry.nextBook.id) },
                        seriesName = entry.series.name,
                    )
                    return@items
                }
                ShelfCard(
                    progress = entry.finishedCount.toFloat() / entry.bookCount.toFloat(),
                    onClick = { onSeriesSelected(entry.series.id) },
                    labels = {
                        SeriesShelfLabels(
                            title = entry.series.name,
                            subtitle = stringResource(
                                R.string.shelf_series_position,
                                entry.currentBookNumber,
                                entry.bookCount,
                            ),
                            detail = entry.nextBook.title,
                        )
                    },
                    // The next book's cover stands for the series. A series has no artwork of its own,
                    // and the book the user would actually start is the most useful thing to show.
                    cover = {
                        BookCover(
                            book = entry.nextBook,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RectangleShape,
                        )
                    },
                )
            }
        }
    }
}

/** LIB-003. The outer Home list scrolls between series and each shelf scrolls through books in order. */
@Composable
internal fun ChildModeSeriesShelf(shelf: SeriesShelf, mode: ChildModeSettings, actions: HomeActions) {
    Column {
        TextButton(
            onClick = { actions.onSeriesSelected(shelf.series.id) },
            modifier = Modifier.padding(horizontal = BookWaveLayout.ShelfGutter),
        ) {
            Text(shelf.series.name, style = MaterialTheme.typography.titleMedium)
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = BookWaveLayout.ShelfGutter),
            horizontalArrangement = Arrangement.spacedBy(BookWaveLayout.ShelfCardGap),
        ) {
            items(shelf.books, key = { it.id.value }) { book ->
                ChildModeBookCard(
                    book = book,
                    mode = mode,
                    onOpenDetails = { actions.onBookSelected(book.id) },
                    onPlay = { actions.onBookPlaySelected(book.id) },
                    seriesName = shelf.series.name,
                )
            }
        }
    }
}

@Composable
internal fun ChildModeBookCard(
    book: Book,
    mode: ChildModeSettings,
    onOpenDetails: () -> Unit,
    onPlay: () -> Unit,
    modifier: Modifier = Modifier,
    coverModifier: Modifier = Modifier,
    seriesName: String? = book.shelfSeriesName(),
) {
    val progress = book.listeningProgress()
    val readingInfo = mode.shows(ChildCardLabel.ReadingInfo)
    val titleVisible = mode.shows(ChildCardLabel.Title)
    val lines = listOfNotNull(
        book.title.takeIf { titleVisible },
        book.authors.firstOrNull()?.name?.takeIf { mode.shows(ChildCardLabel.Author) },
        seriesName?.takeIf { mode.shows(ChildCardLabel.Series) },
        if (readingInfo) childReadingLabel(book) else null,
    )
    val labels: (@Composable () -> Unit)? = if (lines.isEmpty()) {
        null
    } else {
        { lines.forEach { line -> Text(line, style = MaterialTheme.typography.bodyMedium, maxLines = 2) } }
    }
    val described = if (titleVisible) {
        modifier
    } else {
        modifier.semantics {
            contentDescription = (listOf(book.title) + lines).distinct().joinToString(", ")
        }
    }
    ShelfCard(
        progress = progress?.fractionComplete?.takeIf { readingInfo },
        onClick = null,
        labels = labels,
        modifier = described
            .completedInnerEdge(book.progress?.isFinished == true, cornerRadius = BookWaveLayout.ShelfCardCorner)
            .clip(LocalBookWaveDesign.current.surfaceShape(SHELF_CARD_SHAPE))
            .combinedClickable(
                role = Role.Button,
                onClickLabel = stringResource(
                    if (progress == null) R.string.shelf_play_book else R.string.shelf_resume_book,
                    book.title,
                ),
                onLongClickLabel = stringResource(R.string.book_details_title),
                onLongClick = onOpenDetails,
                onClick = onPlay,
            ),
        childCoverWidth = when (mode.coverSize) {
            ChildCoverSize.Medium -> 152.dp
            ChildCoverSize.Large -> 204.dp
            ChildCoverSize.ExtraLarge -> 248.dp
        },
        cover = {
            if (!titleVisible && LocalCoverUrls.current.forBook(book) == null) {
                Box(
                    Modifier.fillMaxWidth().aspectRatio(1f).padding(16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(book.title, style = MaterialTheme.typography.titleMedium, maxLines = 4)
                }
            } else {
                BookCover(book, modifier = Modifier.fillMaxWidth().then(coverModifier), shape = RectangleShape)
            }
        },
    )
}

@Composable
private fun childReadingLabel(book: Book): String? {
    if (book.progress?.isFinished == true) return stringResource(R.string.book_finished)
    val progress = book.listeningProgress() ?: return null
    return stringResource(
        R.string.shelf_remaining_time,
        (progress.duration - progress.position).coerceAtLeast(Duration.ZERO).readable(),
    )
}

/**
 * A fixed-width card, because a `LazyRow` of intrinsically sized cards jumps as it scrolls: each new
 * item measures its own title and the row's rhythm changes under the finger.
 *
 * The cover is a slot rather than a `Book`, because the series shelf shows the *next book's* cover for
 * a row whose subject is a series.
 */
@Composable
private fun ShelfCard(
    progress: Float?,
    onClick: (() -> Unit)?,
    labels: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier,
    playLabel: String? = null,
    onPlay: (() -> Unit)? = null,
    childCoverWidth: Dp? = null,
    cover: @Composable () -> Unit = {},
) {
    val appearance = LocalShelfCardAppearance.current
    val horizontal = childCoverWidth == null && appearance.textBesideCover
    val cardWidth = childCoverWidth ?: if (horizontal) BookWaveLayout.HorizontalShelfCardWidth else shelfCardWidth()
    val artwork: @Composable (Modifier) -> Unit = { coverModifier ->
        ShelfCover(progress, playLabel, onPlay, cover, modifier = coverModifier)
    }
    GlassCard(
        onClick = onClick,
        modifier = modifier.width(cardWidth),
        shape = SHELF_CARD_SHAPE,
        showBorder = appearance.bordersVisible,
    ) {
        if (horizontal) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                artwork(Modifier.width(BookWaveLayout.HorizontalShelfCoverWidth))
                if (labels != null) ShelfCardLabels(labels, modifier = Modifier.weight(1f))
            }
        } else {
            artwork(Modifier)
            if (labels != null) ShelfCardLabels(labels)
        }
    }
}

@Composable
private fun shelfCardWidth() = when (LocalBookWaveDesign.current) {
    BookWaveDesign.Classic -> BookWaveLayout.ShelfCardWidth
    BookWaveDesign.Editorial -> BookWaveLayout.EditorialShelfCardWidth
    BookWaveDesign.Minimal -> BookWaveLayout.MinimalShelfCardWidth
}

@Composable
private fun ShelfCardLabels(labels: @Composable () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        content = { labels() },
    )
}

@Composable
private fun ShelfCover(
    progress: Float?,
    playLabel: String?,
    onPlay: (() -> Unit)?,
    cover: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.fillMaxWidth()) {
        cover()
        if (onPlay != null && playLabel != null) {
            FilledIconButton(
                onClick = onPlay,
                shape = LocalBookWaveDesign.current.surfaceShape(RoundedCornerShape(50)),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp)
                    .size(PLAY_BUTTON_SIZE),
            ) {
                Icon(
                    imageVector = Icons.Filled.PlayArrow,
                    contentDescription = playLabel,
                    modifier = Modifier.size(PLAY_ICON_SIZE),
                )
            }
        }
        ShelfProgress(
            progress = progress,
            modifier = Modifier.align(Alignment.BottomStart),
        )
    }
}

/**
 * PRODUCT_SPEC LIB-002 / LIB-004 — a book card: where it is, who wrote it, what it is, what it is part of.
 *
 * ### The order, and why the author is first
 *
 * The owner asked for it, and the shelf is the reason it works. A shelf is browsed by *cover* — the
 * picture is what a listener recognises a book by — so the text beneath is not how they find the book, it
 * is how they place it. The author does that in one word where a title takes three, and on a shelf of
 * one writer it is the line that stops repeating and lets the titles do the distinguishing.
 *
 * Classic scrolls long book labels. Minimal and Editorial keep two lines for the book title and one for each
 * metadata row so a long title or a missing series does not change the card height.
 */
@Composable
private fun BookShelfLabels(book: Book, reserveReadings: Boolean) {
    if (reserveReadings) {
        val progress = book.listeningProgress()
        when {
            book.progress?.isFinished == true -> ReadingText(stringResource(R.string.book_finished))

            LocalBookWaveDesign.current.featuredResume -> {
                val remaining = progress?.let { (it.duration - it.position).coerceAtLeast(Duration.ZERO) }
                ReadingText(
                    text = remaining?.let {
                        stringResource(R.string.shelf_remaining_time, it.readable())
                    }.orEmpty(),
                )
            }

            else -> BookShelfReadings(progress = progress)
        }
    }
    // All three drawn whether or not there is anything to say, so a book with no author or no series is
    // the same height as one with both. A blank line costs what a filled one does.
    ShelfLine(
        text = book.authors.firstOrNull()?.name.orEmpty(),
        style = MaterialTheme.typography.bodySmall,
    )
    ShelfLine(text = book.title, style = MaterialTheme.typography.titleSmall, muted = false)
    ShelfLine(
        // The primary membership where the server names one. A book can be third in one series and first
        // in another, and `BookCard` makes the same choice for the same reason.
        text = book.shelfSeriesName().orEmpty(),
        style = MaterialTheme.typography.bodySmall,
    )
}

/**
 * PRODUCT_SPEC LIB-004 — how far in, as three readings across the card.
 *
 * Elapsed, percentage, remaining — left, middle, right, which is the order the owner asked for and also
 * the order they answer in: *where am I*, *how far is that*, *how much is left*. The bar above the row
 * says the same thing without a number; this is the number, for the listener deciding whether a book
 * fits the walk home.
 *
 * ### Three plain `Text`s, and **no** `contentDescription` on the row
 *
 * The first version of this gave the row one spoken sentence and silenced its three cells, which is the
 * trick the settings dropdowns use and is wrong here. A card is a *clickable* — `GlassCard` merges its
 * whole subtree into one node — so a description set anywhere inside it becomes the description of the
 * card, and Android reads a node's description **instead of** its text. The card would have announced
 * "1h 0m in, 25 per cent, 3h 0m left" and never said which book it was. A semantics dump found it before
 * a device could.
 *
 * So the readings stay ordinary text and merge into the card's own announcement after the author, title
 * and series, which is what the card already did with its two lines. The cost, stated rather than hidden:
 * read aloud, the three are bare values whose meaning comes from their order. Fixing that properly means
 * describing the whole card in one sentence, which is a bigger change than this one and would put every
 * string on the card in two places.
 *
 * Drawn blank rather than omitted when a book has not been started, because the shelf reserves this strip
 * for every card as soon as one book on it has been (PRODUCT_SPEC 4).
 */
@Composable
private fun BookShelfReadings(progress: MediaProgress?) {
    val remaining = progress
        ?.let { (it.duration - it.position).coerceAtLeast(Duration.ZERO) }
        ?.readable()
        .orEmpty()
    val percent = progress
        ?.let { stringResource(R.string.shelf_progress_percent, (it.fractionComplete * PERCENT).roundToInt()) }
        .orEmpty()
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        ReadingText(text = progress?.position?.readable().orEmpty())
        ReadingText(text = percent)
        ReadingText(text = remaining)
    }
}

/**
 * One of the three readings, or the space that holds its line open.
 *
 * `minLines = 1` does **not** reserve a line for an empty string — a semantics dump measured a blank cell
 * at 16px against a filled one's 36px, which put a started book's title 20dp below its neighbour's on the
 * same shelf. A single space has the font's own ascent and descent, so it reserves exactly what a reading
 * would and keeps doing so at every font scale, which a fixed `height` in dp would not.
 *
 * The blank is then cleared from the semantics tree: it is spacing, and a card that merges its subtree
 * into one announcement should not read an empty string as part of the book's name.
 */
@Composable
private fun ReadingText(text: String) {
    Text(
        text = text.ifEmpty { " " },
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        minLines = 1,
        maxLines = 1,
        overflow = TextOverflow.Clip,
        modifier = if (text.isEmpty()) Modifier.clearAndSetSemantics { } else Modifier,
    )
}

@Composable
private fun ShelfLine(text: String, style: TextStyle, muted: Boolean = true) {
    val design = LocalBookWaveDesign.current
    val sharp = design.sharpEdges
    val lines = if (sharp && !muted) 2 else 1
    Text(
        text = text.ifEmpty { " " },
        style = if (muted) style else design.bookTitle(style),
        color = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified,
        minLines = lines,
        maxLines = lines,
        overflow = if (sharp) TextOverflow.Ellipsis else TextOverflow.Clip,
        modifier = when {
            text.isEmpty() -> Modifier.clearAndSetSemantics { }
            sharp -> Modifier
            else -> Modifier.basicMarquee(iterations = Int.MAX_VALUE)
        },
    )
}

/** One line each for the series, its position, and the next book. */
@Composable
private fun SeriesShelfLabels(title: String, subtitle: String, detail: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
    Text(
        text = subtitle,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
    Text(
        text = detail,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/**
 * The book's progress, or `null` when it has not been started or is already finished.
 *
 * One definition rather than the `progress != null && !isFinished` pair spelled out at each of the four
 * places that used to ask: the play button's label, the bar, whether the shelf reserves the readings
 * strip, and the readings themselves. Four copies of a two-part condition is three chances to write it
 * with the wrong half.
 */
private fun Book.listeningProgress(): MediaProgress? = progress?.takeIf { !it.isFinished }

/** PRODUCT_SPEC LIB-003 — the series a general shelf names: the primary one, else the first. */
private fun Book.shelfSeriesName(): String? =
    (seriesMemberships.firstOrNull { it.isPrimary } ?: seriesMemberships.firstOrNull())?.series?.name

@Composable
private fun ShelfProgress(progress: Float?, modifier: Modifier = Modifier) {
    LinearProgressIndicator(
        progress = { progress ?: 0f },
        modifier = modifier.fillMaxWidth(),
        color = if (progress == null) Color.Transparent else ProgressIndicatorDefaults.linearColor,
        trackColor = if (progress == null) Color.Transparent else ProgressIndicatorDefaults.linearTrackColor,
    )
}

@Composable
private fun ShelfHeading(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        modifier = modifier.padding(horizontal = BookWaveLayout.ShelfGutter),
    )
}

/* PLAY-001 / PRODUCT_SPEC 21 — a full touch target even when the visible circle reads as an overlay. */

/**
 * The play control on a shelf card.
 *
 * Halved from 48.dp on request — at 48 it covered close to a third of a 160.dp card and read as the card's
 * subject rather than as an action on it.
 *
 * **40.dp is a floor, not a preference.** `AccessibilityAssertions.MINIMUM_VISUAL_TARGET` fails any
 * interactive node below it, and that assertion measures the node's own layout size rather than the
 * platform's expanded touch bounds. Going to a literal 24.dp would fail the accessibility net and, more to
 * the point, would be a genuinely small target on a card people tap one-handed while walking.
 *
 * So the *visible* shrink comes from the icon rather than the button: the filled circle stays at the
 * minimum a finger needs, and the glyph inside it halves, which is the change actually being asked for.
 * Giving the button a 24.dp body and a hidden 48.dp target was the other option and was rejected — the
 * invisible overhang would sit over the cover, and the device run has already found one defect where a
 * card's own click area swallowed a nested action.
 */
private val PLAY_BUTTON_SIZE = 40.dp

/** Half of the original 48.dp control, which is the size the button now reads as. */
private val PLAY_ICON_SIZE = 24.dp

/** A fraction as a whole number of per cent. */
private const val PERCENT = 100

private val SHELF_CARD_SHAPE = RoundedCornerShape(BookWaveLayout.ShelfCardCorner)
