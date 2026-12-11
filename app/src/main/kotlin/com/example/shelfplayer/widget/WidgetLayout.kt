package com.example.shelfplayer.widget

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp

internal enum class WidgetLayout { Strip, Landscape, Portrait, Card }

/** Use the available width and height independently, including launchers with narrow, tall cells. */
internal fun widgetLayout(size: DpSize, fontScale: Float = 1f): WidgetLayout {
    val extraTextSpace = widgetExtraTextSpace(fontScale)
    return when {
        size.width >= 190.dp && size.height >= 152.dp + extraTextSpace -> WidgetLayout.Card
        size.width < 190.dp && size.height >= 144.dp + extraTextSpace -> WidgetLayout.Portrait
        size.width >= 172.dp && size.height >= 84.dp + extraTextSpace -> WidgetLayout.Landscape
        else -> WidgetLayout.Strip
    }
}

internal fun widgetExtraTextSpace(fontScale: Float): Dp = 48.dp * (fontScale - 1f).coerceAtLeast(0f)
