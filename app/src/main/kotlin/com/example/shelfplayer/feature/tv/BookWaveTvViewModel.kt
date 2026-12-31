package com.example.shelfplayer.feature.tv

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.shelfplayer.core.common.dispatcher.Dispatcher
import com.example.shelfplayer.core.common.dispatcher.ShelfDispatcher
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.library.Book
import com.example.shelfplayer.domain.library.HomeShelves
import com.example.shelfplayer.domain.library.homeShelvesOf
import com.example.shelfplayer.domain.lock.ProfileLockGuard
import com.example.shelfplayer.domain.repository.LibraryRepository
import com.example.shelfplayer.domain.repository.ProfileRepository
import com.example.shelfplayer.domain.repository.capturePlaybackOpenOwner
import com.example.shelfplayer.playback.ExistingPlaybackAction
import com.example.shelfplayer.playback.PlaybackController
import com.example.shelfplayer.playback.PlaybackUiState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** LIB-001 / LIB-002 / PLAY-001 — TV observes the active profile's Room shelf and the shared player. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
internal class BookWaveTvViewModel @Inject constructor(
    private val profiles: ProfileRepository,
    private val library: LibraryRepository,
    private val lock: ProfileLockGuard,
    private val playback: PlaybackController,
    @param:Dispatcher(ShelfDispatcher.Default) private val defaultDispatcher: CoroutineDispatcher,
) : ViewModel() {
    private val _playbackFailure = MutableStateFlow<ProfileId?>(null)
    val playbackFailure = _playbackFailure.asStateFlow()
    private var playbackRequest: Job? = null

    val state = profiles.observeActiveProfile()
        .map { it?.id }
        .distinctUntilChanged()
        .flatMapLatest { profileId ->
            if (profileId == null) flowOf(TvHomeState.SignedOut) else observeLibrary(profileId)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), TvHomeState.Loading)

    private fun observeLibrary(profileId: ProfileId): Flow<TvHomeState> {
        val books = library.observeAccessibleBooks(profileId)
            .map { rows -> homeShelvesOf(rows) to rows.associateBy(Book::id) }
            .flowOn(defaultDispatcher)
        val libraryState: Flow<TvHomeState> = combine(books, playback.state) { (shelves, visible), player ->
            // A process-wide media session can be holding its previous profile's queue during a switch.
            val current = player.takeIf { it.ownerProfileId == profileId && !it.isResumePlaceholder }
            val nowPlaying = current?.bookId?.let(visible::get)
            TvHomeState.Library(
                profileId = profileId,
                shelves = shelves,
                nowPlaying = nowPlaying,
                playback = current?.takeIf { nowPlaying != null },
            )
        }
        return libraryState.onStart { emit(TvHomeState.Loading) }
    }

    fun playOrPause(profileId: ProfileId, book: Book) {
        if (playbackRequest?.isActive == true) return
        _playbackFailure.value = null
        playbackRequest = viewModelScope.launch {
            val owner = (profiles.capturePlaybackOpenOwner() as? AppResult.Success)?.value ?: return@launch
            if (owner.profileId != profileId) return@launch
            val allowed: suspend () -> Boolean = {
                !lock.isActiveProfileLocked() && owner.isCurrent(profiles) &&
                    library.observeBook(profileId, book.id).first()?.serverId == book.serverId
            }
            val current = playback.state.value
            val succeeded = if (
                current.ownerProfileId == profileId && current.bookId == book.id && !current.isResumePlaceholder
            ) {
                val action = if (current.playWhenReady) ExistingPlaybackAction.Pause else ExistingPlaybackAction.Play
                playback.system.controlExistingBook(owner, book.id, action, stillAuthorized = allowed)
            } else {
                playback.system.open(
                    book.id,
                    owner,
                    startPlaying = true,
                    stillAuthorized = allowed,
                ) is AppResult.Success
            }
            if (!succeeded && owner.isCurrent(profiles)) _playbackFailure.value = profileId
        }
    }
}

internal sealed interface TvHomeState {
    data object Loading : TvHomeState

    data object SignedOut : TvHomeState

    data class Library(
        val profileId: ProfileId,
        val shelves: HomeShelves,
        val nowPlaying: Book?,
        val playback: PlaybackUiState?,
    ) : TvHomeState
}
