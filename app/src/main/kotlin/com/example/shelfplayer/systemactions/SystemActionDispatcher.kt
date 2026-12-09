package com.example.shelfplayer.systemactions

import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.playback.SleepTimerMode
import com.example.shelfplayer.domain.repository.LibraryRepository
import com.example.shelfplayer.domain.repository.PlaybackOpenOwner
import com.example.shelfplayer.domain.repository.PlaybackSettingsRepository
import com.example.shelfplayer.domain.repository.RememberedBookRepository
import com.example.shelfplayer.playback.ExistingPlaybackAction
import com.example.shelfplayer.playback.PlaybackController
import com.example.shelfplayer.playback.SleepTimerController
import com.example.shelfplayer.systemactions.BookWaveAction.Command
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/** BW-SYS-01. Android entry points delegate here. The session owner still decides how a book gets played. */
@Singleton
internal class SystemActionDispatcher @Inject constructor(
    private val policy: SystemActionPolicy,
    private val playback: PlaybackController,
    private val playbackSettings: PlaybackSettingsRepository,
    private val remembered: RememberedBookRepository,
    private val library: LibraryRepository,
    private val timer: SleepTimerController,
) {
    private val serial = Mutex()

    suspend fun run(
        action: BookWaveAction,
        external: Boolean = false,
        expectedProfile: ProfileId? = null,
    ): SystemActionResult {
        val owner = policy.owner() ?: return SystemActionResult.Unavailable
        if (expectedProfile != null && owner.profileId != expectedProfile) return SystemActionResult.Unavailable
        val needsOptIn = external && action.requiresExternalOptIn()
        return serial.withLock {
            policy.denial(owner, needsOptIn)?.let { return@withLock it }
            val request = AuthorizedAction(owner) { policy.denial(owner, needsOptIn) == null }
            when (action) {
                is BookWaveAction.StartSleepTimer -> setTimer(
                    request,
                    liveBook(request),
                    SleepTimerMode.Fixed(action.duration),
                )

                is Command -> if (action.changesPlayback) transport(request, action) else navigation(request, action)
            }
        }
    }

    /** PLAY-008. Recheck the profile that owned the widget pop-up when it opened. */
    suspend fun setWidgetSleepTimer(owner: PlaybackOpenOwner, mode: SleepTimerMode?): SystemActionResult =
        serial.withLock {
            policy.denial(owner)?.let { return@withLock it }
            if (mode == null && !timer.state.value.isActive) return@withLock SystemActionResult.Completed
            val request = AuthorizedAction(owner) { policy.denial(owner) == null }
            setTimer(request, liveBook(request), mode)
        }

    private suspend fun transport(request: AuthorizedAction, command: Command): SystemActionResult {
        val live = liveBook(request)
        return when (command) {
            Command.ContinueListening -> playRemembered(request, live)

            Command.Play -> playCurrentOrRemembered(request, live, ExistingPlaybackAction.Play)

            Command.TogglePlayback -> playCurrentOrRemembered(request, live, ExistingPlaybackAction.Toggle)

            Command.Pause -> live?.let { control(request, it, ExistingPlaybackAction.Pause) }
                ?: SystemActionResult.Unavailable

            Command.SkipBack, Command.SkipForward -> skip(request, live, command == Command.SkipBack)

            Command.CancelSleepTimer -> setTimer(request, live, null)

            Command.OpenCurrentBook, Command.OpenPlayer, Command.OpenLibrary, Command.OpenSearch, Command.OpenDownloads,
            Command.OpenHistory, Command.OpenSleepSettings, Command.OpenSleepTimer,
            -> SystemActionResult.Unavailable
        }
    }

    private suspend fun playCurrentOrRemembered(
        request: AuthorizedAction,
        live: LibraryItemId?,
        action: ExistingPlaybackAction,
    ): SystemActionResult = if (live == null) playRemembered(request, null) else control(request, live, action)

    private suspend fun playRemembered(request: AuthorizedAction, live: LibraryItemId?): SystemActionResult {
        val book = remembered.rememberedBook(request.owner.profileId) ?: return SystemActionResult.Unavailable
        return if (live == book) control(request, book, ExistingPlaybackAction.Play) else start(request, book)
    }

    private suspend fun skip(request: AuthorizedAction, book: LibraryItemId?, back: Boolean): SystemActionResult {
        if (book == null) return SystemActionResult.Unavailable
        val intervals = playbackSettings.observeSettings().first().skips
        return control(request, book, ExistingPlaybackAction.Skip(if (back) -intervals.back else intervals.forward))
    }

    private suspend fun setTimer(
        request: AuthorizedAction,
        live: LibraryItemId?,
        mode: SleepTimerMode?,
    ): SystemActionResult {
        if (live == null || !request.allowed()) return SystemActionResult.Unavailable
        if (mode != null) return timer.start(mode).actionResult()
        timer.cancel()
        return SystemActionResult.Completed
    }

    private suspend fun navigation(request: AuthorizedAction, command: Command): SystemActionResult {
        val opensBook = command == Command.OpenCurrentBook || command.opensLivePlayer()
        val live = if (opensBook) liveBook(request) else null
        val book = if (opensBook) live ?: remembered.rememberedBook(request.owner.profileId) else null
        if (book != null && library.observeBook(request.owner.profileId, book).first() == null) {
            return SystemActionResult.Unavailable
        }
        if (!request.allowed()) return SystemActionResult.Unavailable
        if (book != null && command.opensLivePlayer() && live == null) {
            if (playback.system.open(book, request.owner, startPlaying = false, request.allowed) is AppResult.Failure) {
                return SystemActionResult.Failed
            }
        }
        return SystemActionResult.Navigate(command, request.owner, book)
    }

    private suspend fun liveBook(request: AuthorizedAction): LibraryItemId? =
        playback.system.existingPlayback().loadedBookFor(request.owner.profileId)

    private suspend fun start(request: AuthorizedAction, book: LibraryItemId): SystemActionResult =
        playback.system.open(book, request.owner, startPlaying = true, request.allowed).actionResult()

    private suspend fun control(
        request: AuthorizedAction,
        book: LibraryItemId,
        action: ExistingPlaybackAction,
    ): SystemActionResult = if (playback.system.controlExistingBook(request.owner, book, action, request.allowed)) {
        SystemActionResult.Completed
    } else {
        SystemActionResult.Unavailable
    }

    private fun AppResult<Unit>.actionResult(): SystemActionResult = when (this) {
        is AppResult.Success -> SystemActionResult.Completed
        is AppResult.Failure -> SystemActionResult.Failed
    }

    private fun BookWaveAction.requiresExternalOptIn(): Boolean = when (this) {
        Command.OpenSleepTimer, is BookWaveAction.StartSleepTimer -> true
        is Command -> changesPlayback || opensLivePlayer()
    }

    private fun Command.opensLivePlayer(): Boolean = this == Command.OpenPlayer || this == Command.OpenHistory
}

private data class AuthorizedAction(val owner: PlaybackOpenOwner, val allowed: suspend () -> Boolean)
