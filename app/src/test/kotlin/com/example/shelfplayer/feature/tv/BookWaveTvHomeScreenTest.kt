package com.example.shelfplayer.feature.tv

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import com.example.shelfplayer.BuildConfig
import com.example.shelfplayer.R
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.domain.library.HomeShelves
import com.example.shelfplayer.feature.home.book
import com.example.shelfplayer.playback.PlaybackUiState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television")
class BookWaveTvHomeScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `permanent away control discloses the relay and defaults the TV remote to cancel`() {
        var decision: Boolean? = null
        compose.setContent {
            MaterialTheme(colorScheme = androidx.compose.material3.darkColorScheme()) {
                BookWaveTvPairingScreen(
                    TvPairingScreenState.Approval(true, "123456"),
                    {},
                    {},
                    receivingBook = true,
                    onDecision = { decision = it },
                )
            }
        }
        compose.onNodeWithText(label(R.string.tv_remote_privacy)).assertExists()
        compose.onNodeWithText("123456").assertExists()
        compose.recordTvScreen("tv-approve")
        compose.onNodeWithText(label(R.string.tv_pair_cancel)).assertIsFocused().performKeyInput {
            pressKey(Key.DirectionRight)
        }
        compose.onNodeWithText(label(R.string.tv_remote_allow)).assertIsFocused().performKeyInput {
            pressKey(Key.DirectionCenter)
        }
        assertEquals(true, decision)
    }

    @Test
    fun `only new TV playback opens the player and buffering does not reopen it after Back`() {
        var requests = 0
        var state by mutableStateOf(PlaybackUiState.Idle.copy(bookId = LibraryItemId("first")))
        compose.setContent { TvPlayerOnPlay(state) { requests++ } }
        compose.runOnIdle { assertEquals(0, requests) }
        compose.runOnIdle { state = state.copy(isResumePlaceholder = true, playWhenReady = true) }
        compose.runOnIdle { assertEquals(0, requests) }
        compose.runOnIdle { state = state.copy(isResumePlaceholder = false, isPlaying = true) }
        val expected = if (BuildConfig.BOOKWAVE_COMPANION) 0 else 1
        compose.runOnIdle { assertEquals(expected, requests) }
        compose.runOnIdle { state = state.copy(isPlaying = false, isLoading = true, position = 2.seconds) }
        compose.runOnIdle { assertEquals(expected, requests) }
        compose.runOnIdle { state = state.copy(isPlaying = true, isLoading = false, bookId = LibraryItemId("next")) }
        compose.runOnIdle { assertEquals(expected * 2, requests) }
    }

    @Test
    fun `the TV can accept a book without entering the sign in flow`() {
        var receive = 0
        compose.setContent {
            MaterialTheme {
                TvLibraryHome(library(HomeShelves.Empty), false, {}, {}, onReceiveBook = { receive++ })
            }
        }
        compose.onNodeWithText(label(R.string.tv_open_library)).performKeyInput { pressKey(Key.DirectionLeft) }
        compose.onNodeWithText(label(R.string.listen_receive_title)).assertIsFocused().performKeyInput {
            pressKey(Key.DirectionCenter)
        }
        assertEquals(1, receive)
    }

    @Test
    fun `the first remote center press plays the featured book`() {
        val featured = book()
        val selected = mutableListOf<LibraryItemId>()
        compose.setContent {
            MaterialTheme {
                TvLibraryHome(
                    library = library(HomeShelves.Empty.copy(recentlyAdded = listOf(featured))),
                    showPlaybackFailure = false,
                    onPlay = { selected += it.id },
                    onOpenLibrary = {},
                )
            }
        }

        compose.onNodeWithText(label(R.string.player_play)).assertIsFocused().performKeyInput {
            pressKey(Key.DirectionCenter)
        }
        assertEquals(listOf(featured.id), selected)
    }

    @Test
    fun `an empty TV shelf focuses the entry that opens the library`() {
        var opened = 0
        compose.setContent {
            MaterialTheme {
                TvLibraryHome(
                    library = library(HomeShelves.Empty),
                    showPlaybackFailure = false,
                    onPlay = {},
                    onOpenLibrary = { opened++ },
                )
            }
        }

        compose.onNodeWithText(label(R.string.tv_open_library)).assertIsFocused().performKeyInput {
            pressKey(Key.DirectionCenter)
        }
        assertEquals(1, opened)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `the TV remote can start phone pairing or move right to manual sign-in`() {
        var pairRequests = 0
        var signIns = 0
        compose.setContent {
            MaterialTheme {
                TvSignInHome(onPairWithPhone = { pairRequests++ }, onSignIn = { signIns++ })
            }
        }

        compose.onNodeWithText(label(R.string.tv_pair_title)).assertIsFocused().performKeyInput {
            pressKey(Key.DirectionCenter)
            pressKey(Key.DirectionRight)
        }
        compose.onNodeWithText(label(R.string.sign_in_title)).assertIsFocused().performKeyInput {
            pressKey(Key.DirectionCenter)
        }
        assertEquals(1, pairRequests)
        assertEquals(1, signIns)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `expiry removes the QR and lets the TV remote request a new code`() {
        val code = "012345"
        var state: TvPairingScreenState by mutableStateOf(TvPairingScreenState.Ready(ImageBitmap(16, 16), code))
        var retries = 0
        compose.setContent {
            MaterialTheme {
                BookWaveTvPairingScreen(state = state, onRetry = { retries++ }, onCancel = {})
            }
        }

        compose.onNodeWithContentDescription(label(R.string.tv_pair_qr_description)).assertExists()
        compose.onNodeWithText(code).assertExists()
        compose.runOnIdle { state = TvPairingScreenState.Expired }

        compose.onNodeWithContentDescription(label(R.string.tv_pair_qr_description)).assertDoesNotExist()
        compose.onNodeWithText(code).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.tv_pair_new_code)).assertIsFocused().performKeyInput {
            pressKey(Key.DirectionCenter)
        }
        assertEquals(1, retries)
    }

    private fun library(shelves: HomeShelves) = TvHomeState.Library(
        profileId = ProfileId("tv-listener"),
        shelves = shelves,
        nowPlaying = null,
        playback = null,
    )

    private fun label(id: Int) = RuntimeEnvironment.getApplication().getString(id)
}
