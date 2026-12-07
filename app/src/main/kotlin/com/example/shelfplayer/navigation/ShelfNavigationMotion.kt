package com.example.shelfplayer.navigation

import android.animation.ValueAnimator
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.ServerId
import com.example.shelfplayer.core.model.library.Book

private const val UTILITY_MILLIS = 140
private const val DETAIL_MILLIS = 200
internal const val DETAIL_TRAVEL = 10
internal const val BACKGROUND_TRAVEL = 20

internal fun String?.isShelfDetailDestination(): Boolean = when (this) {
    ShelfDestinations.BOOK, ShelfDestinations.AUTHOR, ShelfDestinations.SERIES, ShelfDestinations.EDIT_METADATA -> true
    else -> false
}

internal fun shelfRouteEnter(isDetail: Boolean, direction: Int, divisor: Int): EnterTransition {
    if (!ValueAnimator.areAnimatorsEnabled()) return EnterTransition.None
    val fade = fadeIn(tween(if (isDetail) DETAIL_MILLIS else UTILITY_MILLIS))
    return if (isDetail) {
        fade + slideInHorizontally(tween(DETAIL_MILLIS)) { width -> width * direction / divisor }
    } else {
        fade
    }
}

internal fun shelfRouteExit(isDetail: Boolean, direction: Int, divisor: Int): ExitTransition {
    if (!ValueAnimator.areAnimatorsEnabled()) return ExitTransition.None
    val fade = fadeOut(tween(if (isDetail) DETAIL_MILLIS else UTILITY_MILLIS))
    return if (isDetail) {
        fade + slideOutHorizontally(tween(DETAIL_MILLIS)) { width -> width * direction / divisor }
    } else {
        fade
    }
}

internal val LocalBookCoverMotion = staticCompositionLocalOf<BookCoverMotion?> { null }

@Composable
internal fun Modifier.sharedBookCover(book: Book, profileId: ProfileId?): Modifier {
    val motion = LocalBookCoverMotion.current ?: return this
    return with(motion) { shareArtwork(book, profileId) }
}

/** Artwork only. The identity is bound to an exact Home entry, profile, server, and book. */
@OptIn(ExperimentalSharedTransitionApi::class)
internal class BookCoverMotion(
    private val shared: SharedTransitionScope,
    private val visibility: AnimatedVisibilityScope,
    private val originEntry: String,
    private val expectedProfile: ProfileId? = null,
    val openFromList: ((LibraryItemId, ProfileId) -> Unit)? = null,
) {
    @Composable
    fun Modifier.shareArtwork(book: Book, profileId: ProfileId?): Modifier {
        if (!ValueAnimator.areAnimatorsEnabled() || book.coverPath.isNullOrBlank() || profileId == null) {
            return this
        }
        if (expectedProfile != null && profileId != expectedProfile) return this
        return with(shared) {
            this@shareArtwork.sharedElement(
                sharedContentState = rememberSharedContentState(
                    CoverKey(originEntry, profileId, book.serverId, book.id),
                ),
                animatedVisibilityScope = visibility,
                boundsTransform = { _, _ -> tween(DETAIL_MILLIS) },
            )
        }
    }
}

private data class CoverKey(
    val originEntry: String,
    val profileId: ProfileId,
    val serverId: ServerId,
    val bookId: LibraryItemId,
)
