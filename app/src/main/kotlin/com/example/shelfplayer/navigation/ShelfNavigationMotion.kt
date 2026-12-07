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
import androidx.navigation.NavBackStackEntry
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.ServerId
import com.example.shelfplayer.core.model.library.Book

private const val UTILITY_MILLIS = 140
private const val DETAIL_MILLIS = 200
private const val SHARED_COVER_MILLIS = 300
internal const val DETAIL_TRAVEL = 10
internal const val BACKGROUND_TRAVEL = 20

internal enum class ShelfRouteMotion(val durationMillis: Int) {
    Utility(UTILITY_MILLIS),
    Detail(DETAIL_MILLIS),
    SharedCover(SHARED_COVER_MILLIS),
}

/** The shared artwork moves in the overlay while the two screens crossfade in place. */
internal fun shelfRouteMotion(source: NavBackStackEntry, destination: NavBackStackEntry): ShelfRouteMotion {
    val route = destination.destination.route
    val arguments = destination.arguments
    return when {
        route == ShelfDestinations.BOOK &&
            source.destination.route == ShelfDestinations.HOME &&
            arguments != null &&
            arguments.getString(ShelfDestinations.ARG_COVER_ENTRY) == source.id &&
            arguments.getString(ShelfDestinations.ARG_COVER_PROFILE) != null -> ShelfRouteMotion.SharedCover

        route == ShelfDestinations.BOOK ||
            route == ShelfDestinations.AUTHOR ||
            route == ShelfDestinations.SERIES ||
            route == ShelfDestinations.EDIT_METADATA -> ShelfRouteMotion.Detail

        else -> ShelfRouteMotion.Utility
    }
}

internal fun ShelfRouteMotion.enter(direction: Int, divisor: Int): EnterTransition {
    if (!ValueAnimator.areAnimatorsEnabled()) return EnterTransition.None
    val fade = fadeIn(tween(durationMillis))
    return if (this == ShelfRouteMotion.Detail) {
        fade + slideInHorizontally(tween(durationMillis)) { width -> width * direction / divisor }
    } else {
        fade
    }
}

internal fun ShelfRouteMotion.exit(direction: Int, divisor: Int): ExitTransition {
    if (!ValueAnimator.areAnimatorsEnabled()) return ExitTransition.None
    val fade = fadeOut(tween(durationMillis))
    return if (this == ShelfRouteMotion.Detail) {
        fade + slideOutHorizontally(tween(durationMillis)) { width -> width * direction / divisor }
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
                boundsTransform = { _, _ -> tween(SHARED_COVER_MILLIS) },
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
