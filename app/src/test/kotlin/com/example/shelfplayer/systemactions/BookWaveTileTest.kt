package com.example.shelfplayer.systemactions

import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.lock.ProfileLockState
import com.example.shelfplayer.playback.PlaybackUiState
import org.junit.Test
import kotlin.test.assertEquals

class BookWaveTileTest {
    private val active = ProfileId("active")
    private val live = PlaybackUiState.Idle.copy(bookId = LibraryItemId("book"), ownerProfileId = active)

    @Test
    fun `the active account determines the action from playback and remembered state`() {
        assertEquals(TileMode.Play, tileMode(active, ProfileLockState.Unlocked, live, false))
        assertEquals(
            TileMode.Pause,
            tileMode(active, ProfileLockState.Unlocked, live.copy(playWhenReady = true), false),
        )
        assertEquals(TileMode.Continue, tileMode(active, ProfileLockState.Unlocked, PlaybackUiState.Idle, true))
        assertEquals(TileMode.Unavailable, tileMode(active, ProfileLockState.Unlocked, PlaybackUiState.Idle, false))
    }

    @Test
    fun `a locked or different profile does not project the previous playback state`() {
        assertEquals(TileMode.Locked, tileMode(active, ProfileLockState.Locked(active), live, true))
        assertEquals(TileMode.Locked, tileMode(active, ProfileLockState.Resolving, live, true))
        assertEquals(TileMode.Continue, tileMode(ProfileId("other"), ProfileLockState.Unlocked, live, true))
    }
}
