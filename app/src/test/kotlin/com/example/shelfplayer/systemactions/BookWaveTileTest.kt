package com.example.shelfplayer.systemactions

import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.lock.ProfileLockState
import com.example.shelfplayer.playback.PlaybackUiState
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes

class BookWaveTileTest {
    private val active = ProfileId("active")
    private val live = PlaybackUiState.Idle.copy(
        bookId = LibraryItemId("loaded"),
        ownerProfileId = active,
        position = 30.minutes,
        duration = 120.minutes,
    )
    private val remembered = RememberedTileBook(LibraryItemId("last"), 42)
    private val unlocked = ProfileLockState.Unlocked

    @Test
    fun `the active account determines the action from playback and remembered state`() {
        assertEquals(TileState(TileMode.Play, 25), tileState(active, unlocked, false, live, remembered))
        assertEquals(
            TileState(TileMode.Pause, 25),
            tileState(active, unlocked, false, live.copy(playWhenReady = true), remembered),
        )
        assertEquals(TileState(TileMode.Play, 42), tileState(active, unlocked, false, PlaybackUiState.Idle, remembered))
        assertEquals(TileState(TileMode.Unavailable), tileState(active, unlocked, false, PlaybackUiState.Idle, null))
        assertEquals(
            TileState(TileMode.Play, 42),
            tileState(active, unlocked, false, live.copy(isResumePlaceholder = true), remembered),
        )
    }

    @Test
    fun `a locked or different profile does not project the previous playback state`() {
        assertEquals(
            TileState(TileMode.Locked),
            tileState(active, ProfileLockState.Locked(active), true, live, remembered),
        )
        assertEquals(TileState(TileMode.Locked), tileState(active, ProfileLockState.Resolving, false, live, remembered))
        assertEquals(TileState(TileMode.Play), tileState(active, unlocked, true, live, remembered))
        assertEquals(TileState(TileMode.Play, 42), tileState(ProfileId("other"), unlocked, false, live, remembered))
    }
}
