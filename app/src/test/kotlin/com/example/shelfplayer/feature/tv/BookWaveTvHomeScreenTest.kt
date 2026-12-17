package com.example.shelfplayer.feature.tv

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import com.example.shelfplayer.R
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.domain.library.HomeShelves
import com.example.shelfplayer.feature.home.book
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television")
class BookWaveTvHomeScreenTest {
    @get:Rule
    val compose = createComposeRule()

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

    private fun library(shelves: HomeShelves) = TvHomeState.Library(
        profileId = ProfileId("tv-listener"),
        shelves = shelves,
        nowPlaying = null,
        playback = null,
    )

    private fun label(id: Int) = RuntimeEnvironment.getApplication().getString(id)
}
