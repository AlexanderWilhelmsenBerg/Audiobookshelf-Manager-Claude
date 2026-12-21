package com.example.shelfplayer.feature.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.domain.usecase.NextInSeriesUseCase
import com.example.shelfplayer.playback.PlaybackUiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
internal class SeriesQueueViewModel @Inject constructor(private val next: NextInSeriesUseCase) : ViewModel() {
    fun observe(owner: ProfileId, book: LibraryItemId) = next.observeChildQueue(owner, book)
}

/** A previous profile's preview cannot remain visible while the next Room query resolves. */
@Composable
internal fun seriesQueueTitle(state: PlaybackUiState, model: SeriesQueueViewModel = hiltViewModel()): String? {
    val owner = state.ownerProfileId ?: return null
    val book = state.bookId?.takeUnless { state.isResumePlaceholder } ?: return null
    return key(owner, book) {
        val queue = remember(model) { model.observe(owner, book) }
        queue.collectAsStateWithLifecycle(initialValue = null).value
    }
}
