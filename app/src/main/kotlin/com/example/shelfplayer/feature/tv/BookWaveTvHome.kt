package com.example.shelfplayer.feature.tv

import android.content.res.Configuration
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.shelfplayer.BuildConfig
import com.example.shelfplayer.R
import com.example.shelfplayer.core.model.library.Book
import com.example.shelfplayer.feature.browse.BookCover
import com.example.shelfplayer.playback.PlaybackUiState

@Composable
internal fun isBookWaveTv(): Boolean = !BuildConfig.BOOKWAVE_COMPANION &&
    LocalConfiguration.current.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION

@Composable
internal fun RequestTvFocus(focus: FocusRequester) {
    val inputMode = LocalInputModeManager.current
    LaunchedEffect(focus) {
        withFrameNanos { }
        inputMode.requestInputMode(InputMode.Keyboard)
        focus.requestFocus()
    }
}

@Composable
internal fun TvPlayerOnPlay(playback: PlaybackUiState, expand: () -> Unit) {
    if (!isBookWaveTv()) return
    // Back stays effective through progress ticks and buffering. A new Play opens the player again.
    val opening = playback.playWhenReady && !playback.hasFailed && !playback.isResumePlaceholder
    LaunchedEffect(playback.ownerProfileId, playback.bookId, opening) {
        if (opening && playback.bookId != null) expand()
    }
}

@Composable
internal fun BookWaveTvRoute(
    onOpenLibrary: () -> Unit,
    onPairWithPhone: () -> Unit,
    onReceiveBook: () -> Unit,
    viewModel: BookWaveTvViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val playbackFailure by viewModel.playbackFailure.collectAsStateWithLifecycle()
    var firstShelf by remember { mutableStateOf(true) }
    val shelf = state as? TvHomeState.Library
    var pendingPlay by remember(shelf?.profileId) { mutableStateOf<Book?>(null) }
    val player = shelf?.playback
    LaunchedEffect(shelf?.profileId, player?.bookId, player?.playWhenReady, playbackFailure, pendingPlay) {
        if (shelf == null) return@LaunchedEffect
        val requested = pendingPlay?.id == player?.bookId && pendingPlay != null
        val playing = player?.playWhenReady == true && !player.hasFailed
        if ((requested || firstShelf) && playing) {
            pendingPlay = null
            onOpenLibrary()
        }
        if (playbackFailure != null) pendingPlay = null
        firstShelf = false
    }

    when (val current = state) {
        TvHomeState.Loading -> TvLoading()

        TvHomeState.SignedOut -> TvSignInHome(onPairWithPhone = onPairWithPhone, onSignIn = onOpenLibrary)

        is TvHomeState.Library -> TvLibraryHome(
            library = current,
            showPlaybackFailure = playbackFailure == current.profileId,
            onPlay = { book ->
                pendingPlay = book.takeUnless { player?.bookId == it.id && player.playWhenReady }
                viewModel.playOrPause(current.profileId, book)
            },
            onOpenLibrary = onOpenLibrary,
            onReceiveBook = onReceiveBook,
        )
    }
}

@Composable
internal fun TvLoading() {
    Surface(modifier = Modifier.fillMaxSize()) {
        Box(contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    }
}

@Composable
internal fun TvSignInHome(onPairWithPhone: () -> Unit, onSignIn: () -> Unit) {
    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        ) {
            TvHeading(stringResource(R.string.app_name))
            Text(text = stringResource(R.string.profiles_empty_body), style = MaterialTheme.typography.titleLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                TvAction(stringResource(R.string.tv_pair_title), onPairWithPhone, initialFocus = true)
                TvAction(stringResource(R.string.sign_in_title), onSignIn)
            }
        }
    }
}

