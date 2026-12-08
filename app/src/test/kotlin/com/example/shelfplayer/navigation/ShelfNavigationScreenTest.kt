package com.example.shelfplayer.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The optional cover origin must survive navigation without changing ordinary Book links or Back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ShelfNavigationScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `the screens stay in place during the cover transition in both directions`() {
        val controller = render()
        val listLeft = compose.onNodeWithText("Books").getUnclippedBoundsInRoot().left
        compose.mainClock.autoAdvance = false

        compose.runOnIdle {
            val origin = checkNotNull(controller.currentBackStackEntry).id
            controller.navigate(ShelfDestinations.bookFromCover(BOOK, origin, PROFILE, BookCoverSlot.Recent))
        }
        compose.mainClock.advanceTimeBy(64)
        val enteringLeft = compose.onNodeWithText("Back to books").getUnclippedBoundsInRoot().left
        compose.mainClock.autoAdvance = true
        val detailsLeft = compose.onNodeWithText("Back to books").getUnclippedBoundsInRoot().left
        assertEquals(detailsLeft, enteringLeft, "the detail background should fade in at its final position")

        compose.mainClock.autoAdvance = false
        compose.runOnIdle { controller.popBackStack() }
        compose.mainClock.advanceTimeBy(64)
        assertEquals(listLeft, compose.onNodeWithText("Books").getUnclippedBoundsInRoot().left)
    }

    @Test
    fun `Book details retains the exact Home shelf and falls back for ordinary links`() {
        val controller = render()
        var origin = ""
        compose.runOnIdle {
            origin = checkNotNull(controller.currentBackStackEntry).id
            controller.navigate(ShelfDestinations.bookFromCover(BOOK, origin, PROFILE, BookCoverSlot.ListenAgain))
        }
        compose.runOnIdle {
            val arguments = checkNotNull(controller.currentBackStackEntry?.arguments)
            assertEquals(BOOK.value, arguments.getString(ShelfDestinations.ARG_BOOK_ID))
            assertEquals(origin, arguments.getString(ShelfDestinations.ARG_COVER_ENTRY))
            assertEquals(PROFILE.value, arguments.getString(ShelfDestinations.ARG_COVER_PROFILE))
            assertEquals(BookCoverSlot.ListenAgain, controller.currentBackStackEntry?.bookCoverSlot())
        }
        compose.onNodeWithText("Back to books").performClick()
        compose.runOnIdle {
            assertEquals(origin, controller.currentBackStackEntry?.id)
        }

        compose.runOnIdle { controller.navigate(ShelfDestinations.book(BOOK)) }
        compose.runOnIdle {
            val arguments = checkNotNull(controller.currentBackStackEntry?.arguments)
            assertEquals(BOOK.value, arguments.getString(ShelfDestinations.ARG_BOOK_ID))
            assertNull(arguments.getString(ShelfDestinations.ARG_COVER_ENTRY))
            assertNull(arguments.getString(ShelfDestinations.ARG_COVER_PROFILE))
            assertNull(controller.currentBackStackEntry?.bookCoverSlot())
        }
    }

    private fun render(): NavHostController {
        lateinit var controller: NavHostController
        compose.setContent {
            controller = rememberNavController()
            ShelfAnimatedNavHost(controller, ShelfDestinations.HOME) {
                composable(ShelfDestinations.HOME) {
                    Box(Modifier.fillMaxSize()) { Text("Books") }
                }
                composable(ShelfDestinations.BOOK, arguments = ShelfDestinations.bookArguments) {
                    Box(Modifier.fillMaxSize()) {
                        Button(onClick = { controller.navigateUp() }) { Text("Back to books") }
                    }
                }
            }
        }
        compose.waitForIdle()
        return controller
    }

    private companion object {
        val BOOK = LibraryItemId("book-one")
        val PROFILE = ProfileId("listener-one")
    }
}
