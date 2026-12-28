package com.example.shelfplayer.feature.player

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.playback.PlaybackUiState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalSharedTransitionApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h840dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlayerCoverMotionScreenTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var expandPlayer: () -> Unit

    @Test
    fun `artwork stays in the shared overlay beyond the player fade and returns on collapse`() {
        val expanded = mutableStateOf(false)
        val coverScope = render(expanded, sharedCoverAnimationEnabled = true)
        compose.mainClock.autoAdvance = false

        compose.runOnIdle { expandPlayer() }
        advanceFrames(19)
        compose.runOnIdle { assertTrue(coverScope.isTransitionActive, "the long cover movement is still running") }
        advanceFrames(13)
        compose.runOnIdle { assertFalse(coverScope.isTransitionActive) }

        compose.runOnIdle { expanded.value = false }
        advanceFrames(19)
        compose.runOnIdle { assertTrue(coverScope.isTransitionActive, "the cover returns to the mini player") }
        advanceFrames(13)
        compose.runOnIdle { assertFalse(coverScope.isTransitionActive) }
    }

    @Test
    fun `with shared covers off the full player opens without moving the artwork between players`() {
        val expanded = mutableStateOf(false)
        val coverScope = render(expanded, sharedCoverAnimationEnabled = false)
        compose.mainClock.autoAdvance = false

        compose.runOnIdle { expandPlayer() }
        advanceFrames(5)
        compose.runOnIdle { assertFalse(coverScope.isTransitionActive) }
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("player-artwork").assertIsDisplayed()
    }

    @Test
    fun `shelf stays hidden from accessibility through the player exit animation`() {
        val expanded = mutableStateOf(false)
        render(expanded, sharedCoverAnimationEnabled = false)
        compose.onNodeWithTag("shelf").assertIsDisplayed()
        compose.runOnIdle { expandPlayer() }
        compose.onNodeWithTag("player-artwork").assertIsDisplayed()
        compose.onNodeWithTag("shelf").assertDoesNotExist()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { expanded.value = false }
        advanceFrames(2)
        compose.onNodeWithTag("shelf").assertDoesNotExist()
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("shelf").assertIsDisplayed()
    }

    private fun render(expanded: MutableState<Boolean>, sharedCoverAnimationEnabled: Boolean): SharedTransitionScope {
        val playback = PlaybackUiState.Idle.copy(
            bookId = LibraryItemId("book"),
            ownerProfileId = ProfileId("listener"),
            artworkUri = "artwork",
        )
        val key = playback.playerCoverKey(sharedCoverAnimationEnabled)
        lateinit var coverScope: SharedTransitionScope
        compose.setContent {
            SharedTransitionLayout(Modifier.fillMaxSize()) {
                coverScope = this
                PlayerLayers(
                    visible = expanded.value,
                    coverKey = key,
                    onExpand = { expanded.value = true },
                    onCollapse = { expanded.value = false },
                    shelf = { miniCover, expand ->
                        expandPlayer = expand
                        Box(Modifier.align(Alignment.BottomStart).size(46.dp).testTag("shelf").then(miniCover))
                    },
                    fullPlayer = {
                        Box(Modifier.fillMaxSize()) {
                            Box(
                                Modifier.size(220.dp)
                                    .testTag("player-artwork")
                                    .then(LocalPlayerCoverArtwork.current),
                            )
                        }
                    },
                )
            }
        }
        compose.waitForIdle()
        return coverScope
    }

    private fun advanceFrames(count: Int) = repeat(count) {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }
}
