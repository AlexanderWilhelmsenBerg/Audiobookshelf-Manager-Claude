package com.example.shelfplayer.widget

import android.content.Context
import android.graphics.Bitmap
import androidx.core.graphics.drawable.toBitmap
import coil.ImageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.example.shelfplayer.core.common.dispatcher.ApplicationScope
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.Profile
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.library.Book
import com.example.shelfplayer.core.model.lock.ProfileLockState
import com.example.shelfplayer.domain.library.SeriesDisplayLabel
import com.example.shelfplayer.domain.repository.LibraryRepository
import com.example.shelfplayer.domain.repository.ProfileLockRepository
import com.example.shelfplayer.domain.repository.ProfileRepository
import com.example.shelfplayer.domain.repository.RememberedBookRepository
import com.example.shelfplayer.feature.browse.coverUrlsFor
import com.example.shelfplayer.playback.PlaybackController
import com.example.shelfplayer.systemactions.SystemBookProgress
import com.example.shelfplayer.systemactions.loadedBookFor
import com.example.shelfplayer.systemactions.storedSystemProgress
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton

internal sealed interface WidgetPlayback {
    data object Empty : WidgetPlayback
    data object Private : WidgetPlayback
    data class BookCard(
        val profileId: ProfileId,
        val title: String,
        val author: String?,
        val series: String?,
        val progress: SystemBookProgress?,
        val isPlaying: Boolean,
        val cover: Bitmap? = null,
    ) : WidgetPlayback
}

/** BW-WIDGET-01. Playback and Room supply the display. The launcher gets no session, URL, or credentials. */
@Singleton
internal class WidgetPlaybackProjection @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @ApplicationScope scope: CoroutineScope,
    private val profiles: ProfileRepository,
    private val locks: ProfileLockRepository,
    playback: PlaybackController,
    private val remembered: RememberedBookRepository,
    private val library: LibraryRepository,
    private val images: ImageLoader,
) {
    private val live = playback.state
        .map { state ->
            LiveBook(state.ownerProfileId, state.ownerProfileId?.let(state::loadedBookFor), state.playWhenReady)
        }
        .distinctUntilChanged()

    @OptIn(ExperimentalCoroutinesApi::class)
    val state = combine(
        profiles.observeActiveProfile(),
        locks.observeLockState(),
        locks.observeProtectedProfiles(),
    ) { profile, lock, protected ->
        when {
            profile == null -> WidgetScope.Empty
            !canShowWidgetBook(profile.id, lock, protected) -> WidgetScope.Private
            else -> WidgetScope.Visible(profile)
        }
    }.distinctUntilChanged()
        .flatMapLatest { scope ->
            when (scope) {
                WidgetScope.Empty -> flowOf(WidgetPlayback.Empty)
                WidgetScope.Private -> flowOf(WidgetPlayback.Private)
                is WidgetScope.Visible -> books(scope.profile).onStart { emit(WidgetPlayback.Empty) }
            }
        }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000, replayExpirationMillis = 0), WidgetPlayback.Empty)

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun books(profile: Profile): Flow<WidgetPlayback> = combine(
        live,
        remembered.observeRememberedBook(profile.id),
    ) { liveBook, rememberedId ->
        selectWidgetBook(profile.id, liveBook, rememberedId)
    }.distinctUntilChanged().flatMapLatest { selection ->
        val bookId = selection.id ?: return@flatMapLatest flowOf(WidgetPlayback.Empty)
        library.observeBook(profile.id, bookId)
            .flatMapLatest { book -> render(profile.id, book, selection.isPlaying) }
    }

    private fun render(profileId: ProfileId, book: Book?, playing: Boolean): Flow<WidgetPlayback> = flow {
        if (book == null || !mayPublish(profileId)) {
            emit(WidgetPlayback.Empty)
            return@flow
        }
        val state = WidgetPlayback.BookCard(
            profileId = profileId,
            title = book.title,
            author = book.authors.joinToString { it.name }.takeIf(String::isNotBlank),
            series = SeriesDisplayLabel.primary(book.seriesMemberships),
            progress = book.storedSystemProgress(),
            isPlaying = playing,
        )
        emit(state)
        cover(book)?.let { bitmap ->
            if (mayPublish(profileId)) emit(state.copy(cover = bitmap))
        }
    }

    private suspend fun mayPublish(profileId: ProfileId): Boolean =
        !locks.hasPasscode(profileId) && !locks.isLocked(profileId) && profiles.activeProfileId() == profileId

    private suspend fun cover(book: Book): Bitmap? {
        if (book.coverPath == null) return null
        val baseUrls = profiles.observeServers().first().associate { it.id to it.baseUrl }
        val url = coverUrlsFor(baseUrls).forBook(book) ?: return null
        val request = ImageRequest.Builder(context).data(url).size(COVER_SIZE_PX).allowHardware(false).build()
        val result = images.execute(request)
        return (result as? SuccessResult)?.drawable?.toBitmap(width = COVER_SIZE_PX, height = COVER_SIZE_PX)
    }
}

private const val COVER_SIZE_PX = 112

internal data class LiveBook(val profile: ProfileId?, val id: LibraryItemId?, val isPlaying: Boolean)

internal fun selectWidgetBook(profile: ProfileId, live: LiveBook, remembered: LibraryItemId?): LiveBook =
    live.takeIf { it.profile == profile && it.id != null } ?: LiveBook(profile, remembered, false)

internal fun canShowWidgetBook(profile: ProfileId, lock: ProfileLockState, protected: Set<ProfileId>): Boolean =
    lock == ProfileLockState.Unlocked && profile !in protected

private sealed interface WidgetScope {
    data object Empty : WidgetScope
    data object Private : WidgetScope
    data class Visible(val profile: Profile) : WidgetScope
}
