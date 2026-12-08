package com.example.shelfplayer.navigation

import android.animation.ValueAnimator
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.navigation.NavBackStackEntry
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.ServerId
import com.example.shelfplayer.core.model.library.Book
import com.example.shelfplayer.feature.browse.LocalCoverUrls
import com.example.shelfplayer.ui.LocalSharedCoverAnimationEnabled
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

private const val UTILITY_MILLIS = 140
private const val DETAIL_MILLIS = 200
private const val SHARED_COVER_MILLIS = 300
private const val COVER_MILLIS_PER_DP = 0.24f
internal const val COVER_MAX_MILLIS = 420
internal const val DETAIL_TRAVEL = 10
internal const val BACKGROUND_TRAVEL = 20

internal enum class ShelfRouteMotion(val durationMillis: Int) {
    Utility(UTILITY_MILLIS),
    Detail(DETAIL_MILLIS),
    SharedCover(SHARED_COVER_MILLIS),
}

/** The shared artwork moves in the overlay while the two screens crossfade in place. */
internal fun shelfRouteMotion(
    source: NavBackStackEntry,
    destination: NavBackStackEntry,
    sharedCoverAnimationEnabled: Boolean,
): ShelfRouteMotion {
    val route = destination.destination.route
    val arguments = destination.arguments
    return when {
        sharedCoverAnimationEnabled &&
            route == ShelfDestinations.BOOK &&
            source.destination.route == ShelfDestinations.HOME &&
            arguments != null &&
            arguments.getString(ShelfDestinations.ARG_COVER_ENTRY) == source.id &&
            arguments.getString(ShelfDestinations.ARG_COVER_PROFILE) != null &&
            destination.bookCoverSlot() != null -> ShelfRouteMotion.SharedCover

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

internal enum class BookCoverSlot {
    FlatList,
    ContinueShelf,
    ContinueFeatured,
    ContinueCompact,
    Recent,
    ListenAgain,
    Discover,
}

internal fun NavBackStackEntry.bookCoverSlot(): BookCoverSlot? =
    BookCoverSlot.entries.firstOrNull { it.name == arguments?.getString(ShelfDestinations.ARG_COVER_SLOT) }

/** The furthest-moving corner accounts for both travel and the change in cover size. */
internal fun coverDurationMillis(from: Rect, to: Rect, density: Float): Int {
    val dx = maxOf(abs(to.left - from.left), abs(to.right - from.right))
    val dy = maxOf(abs(to.top - from.top), abs(to.bottom - from.bottom))
    val travelDp = hypot(dx, dy) / density
    return (SHARED_COVER_MILLIS + travelDp * COVER_MILLIS_PER_DP).roundToInt().coerceAtMost(COVER_MAX_MILLIS)
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun coverBoundsTransform(): BoundsTransform {
    val density = LocalDensity.current.density
    return remember(density) {
        BoundsTransform { from, to ->
            tween(coverDurationMillis(from, to, density), easing = FastOutSlowInEasing)
        }
    }
}

@Composable
internal fun Modifier.sharedBookCover(book: Book, profileId: ProfileId?): Modifier {
    val motion = LocalBookCoverMotion.current ?: return this
    return with(motion) { shareArtwork(book, profileId) }
}

internal data class BookCoverLink(val artwork: Modifier, val open: () -> Unit)

@Composable
internal fun bookCoverLink(
    book: Book,
    profileId: ProfileId?,
    slot: BookCoverSlot,
    isVisible: Boolean,
    onOpen: (LibraryItemId) -> Unit,
): BookCoverLink {
    val motion = LocalBookCoverMotion.current
    if (isVisible && profileId != null && motion != null) {
        val openFromCover = motion.openFromCover
        if (openFromCover != null) {
            val artwork = with(motion) { Modifier.shareArtwork(book, profileId, slot) }
            if (artwork != Modifier) return BookCoverLink(artwork) { openFromCover(book.id, profileId, slot) }
        }
    }
    return BookCoverLink(Modifier) { onOpen(book.id) }
}

/** Artwork only. The identity is bound to an exact Home entry, shelf, profile, server, and book. */
@OptIn(ExperimentalSharedTransitionApi::class)
internal class BookCoverMotion(
    private val shared: SharedTransitionScope,
    private val visibility: AnimatedVisibilityScope,
    private val originEntry: String,
    private val expectedProfile: ProfileId? = null,
    private val destinationSlot: BookCoverSlot? = null,
    val openFromCover: ((LibraryItemId, ProfileId, BookCoverSlot) -> Unit)? = null,
) {
    @Composable
    fun Modifier.shareArtwork(book: Book, profileId: ProfileId?, slot: BookCoverSlot? = destinationSlot): Modifier {
        if (!LocalSharedCoverAnimationEnabled.current) return this
        if (!ValueAnimator.areAnimatorsEnabled() || profileId == null || LocalCoverUrls.current.forBook(book) == null) {
            return this
        }
        if (slot == null || (expectedProfile != null && profileId != expectedProfile)) return this
        return with(shared) {
            this@shareArtwork.sharedElement(
                sharedContentState = rememberSharedContentState(
                    CoverKey(originEntry, slot, profileId, book.serverId, book.id),
                ),
                animatedVisibilityScope = visibility,
                boundsTransform = coverBoundsTransform(),
            )
        }
    }
}

private data class CoverKey(
    val originEntry: String,
    val slot: BookCoverSlot,
    val profileId: ProfileId,
    val serverId: ServerId,
    val bookId: LibraryItemId,
)
