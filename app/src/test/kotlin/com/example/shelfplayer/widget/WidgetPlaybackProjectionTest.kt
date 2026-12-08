package com.example.shelfplayer.widget

import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.lock.ProfileLockState
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WidgetPlaybackProjectionTest {
    private val profile = ProfileId("active")
    private val saved = LibraryItemId("remembered")

    @Test
    fun `cold projection uses only the current account's remembered audiobook`() {
        val previous = LiveBook(ProfileId("previous"), LibraryItemId("other"), true)
        assertEquals(LiveBook(profile, saved, false), selectWidgetBook(profile, previous, saved))
        assertEquals(LiveBook(profile, null, false), selectWidgetBook(profile, previous, null))
        val current = LiveBook(profile, LibraryItemId("current"), true)
        assertEquals(current, selectWidgetBook(profile, current, saved))
    }

    @Test
    fun `only an unlocked unprotected profile renders book metadata`() {
        assertTrue(canShowWidgetBook(profile, ProfileLockState.Unlocked, emptySet()))
        assertFalse(canShowWidgetBook(profile, ProfileLockState.Resolving, emptySet()))
        assertFalse(canShowWidgetBook(profile, ProfileLockState.Locked(profile), emptySet()))
        assertFalse(canShowWidgetBook(profile, ProfileLockState.Unlocked, setOf(profile)))
    }
}
