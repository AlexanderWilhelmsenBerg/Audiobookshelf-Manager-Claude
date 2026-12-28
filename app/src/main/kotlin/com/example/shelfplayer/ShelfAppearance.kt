package com.example.shelfplayer

import android.view.Window
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.example.shelfplayer.core.designsystem.theme.ShelfPlayerTheme
import com.example.shelfplayer.core.model.settings.BackgroundTheme
import com.example.shelfplayer.feature.settings.resolvedColor
import com.example.shelfplayer.ui.LocalSharedCoverAnimationEnabled
import com.example.shelfplayer.ui.LocalShelfCardAppearance
import com.example.shelfplayer.ui.glass.GlassPreferences
import com.example.shelfplayer.ui.glass.toColorScheme
import com.example.shelfplayer.ui.visualStyle

/** SET-002. Resolve glass and backdrop preferences together with the activity theme. */
internal data class ShelfAppearance(
    val glass: GlassPreferences,
    val flatBackdrop: Boolean,
    val background: BackgroundTheme?,
)

/** SET-002 — resolve the design and theme together above the navigation and playback surfaces. */
@Composable
internal fun AppAppearance(state: AppUiState, window: Window, content: @Composable (ShelfAppearance) -> Unit) {
    val design = state.design.visualStyle()
    val pack = state.backgroundTheme
    val isDark = pack?.isDark ?: state.resolveDarkTheme(systemInDarkTheme = isSystemInDarkTheme())
    SideEffect {
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = !isDark
    }
    val plainBackdrop = state.resolveTheme().prefersFlatBackdrop
    val artwork = pack?.takeIf { design.usesGlass }
    ShelfPlayerTheme(
        darkTheme = isDark,
        dynamicColor = state.dynamicColor,
        pureBlack = pack == null && plainBackdrop,
        accent = state.accentArgbFor(isDark)?.let(::Color),
        textContrast = state.textContrast.contrast,
        override = artwork?.toColorScheme(),
        design = design,
    ) {
        val glass = GlassPreferences(
            tint = state.glassTint.resolvedColor(
                activeAccent = MaterialTheme.colorScheme.primary,
                storedAccentArgb = state.accent.argbFor(isDark),
            ),
            cardTintEnabled = state.cardGlassTintEnabled,
            systemTintEnabled = state.systemGlassTintEnabled,
            blurRadius = state.glassBlurDp.dp,
        )
        CompositionLocalProvider(
            LocalShelfCardAppearance provides state.shelfCards,
            LocalSharedCoverAnimationEnabled provides state.sharedCoverAnimationEnabled,
        ) {
            content(ShelfAppearance(glass, !design.usesGlass || plainBackdrop, artwork))
        }
    }
}
