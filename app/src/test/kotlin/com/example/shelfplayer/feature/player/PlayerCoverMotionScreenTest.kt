package com.example.shelfplayer.feature.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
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

    @Test
    fun `artwork stays in the shared overlay beyond the player fade and returns on collapse`() {
        val expanded = mutableStateOf(false)
        val key = PlayerCoverKey(ProfileId("listener"), LibraryItemId("book"), "artwork")
        lateinit var coverScope: SharedTransitionScope
        compose.setContent {
            SharedTransitionLayout(Modifier.fillMaxSize()) {
                coverScope = this
                Box(Modifier.fillMaxSize()) {
                    Box(
                        Modifier.align(Alignment.BottomStart)
                            .size(46.dp)
                            .sharedPlayerCover(this@SharedTransitionLayout, key, visible = !expanded.value),
                    )
                    AnimatedVisibility(
                        visible = expanded.value,
                        modifier = Modifier.fillMaxSize(),
                        enter = playerOverlayEnter(sharedCover = true),
                        exit = playerOverlayExit(sharedCover = true),
                    ) {
                        Box(Modifier.fillMaxSize()) {
                            Box(
                                Modifier.size(220.dp)
                                    .sharedPlayerCover(this@SharedTransitionLayout, key, visible = expanded.value),
                            )
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false

        compose.runOnIdle { expanded.value = true }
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

    private fun advanceFrames(count: Int) = repeat(count) {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }
}