@Composable
internal fun TvLibraryHome(
    library: TvHomeState.Library,
    showPlaybackFailure: Boolean,
    onPlay: (Book) -> Unit,
    onOpenLibrary: () -> Unit,
    onReceiveBook: () -> Unit = {},
) {
    val featured = library.nowPlaying ?: library.shelves.continueListening.firstOrNull()
        ?: library.shelves.recentlyAdded.firstOrNull()
        ?: library.shelves.discover.firstOrNull()
        ?: library.shelves.listenAgain.firstOrNull()
    Surface(modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(top = 24.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 48.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f)) { TvHeading(stringResource(R.string.app_name)) }
                TvAction(stringResource(R.string.listen_receive_title), onReceiveBook)
                TvAction(stringResource(R.string.tv_open_library), onOpenLibrary, initialFocus = featured == null)
            }
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 48.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                if (featured != null) {
                    item {
                        TvFeaturedBook(
                            book = featured,
                            player = library.playback,
                            onPlay = { onPlay(featured) },
                        )
                    }
                } else {
                    item {
                        Text(stringResource(R.string.home_empty_title), style = MaterialTheme.typography.headlineMedium)
                        Text(stringResource(R.string.tv_empty_shelf), style = MaterialTheme.typography.bodyLarge)
                    }
                }
                if (showPlaybackFailure || library.playback?.hasFailed == true) item { TvPlaybackNotice() }
                if (library.shelves.recentlyAdded.isNotEmpty()) {
                    item {
                        TvBookRow(
                            title = stringResource(R.string.shelf_recently_added),
                            books = library.shelves.recentlyAdded,
                            onPlay = onPlay,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TvFeaturedBook(book: Book, player: PlaybackUiState?, onPlay: () -> Unit) {
    val action = when {
        player?.playWhenReady == true -> R.string.player_pause
        player != null || book.progress?.position?.isPositive() == true -> R.string.player_resume
        else -> R.string.player_play
    }
    val heading = when {
        player != null -> R.string.tv_now_playing
        action == R.string.player_resume -> R.string.shelf_continue_listening
        else -> R.string.tv_featured_book
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TvHeading(stringResource(heading))
        Row(
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BookCover(book, modifier = Modifier.width(156.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    book.title,
                    style = MaterialTheme.typography.displaySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle = player?.currentChapter?.title ?: book.authors.firstOrNull()?.name
                subtitle?.let { Text(it, style = MaterialTheme.typography.titleLarge) }
                val progress = player?.fractionComplete ?: book.progress?.fractionComplete
                if (progress != null) LinearProgressIndicator(progress = { progress })
                TvAction(stringResource(action), onPlay, initialFocus = true)
            }
        }
    }
}

@Composable
private fun TvPlaybackNotice() {
    Text(
        text = stringResource(R.string.player_failed),
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun TvBookRow(title: String, books: List<Book>, onPlay: (Book) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TvHeading(title)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(books, key = { it.id.value }) { book ->
                val shape = RoundedCornerShape(6.dp)
                Surface(
                    onClick = { onPlay(book) },
                    modifier = Modifier.width(168.dp).tvFocusOutline(shape),
                    shape = shape,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        BookCover(book, modifier = Modifier.fillMaxWidth())
                        Text(
                            text = book.title,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun TvHeading(text: String) {
    Text(text, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
}

@Composable
internal fun TvAction(label: String, onClick: () -> Unit, initialFocus: Boolean = false) {
    val shape = RoundedCornerShape(6.dp)
    val focus = remember { FocusRequester() }
    Button(
        onClick = onClick,
        modifier = Modifier.heightIn(min = 56.dp).focusRequester(focus).tvFocusOutline(shape),
        shape = shape,
    ) {
        Text(label, style = MaterialTheme.typography.titleMedium)
    }
    if (initialFocus) RequestTvFocus(focus)
}

@Composable
internal fun Modifier.tvFocusOutline(shape: RoundedCornerShape): Modifier {
    var focused by remember { mutableStateOf(false) }
    val color = if (focused) MaterialTheme.colorScheme.inverseSurface else Color.Transparent
    return onFocusChanged { focused = it.isFocused }.border(3.dp, color, shape)
}
