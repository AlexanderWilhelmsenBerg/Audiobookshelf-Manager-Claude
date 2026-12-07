package com.example.shelfplayer.navigation

import androidx.compose.ui.geometry.Rect
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CoverDurationTest {
    @Test
    fun `longer travel and a larger cover get more time within a bounded duration`() {
        val small = Rect(0f, 0f, 40f, 40f)
        val moved = Rect(0f, 50f, 40f, 90f)
        val enlarged = Rect(0f, 50f, 140f, 190f)
        val far = Rect(0f, 1000f, 140f, 1140f)

        val movedTime = coverDurationMillis(small, moved, density = 1f)
        val enlargedTime = coverDurationMillis(small, enlarged, density = 1f)
        assertTrue(movedTime > coverDurationMillis(small, small, density = 1f))
        assertTrue(enlargedTime > movedTime)
        assertEquals(COVER_MAX_MILLIS, coverDurationMillis(small, far, density = 1f))
        assertEquals(enlargedTime, coverDurationMillis(enlarged, small, density = 1f))
        assertEquals(
            enlargedTime,
            coverDurationMillis(Rect(0f, 0f, 80f, 80f), Rect(0f, 100f, 280f, 380f), density = 2f),
        )
    }
}
