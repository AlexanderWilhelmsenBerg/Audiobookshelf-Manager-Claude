package com.example.shelfplayer.feature.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.shelfplayer.core.model.playback.SleepTimerState
import com.example.shelfplayer.playback.PlaybackUiState

internal enum class PlayerSheet { SleepTimer, Chapters, Speed, History, Bookmarks }

/**
 * PLAY-001 / BW-SYS-01. A shortcut may open a second sheet. Dismissals only close their own
 * sheet. Keep this state inside the unlocked composition so it cannot outlive the profile curtain.
 */
@Stable
internal class PlayerSheetState {
    private var visible by mutableStateOf(emptySet<PlayerSheet>())

    operator fun contains(sheet: PlayerSheet): Boolean = sheet in visible

    fun open(sheet: PlayerSheet) {
        visible += sheet
    }

    fun dismiss(sheet: PlayerSheet) {
        visible -= sheet
    }

    fun playerBackEnabled(overlayVisible: Boolean): Boolean = overlayVisible && visible.isEmpty()
}

@Composable
internal fun PlayerSheets(
    sheets: PlayerSheetState,
    playback: PlaybackUiState,
    timer: SleepTimerState,
    playerViewModel: PlayerViewModel,
) {
    val history by playerViewModel.history.collectAsStateWithLifecycle()
    val bookmarks by playerViewModel.bookmarkList.collectAsStateWithLifecycle()
    val bookmarkAdded by playerViewModel.bookmarkAdded.collectAsStateWithLifecycle()
    val rewind by playerViewModel.rewind.collectAsStateWithLifecycle()

    // PRODUCT_SPEC PLAY-003 — the jumps this book has seen. Tapping one returns to where it started, which
    // is the only undo a seek has ever had.
    if (PlayerSheet.History in sheets) {
        HistorySheet(
            entries = history,
            duration = playback.duration,
            // PRODUCT_SPEC PLAY-003 — so a row can say which chapter it happened in. The player already
            // holds the list; the history repository deliberately does not, because a chapter name stored
            // beside every event would be the same forty strings written down a hundred times.
            chapters = playback.chapters,
            onReturnTo = playerViewModel::onSeekTo,
            onDismiss = { sheets.dismiss(PlayerSheet.History) },
        )
    }

    // PRODUCT_SPEC 11.1 — the places this listener kept in this book.
    if (PlayerSheet.Bookmarks in sheets) {
        BookmarkSheet(
            bookmarks = bookmarks,
            // The chapter a bookmark falls in, for the same reason the history pane gets it: the player
            // holds the chapter list and the bookmark table deliberately does not.
            chapters = playback.chapters,
            // PRODUCT_SPEC 11.1 — the sheet offers "New bookmark at …", so it needs to know where the book
            // is. Read from the same state the seek bar draws, so the label and the write agree.
            position = playback.position,
            actions = playerViewModel.bookmarkActions,
            onDismiss = { sheets.dismiss(PlayerSheet.Bookmarks) },
        )
    }

    // PRODUCT_SPEC 11.1 / 21 — a long press keeps a spot without opening anything, so something has to
    // say it worked. The position is in the message because that is what a listener would check.
    bookmarkAdded?.let { at ->
        BookmarkAddedNotice(at = at, onDismiss = playerViewModel::onBookmarkAddedShown)
    }

    if (PlayerSheet.Chapters in sheets) {
        ChapterSheet(
            chapters = playback.chapters,
            current = playback.currentChapter,
            onSelect = { chapter ->
                playerViewModel.onChapterSelected(chapter)
                sheets.dismiss(PlayerSheet.Chapters)
            },
            onDismiss = { sheets.dismiss(PlayerSheet.Chapters) },
        )
    }

    if (PlayerSheet.Speed in sheets) {
        SpeedSheet(
            speed = playback.speed,
            onSelect = { chosen ->
                playerViewModel.onSpeedSelected(chosen)
            },
            onReset = {
                playerViewModel.onSpeedCleared()
                sheets.dismiss(PlayerSheet.Speed)
            },
            onDismiss = { sheets.dismiss(PlayerSheet.Speed) },
        )
    }

    // PRODUCT_SPEC PLAY-009 — "applied rewind is visible briefly and can be undone".
    rewind?.let { applied ->
        RewindNotice(
            applied = applied,
            onUndo = playerViewModel::onUndoRewind,
            onDismiss = playerViewModel::onRewindNoticeShown,
        )
    }

    if (PlayerSheet.SleepTimer in sheets) {
        SleepTimerSheet(
            state = timer,
            canStart = playback.bookId != null && playback.isPlaying,
            onSelect = { mode ->
                playerViewModel.onSleepTimerSelected(mode)
                sheets.dismiss(PlayerSheet.SleepTimer)
            },
            onDismiss = { sheets.dismiss(PlayerSheet.SleepTimer) },
        )
    }
}
