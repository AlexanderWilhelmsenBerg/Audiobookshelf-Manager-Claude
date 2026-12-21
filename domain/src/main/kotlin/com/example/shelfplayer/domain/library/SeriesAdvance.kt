package com.example.shelfplayer.domain.library

import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.library.Book
import kotlin.time.Duration

/** PLAY-003 / SET-002. A null override preserves the ordinary session resume point. */
data class SeriesAdvance(val book: Book, val startAt: Duration?) {
    fun matches(other: SeriesAdvance?): Boolean = other != null && book.id == other.book.id && startAt == other.startAt
}

fun seriesAdvance(
    books: List<Book>,
    current: LibraryItemId,
    childMode: Boolean,
    autoAdvance: Boolean,
): SeriesAdvance? {
    if (!childMode && !autoAdvance) return null
    val next = nextInSeries(books, current, skipFinished = !childMode) ?: return null
    return SeriesAdvance(next, startAt = if (childMode) Duration.ZERO else null)
}
