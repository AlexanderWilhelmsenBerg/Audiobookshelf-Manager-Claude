package com.example.shelfplayer.feature.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.semantics.clearAndSetSemantics

/** PLAY-001. Keep the shelf mounted so collapsing the player preserves navigation and scroll. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun SharedTransitionScope.PlayerLayers(
    visible: Boolean,
    coverKey: PlayerCoverKey?,
    onExpand: () -> Unit,
    onCollapse: () -> Unit,
    shelf: @Composable BoxScope.(miniCover: Modifier, expand: () -> Unit) -> Unit,
    fullPlayer: @Composable (onPredictiveCollapse: () -> Unit) -> Unit,
) {
    val visibility = remember { MutableTransitionState(false) }.apply { targetState = visible }
    // The exiting player still covers the shelf. Keep its controls out of TalkBack and D-pad focus.
    val overlayComposed = visibility.currentState || visibility.targetState
    val handoff = rememberPlayerCoverHandoff(overlayComposed)
    val sharedKey = handoff.matchingKey(coverKey)
    val shelfModifier = if (overlayComposed) {
        Modifier.clearAndSetSemantics { }.focusProperties { canFocus = false }
    } else {
        Modifier
    }
    Box(Modifier.fillMaxSize().then(shelfModifier)) {
        val cover = Modifier.sharedPlayerCover(
            this@PlayerLayers,
            coverKey,
            visible = handoff.miniCoverVisible(coverKey, visible),
        )
        shelf(cover) {
            handoff.origin = coverKey
            onExpand()
        }
    }

    AnimatedVisibility(
        visibleState = visibility,
        modifier = Modifier.fillMaxSize(),
        enter = playerOverlayEnter(sharedCover = sharedKey != null),
        exit = playerOverlayExit(sharedCover = sharedKey != null),
    ) {
        CompositionLocalProvider(
            LocalPlayerCoverArtwork provides Modifier.sharedPlayerCover(this@PlayerLayers, sharedKey, visible),
        ) {
            fullPlayer {
                // The predictive gesture has already moved the artwork offscreen.
                handoff.origin = null
                onCollapse()
            }
        }
    }
}
