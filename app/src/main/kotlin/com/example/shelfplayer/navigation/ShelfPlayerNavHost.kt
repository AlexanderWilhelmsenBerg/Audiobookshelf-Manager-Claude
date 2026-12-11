package com.example.shelfplayer.navigation

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.shelfplayer.BuildConfig
import com.example.shelfplayer.companion.CompanionLinkedProfile
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.feature.author.AuthorRoute
import com.example.shelfplayer.feature.book.BookRoute
import com.example.shelfplayer.feature.downloads.DownloadsRoute
import com.example.shelfplayer.feature.home.HomeRoute
import com.example.shelfplayer.feature.loopbound.LoopboundRoute
import com.example.shelfplayer.feature.metadata.EditMetadataScreen
import com.example.shelfplayer.feature.onboarding.SignInRoute
import com.example.shelfplayer.feature.onboarding.SignInViewModel
import com.example.shelfplayer.feature.profiles.ProfileSwitcherRoute
import com.example.shelfplayer.feature.series.SeriesRoute
import com.example.shelfplayer.feature.settings.SettingsRoute
import com.example.shelfplayer.feature.users.ServerUsersScreen
import com.example.shelfplayer.ui.LocalSharedCoverAnimationEnabled

/**
 * PRODUCT_SPEC 6.1 / AUTH-002 — where the app opens, and how it gets back to sign-in.
 *
 * [startDestination] is decided by the caller from observed state rather than read once here. The
 * difference matters in one direction: removing the last profile has to return the user to onboarding, and
 * a start destination captured at first composition never would.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun ShelfPlayerNavHost(
    startDestination: String,
    onBookPlaySelected: (LibraryItemId) -> Unit,
    playbackMessage: String?,
    onPlaybackMessageShown: () -> Unit,
    modifier: Modifier = Modifier,
    openDownloadsRequest: Int = 0,
    navController: NavHostController = rememberNavController(),
) {
    LaunchedEffect(openDownloadsRequest, startDestination) {
        if (openDownloadsRequest > 0 && startDestination == ShelfDestinations.HOME) {
            navController.navigate(ShelfDestinations.DOWNLOADS) { launchSingleTop = true }
        }
    }

    SharedTransitionLayout(modifier = modifier) {
        ShelfNavigationGraph(
            navController,
            startDestination,
            onBookPlaySelected,
            playbackMessage,
            onPlaybackMessageShown,
        )
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun SharedTransitionScope.ShelfNavigationGraph(
    navController: NavHostController,
    startDestination: String,
    onBookPlaySelected: (LibraryItemId) -> Unit,
    playbackMessage: String?,
    onPlaybackMessageShown: () -> Unit,
) {
    ShelfAnimatedNavHost(navController, startDestination) {
        composable(
            route = ShelfDestinations.SIGN_IN,
            arguments = listOf(
                // Defaulted rather than nullable, so `sign-in` with no query resolves and the ViewModel
                // reads "" instead of having to distinguish absent from empty.
                navArgument(SignInViewModel.ARG_SERVER_URL) {
                    type = NavType.StringType
                    defaultValue = ""
                },
                navArgument(SignInViewModel.ARG_USERNAME) {
                    type = NavType.StringType
                    defaultValue = ""
                },
            ),
        ) {
            if (BuildConfig.BOOKWAVE_COMPANION) {
                LaunchedEffect(Unit) { navController.navigateUp() }
            } else {
                SignInRoute(
                    onNavigateUp = navController.signInBackAction(),
                    onSignedIn = {
                        // The sign-in screen is popped, not stacked under home: pressing back from a freshly
                        // signed-in home must not return to a password field. `popUpTo` names the route
                        // pattern, which matches the entry whatever arguments it carries.
                        navController.navigate(ShelfDestinations.HOME) {
                            popUpTo(ShelfDestinations.SIGN_IN) { inclusive = true }
                        }
                    },
                )
            }
        }
        composable(ShelfDestinations.HOME) { entry ->
            val openSearch by entry.savedStateHandle.getStateFlow(OPEN_SEARCH, false).collectAsStateWithLifecycle()
            val coverMotion = BookCoverMotion(
                shared = this@ShelfNavigationGraph,
                visibility = this,
                originEntry = entry.id,
                openFromCover = { bookId, profileId, slot ->
                    navController.navigate(ShelfDestinations.bookFromCover(bookId, entry.id, profileId, slot))
                },
            )
            CompositionLocalProvider(LocalBookCoverMotion provides coverMotion) {
                HomeRoute(
                    openSearch = openSearch,
                    onSearchRequestHandled = { entry.savedStateHandle[OPEN_SEARCH] = false },
                    onBookSelected = { bookId ->
                        navController.navigate(ShelfDestinations.book(bookId))
                    },
                    onBookPlaySelected = onBookPlaySelected,
                    onSeriesSelected = { seriesId ->
                        navController.navigate(ShelfDestinations.series(seriesId))
                    },
                    onAuthorSelected = { authorId -> navController.navigate(ShelfDestinations.author(authorId)) },
                    onProfilesSelected = { navController.navigate(ShelfDestinations.PROFILES) },
                    onDownloadsSelected = { navController.navigate(ShelfDestinations.DOWNLOADS) },
                    onLoopboundSelected = { navController.navigate(ShelfDestinations.LOOPBOUND) },
                    onSettingsSelected = { navController.navigate(ShelfDestinations.SETTINGS) },
                    onSignInSelected = { navController.navigate(ShelfDestinations.signIn()) },
                    playbackMessage = playbackMessage,
                    onPlaybackMessageShown = onPlaybackMessageShown,
                )
            }
        }
        composable(ShelfDestinations.PROFILES) {
            if (BuildConfig.BOOKWAVE_COMPANION) {
                CompanionLinkedProfile(onBack = { navController.navigateUp() })
            } else {
                ProfileSwitcherRoute(
                    onNavigateUp = navController::navigateUp,
                    onAddProfile = { navController.navigate(ShelfDestinations.signIn()) },
                    // PRODUCT_SPEC AUTH-004 — reauthenticating carries the address and username the app
                    // already has, so only the password is asked for again.
                    onSignInAgain = { serverUrl, username ->
                        navController.navigate(ShelfDestinations.signIn(serverUrl, username))
                    },
                )
            }
        }
        composable(ShelfDestinations.SETTINGS) { entry ->
            // PRODUCT_SPEC SET-002 / 6.1 step 9 — Settings *scopes* the shelf; it is not a second place
            // to browse from. There used to be a library screen behind this list with its own tabs,
            // search and sort chips, which a device run called out as "two different places for the same
            // functions". Choosing a library here narrows the home screen, and the home screen is where
            // browsing happens.
            SettingsRoute(
                openPlayback = entry.savedStateHandle.getStateFlow(
                    OPEN_SLEEP_SETTINGS,
                    false,
                ).collectAsStateWithLifecycle().value,
                onOpenPlaybackHandled = { entry.savedStateHandle[OPEN_SLEEP_SETTINGS] = false },
                onNavigateUp = navController::navigateUp,
                onManageDownloads = { navController.navigate(ShelfDestinations.DOWNLOADS) },
                onManageServerUsers = { navController.navigate(ShelfDestinations.SERVER_USERS) },
            )
        }
        // PRODUCT_SPEC DL-003 / ADR-0018 decision 6 — reachable from Settings, Home and from a book's own
        // menu, because all three are places somebody wonders where their space went.
        composable(ShelfDestinations.DOWNLOADS) {
            DownloadsRoute(onNavigateUp = navController::navigateUp)
        }
        composable(ShelfDestinations.LOOPBOUND) {
            LoopboundRoute(onNavigateUp = navController::navigateUp)
        }
        composable(
            route = ShelfDestinations.BOOK,
            arguments = ShelfDestinations.bookArguments,
        ) { entry ->
            val origin = entry.arguments?.getString(ShelfDestinations.ARG_COVER_ENTRY)
            val profile = entry.arguments?.getString(ShelfDestinations.ARG_COVER_PROFILE)
            val slot = entry.bookCoverSlot()
            val coverMotion = if (origin != null && profile != null && slot != null) {
                BookCoverMotion(this@ShelfNavigationGraph, this, origin, ProfileId(profile), slot)
            } else {
                null
            }
            CompositionLocalProvider(LocalBookCoverMotion provides coverMotion) {
                BookRoute(
                    onNavigateUp = navController::navigateUp,
                    onManageDownloads = { navController.navigate(ShelfDestinations.DOWNLOADS) },
                    onEditMetadata = { bookId -> navController.navigate(ShelfDestinations.editMetadata(bookId)) },
                    // PRODUCT_SPEC LIB-003 / §62 — the two lines under the title are the way into the two
                    // collections a book belongs to. Both push a screen, so they behave alike.
                    onSeriesSelected = { seriesId -> navController.navigate(ShelfDestinations.series(seriesId)) },
                    onAuthorSelected = { authorId -> navController.navigate(ShelfDestinations.author(authorId)) },
                )
            }
        }
        composable(ShelfDestinations.SERVER_USERS) {
            ServerUsersScreen(onBack = navController::navigateUp)
        }
        composable(
            route = ShelfDestinations.EDIT_METADATA,
            arguments = listOf(
                navArgument(ShelfDestinations.ARG_BOOK_ID) { type = NavType.StringType },
            ),
        ) {
            EditMetadataScreen(onBack = navController::navigateUp)
        }
        composable(
            route = ShelfDestinations.AUTHOR,
            arguments = listOf(
                navArgument(ShelfDestinations.ARG_AUTHOR_ID) { type = NavType.StringType },
            ),
        ) {
            AuthorRoute(
                onBookSelected = { bookId -> navController.navigate(ShelfDestinations.book(bookId)) },
                onSeriesSelected = { seriesId -> navController.navigate(ShelfDestinations.series(seriesId)) },
                onNavigateUp = navController::navigateUp,
            )
        }
        composable(
            route = ShelfDestinations.SERIES,
            arguments = listOf(
                navArgument(ShelfDestinations.ARG_SERIES_ID) { type = NavType.StringType },
            ),
        ) {
            SeriesRoute(
                onBookSelected = { bookId ->
                    navController.navigate(ShelfDestinations.book(bookId))
                },
                // PRODUCT_SPEC LIB-003 — the same callback the shelves use, so a book started from a
                // series goes through one path and cannot behave differently from one started elsewhere.
                onBookPlaySelected = onBookPlaySelected,
                onNavigateUp = navController::navigateUp,
            )
        }
    }
}

/** Use Navigation Compose's back stack and gesture progress for both toolbar and predictive Back. */
@Composable
internal fun ShelfAnimatedNavHost(
    navController: NavHostController,
    startDestination: String,
    builder: NavGraphBuilder.() -> Unit,
) {
    val trailing = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
    val sharedCoverAnimationEnabled = LocalSharedCoverAnimationEnabled.current
    NavHost(
        navController = navController,
        startDestination = startDestination,
        modifier = Modifier.fillMaxSize(),
        enterTransition = {
            shelfRouteMotion(initialState, targetState, sharedCoverAnimationEnabled).enter(trailing, DETAIL_TRAVEL)
        },
        exitTransition = {
            shelfRouteMotion(initialState, targetState, sharedCoverAnimationEnabled).exit(-trailing, BACKGROUND_TRAVEL)
        },
        popEnterTransition = {
            shelfRouteMotion(targetState, initialState, sharedCoverAnimationEnabled).enter(-trailing, BACKGROUND_TRAVEL)
        },
        popExitTransition = {
            shelfRouteMotion(targetState, initialState, sharedCoverAnimationEnabled).exit(trailing, DETAIL_TRAVEL)
        },
        builder = builder,
    )
}
