package com.example.shelfplayer.feature.player

import org.junit.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlayerSheetStateTest {
    @Test
    fun `each sheet blocks player Back and duplicate opens require just one dismissal`() {
        val sheets = PlayerSheetState()
        for (sheet in PlayerSheet.entries) {
            sheets.open(sheet)
            sheets.open(sheet)
            assertTrue(sheet in sheets)
            assertFalse(sheets.playerBackEnabled(overlayVisible = true))
            sheets.dismiss(sheet)
            assertFalse(sheet in sheets)
            assertTrue(sheets.playerBackEnabled(overlayVisible = true))
            assertFalse(sheets.playerBackEnabled(overlayVisible = false))
        }
    }
}
