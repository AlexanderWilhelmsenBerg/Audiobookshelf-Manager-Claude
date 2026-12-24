package com.example.shelfplayer.feature.player

import android.animation.ValueAnimator
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.feature.browse.CoverImage
import com.example.shelfplayer.feature.browse.LocalCoverUrls
import com.example.shelfplayer.feature.browse.LocalPhoneCovers
import com.example.shelfplayer.navigation.COVER_MAX_MILLIS
import com.example.shelfplayer.navigation.coverBoundsTransform
import com.example.shelfplayer.playback.PlaybackUiState

internal val LocalPlayerCoverArtwork = compositionLocalOf<Modifier> { Modifier }

/** PLAY-001 — keep local session artwork first. A download may have completed without a cover. */
@Composable
internal fun PlayerCoverImage(state: PlaybackUiState, iconSize: Dp, modifier: Modifier) {
    val owner = state.ownerProfileId
    val item = state.bookId
    key(owner, item) {
        CoverImage(state.artworkUri, iconSize, modifier) {
            val covers = LocalPhoneCovers.current
            if (covers == null || owner == null || item == null) return@CoverImage null
            val book by remember(covers, owner, item) { covers.catalogue(owner, item) }
                .collectAsStateWithLifecycle(initialValue = null)
            book?.let(LocalCoverUrls.current::forBook)
        }
    }
}

internal data class PlayerCoverKey(val profileId: ProfileId, val bookId: LibraryItemId, val artworkUri: String) {
    // Compose can use shared-element keys as animation labels.
    override fun toString(): String = "Player cover"
}

@Composable
internal fun rememberPlayerCoverHandoff(isOverlayComposed: Boolean): PlayerCoverHandoff {
    val handoff = remember { PlayerCoverHandoff() }
    LaunchedEffect(isOverlayComposed) {
        if (!isOverlayComposed) handoff.origin = null
    }
    return handoff
}

internal class PlayerCoverHandoff {
    var origin by mutableStateOf<PlayerCoverKey?>(null)

    fun matchingKey(current: PlayerCoverKey?): PlayerCoverKey? =
        current?.takeIf { it == origin && ValueAnimator.areAnimatorsEnabled() }

    fun miniCoverVisible(current: PlayerCoverKey?, expanded: Boolean): Boolean =
        !expanded || matchingKey(current) == null
}

internal fun PlaybackUiState.playerCoverKey(sharedCoverAnimationEnabled: Boolean): PlayerCoverKey? {
    val profileId = ownerProfileId?.takeIf { sharedCoverAnimationEnabled } ?: return null
    val itemId = bookId ?: return null
    val artwork = artworkUri?.takeIf { it.isNotBlank() } ?: return null
    return PlayerCoverKey(profileId, itemId, artwork)
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun Modifier.sharedPlayerCover(
    scope: SharedTransitionScope,
    key: PlayerCoverKey?,
    visible: Boolean,
): Modifier {
    if (key == null || !ValueAnimator.areAnimatorsEnabled()) return this
    return with(scope) {
        this@sharedPlayerCover.sharedElementWithCallerManagedVisibility(
            sharedContentState = rememberSharedContentState(key),
            visible = visible,
            boundsTransform = coverBoundsTransform(),
        )
    }
}

internal fun playerOverlayEnter(sharedCover: Boolean): EnterTransition = when {
    !ValueAnimator.areAnimatorsEnabled() -> EnterTransition.None

    sharedCover -> fadeIn(animationSpec = PlayerMotion.largeEnter())

    else -> slideInVertically(
        initialOffsetY = { height -> height },
        animationSpec = PlayerMotion.largeEnter(),
    ) + fadeIn(animationSpec = PlayerMotion.largeEnter())
}

internal fun playerOverlayExit(sharedCover: Boolean): ExitTransition = when {
    !ValueAnimator.areAnimatorsEnabled() -> ExitTransition.None

    // Keep the outgoing artwork composed for the full bounds animation on the way to the mini player.
    sharedCover -> fadeOut(animationSpec = tween(COVER_MAX_MILLIS))

    else -> slideOutVertically(
        targetOffsetY = { height -> height },
        animationSpec = PlayerMotion.largeExit(),
    ) + fadeOut(animationSpec = PlayerMotion.largeExit())
}
