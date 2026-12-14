package com.example.shelfplayer.companion

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CompanionPanelScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `setup text inherits the dark theme background foreground pair`() {
        val theme = darkColorScheme(background = Color(0xFF121212), onBackground = Color(0xFFF5F5F5))
        var textColor = Color.Unspecified

        compose.setContent {
            MaterialTheme(colorScheme = theme) {
                CompanionPanel {
                    val inherited = LocalContentColor.current
                    SideEffect { textColor = inherited }
                    Text("Import a child profile")
                }
            }
        }

        compose.runOnIdle { assertEquals(theme.onBackground, textColor) }
    }
}
