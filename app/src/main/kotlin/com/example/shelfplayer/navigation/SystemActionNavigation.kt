package com.example.shelfplayer.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.example.shelfplayer.systemactions.BookWaveAction.Command
import com.example.shelfplayer.systemactions.SystemActionPolicy
import com.example.shelfplayer.systemactions.SystemActionResult
import com.example.shelfplayer.systemactions.SystemNavigation

internal const val OPEN_SEARCH = "bookwave.system.openSearch"
internal const val OPEN_SLEEP_SETTINGS = "bookwave.system.openSleepSettings"

@Composable
internal fun SystemActionNavigationEffect(
    navigation: SystemNavigation,
    policy: SystemActionPolicy,
    signedIn: Boolean,
    navController: NavHostController,
    openPlayer: () -> Unit,
    openHistory: () -> Unit,
    openSleepTimer: () -> Unit,
) {
    val current by navigation.pending.collectAsStateWithLifecycle()
    LaunchedEffect(current, signedIn) {
        val request = current ?: return@LaunchedEffect
        val allowed = signedIn && policy.denial(request.owner) == null
        if (navigation.consume(request) && allowed) {
            navController.navigateSystemAction(request, openPlayer, openHistory, openSleepTimer)
        }
    }
}

private fun NavHostController.navigateSystemAction(
    request: SystemActionResult.Navigate,
    openPlayer: () -> Unit,
    openHistory: () -> Unit,
    openSleepTimer: () -> Unit,
) {
    when (request.command) {
        Command.OpenLibrary, Command.OpenSearch -> {
            navigate(ShelfDestinations.HOME) {
                popUpTo(ShelfDestinations.HOME)
                launchSingleTop = true
            }
            if (request.command == Command.OpenSearch) currentBackStackEntry?.savedStateHandle?.set(OPEN_SEARCH, true)
        }

        Command.OpenCurrentBook -> request.bookId?.let {
            navigate(ShelfDestinations.book(it)) { launchSingleTop = true }
        }

        Command.OpenDownloads -> navigate(ShelfDestinations.DOWNLOADS) { launchSingleTop = true }

        Command.OpenSleepSettings -> {
            navigate(ShelfDestinations.SETTINGS) { launchSingleTop = true }
            currentBackStackEntry?.savedStateHandle?.set(OPEN_SLEEP_SETTINGS, true)
        }

        Command.OpenPlayer -> openPlayer()

        Command.OpenHistory -> if (request.bookId != null) openHistory() else Unit

        Command.OpenSleepTimer -> openSleepTimer()

        Command.ContinueListening, Command.Play, Command.Pause, Command.TogglePlayback, Command.SkipForward,
        Command.SkipBack, Command.CancelSleepTimer,
        -> Unit
    }
}
