package com.example.shelfplayer.systemactions

import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.playback.PlaybackUiState
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

class SystemBookStateTest {
    private val active = ProfileId("active")
    private val remembered = LibraryItemId("remembered")
    private val loaded = LibraryItemId("loaded")
    private val live = PlaybackUiState.Idle.copy(bookId = loaded, ownerProfileId = active)

    @Test
    fun `only an owned playable Media3 book takes precedence over remembered playback`() {
        assertEquals(loaded, live.loadedBookFor(active) ?: remembered)
        assertEquals(remembered, PlaybackUiState.Idle.loadedBookFor(active) ?: remembered)
        assertEquals(remembered, live.copy(isResumePlaceholder = true).loadedBookFor(active) ?: remembered)
        assertEquals(remembered, live.loadedBookFor(ProfileId("other")) ?: remembered)
    }

    @Test
    fun `progress uses one duration for elapsed percentage and remaining`() {
        val progress = SystemBookProgress.from(30.minutes, 120.minutes)
        assertEquals(30.minutes, progress?.elapsed)
        assertEquals(25, progress?.percent)
        assertEquals(90.minutes, progress?.remaining)
        assertEquals(100, SystemBookProgress.from(121.minutes, 120.minutes)?.percent)
        assertEquals(Duration.ZERO, SystemBookProgress.from(121.minutes, 120.minutes)?.remaining)
        assertNull(SystemBookProgress.from(30.minutes, Duration.ZERO))
    }
}
