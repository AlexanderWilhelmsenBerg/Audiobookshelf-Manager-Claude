package com.example.shelfplayer.feature.browse

import androidx.compose.runtime.staticCompositionLocalOf
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.Profile
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.ServerId
import com.example.shelfplayer.core.model.download.OfflineBook
import com.example.shelfplayer.core.model.library.Book
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn

internal val LocalPhoneCovers = staticCompositionLocalOf<PhoneCoverSources?> { null }

/** LIB-004 / PLAY-001 — alternate artwork is observed only while a visible image needs it. */
internal class PhoneCoverSources(
    private val profiles: Flow<Profile?>,
    downloads: Flow<List<OfflineBook>>,
    scope: CoroutineScope,
    private val observeBook: (ProfileId, LibraryItemId) -> Flow<Book?>,
) {
    val downloaded = combine(profiles, downloads, ::downloadedCovers)
        .stateIn(scope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), DownloadedCovers.Empty)

    @OptIn(ExperimentalCoroutinesApi::class)
    fun catalogue(owner: ProfileId, item: LibraryItemId): Flow<Book?> = profiles.flatMapLatest { profile ->
        if (profile == null || profile.id != owner) {
            flowOf(null)
        } else {
            observeBook(owner, item)
                .map { book -> book?.takeIf { it.serverId == profile.serverId && it.id == item } }
                .onStart { emit(null) }
        }
    }
}

internal class DownloadedCovers(private val uris: Map<Pair<ServerId, LibraryItemId>, String>) {
    fun forBook(book: Book): String? = uris[book.serverId to book.id]

    companion object {
        val Empty = DownloadedCovers(emptyMap())
    }
}

internal fun downloadedCovers(profile: Profile?, downloads: List<OfflineBook>): DownloadedCovers {
    if (profile == null) return DownloadedCovers.Empty
    return DownloadedCovers(
        buildMap {
            for (copy in downloads) {
                if (copy.serverId != profile.serverId || profile.id !in copy.requestedBy) continue
                val uri = copy.coverUri?.takeIf(String::isNotBlank) ?: continue
                put(copy.serverId to copy.itemId, uri)
            }
        },
    )
}
