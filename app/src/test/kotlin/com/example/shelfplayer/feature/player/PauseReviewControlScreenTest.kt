package com.example.shelfplayer.feature.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.playback.PauseSymptom
import com.example.shelfplayer.playback.PlaybackPauseReview
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en")
class PauseReviewControlScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `review a timestamp mark unexpected control and dismiss an accidental pair`() {
        val paused = Instant.parse("2026-12-05T10:10:00Z")
        val review = PlaybackPauseReview(
            "pair",
            ProfileId("local"),
            paused,
            paused.plusSeconds(4),
            4000,
            "remote",
            "userRequest",
            evidence = emptyList(),
        )
        var result: Pair<PauseSymptom?, Boolean>? = null
        compose.setContent {
            var rows by remember { mutableStateOf(listOf(review)) }
            PauseReviewList(
                rows,
                onAnswer = { id, symptom, unexpected ->
                    assertEquals(review.id, id)
                    result = symptom to unexpected
                    rows = listOf(review.copy(symptom = symptom, wasntMe = unexpected))
                },
                onRemove = { rows = emptyList() },
            )
        }
        compose.onNodeWithText("Recent pauses ·", substring = true).performClick()
        compose.onNodeWithText("No problem reported").performClick()
        compose.onNodeWithText("No problem reported").performClick()
        compose.onNodeWithText("Skip or jump forward").performClick()
        compose.onNodeWithText("Wasn't me").performClick()
        compose.runOnIdle { assertEquals(PauseSymptom.Skip to true, result) }
        compose.onNodeWithText("Skip or jump forward").performClick()
        compose.onNodeWithText("No problem", substring = false).performClick()
        compose.onNodeWithText("Remove from list").performClick()
        compose.onNodeWithText("Recent pauses ·", substring = true).assertDoesNotExist()
    }
}
