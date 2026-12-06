package com.example.shelfplayer.feature.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp", fontScale = 2.0f)
class DiagnosticExportControlsScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Test fun `uses the selected time window and blocks invalid durations`() {
        var exported: DiagnosticExportScope? = null
        compose.setContent {
            MaterialTheme {
                DiagnosticExportControls(enabled = true) { selection ->
                    TextButton(enabled = selection != null, onClick = { exported = selection }) {
                        Text("Export")
                    }
                }
            }
        }

        compose.onNodeWithText("Export").performClick()
        assertEquals(DiagnosticExportScope.All, exported)

        compose.onNodeWithText("Last minutes").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("7")
        compose.onNodeWithText("Export").performClick()
        assertEquals(DiagnosticExportScope.Timed(DiagnosticExportEdge.Last, 7), exported)

        compose.onNodeWithText("First minutes").performClick()
        compose.onNodeWithText("Export").performClick()
        assertEquals(DiagnosticExportScope.Timed(DiagnosticExportEdge.First, 7), exported)

        compose.onNode(hasSetTextAction()).performTextReplacement("0")
        compose.onNodeWithText("Export").assertIsNotEnabled()
    }
}
