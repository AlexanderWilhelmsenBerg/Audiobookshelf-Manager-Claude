package com.example.shelfplayer.widget

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import org.junit.Test
import kotlin.test.assertEquals

@Suppress("MagicNumber") // Representative launcher sizes in dp.
class WidgetLayoutTest {
    @Test
    fun `layout uses both launcher dimensions`() {
        assertEquals(WidgetLayout.Strip, widgetLayout(DpSize(120.dp, 48.dp)))
        assertEquals(WidgetLayout.Strip, widgetLayout(DpSize(360.dp, 63.dp)))
        assertEquals(WidgetLayout.Landscape, widgetLayout(DpSize(180.dp, 84.dp)))
        assertEquals(WidgetLayout.Landscape, widgetLayout(DpSize(360.dp, 140.dp)))
        assertEquals(WidgetLayout.Card, widgetLayout(DpSize(190.dp, 152.dp)))
        assertEquals(WidgetLayout.Card, widgetLayout(DpSize(360.dp, 210.dp)))
        assertEquals(WidgetLayout.Portrait, widgetLayout(DpSize(120.dp, 144.dp)))
        assertEquals(WidgetLayout.Portrait, widgetLayout(DpSize(189.dp, 240.dp)))
    }

    @Test
    fun `large text selects a layout with fewer lines when space is tight`() {
        assertEquals(WidgetLayout.Landscape, widgetLayout(DpSize(190.dp, 152.dp), fontScale = 2f))
        assertEquals(WidgetLayout.Card, widgetLayout(DpSize(190.dp, 200.dp), fontScale = 2f))
    }
}
