package com.example.shelfplayer.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.TabPosition
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import com.example.shelfplayer.R
import kotlin.math.ceil
import kotlin.math.floor

internal val SettingsRailWidth = 200.dp

internal enum class SettingsTab(val labelRes: Int, val icon: ImageVector) {
    Appearance(R.string.settings_tab_appearance, Icons.Filled.Palette),
    Playback(R.string.settings_tab_playback, Icons.Filled.Headphones),
    Server(R.string.settings_tab_server, Icons.Filled.Dns),
    About(R.string.settings_tab_about, Icons.Filled.Info),
}

@Composable
internal fun SettingsTitleBar(onNavigateUp: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onNavigateUp) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.navigate_back))
        }
        Text(
            text = stringResource(R.string.home_settings),
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
        )
    }
}

@Composable
internal fun SettingsCategoryTabs(selectedPage: Int, position: Float, onSelect: (Int) -> Unit) {
    ScrollableTabRow(
        selectedTabIndex = selectedPage,
        containerColor = Color.Transparent,
        edgePadding = 0.dp,
        indicator = { positions -> TabIndicator(positions = positions, position = position) },
    ) {
        SettingsTab.entries.forEach { tab ->
            Tab(
                selected = tab.ordinal == selectedPage,
                onClick = { onSelect(tab.ordinal) },
                text = { Text(stringResource(tab.labelRes)) },
            )
        }
    }
}

@Composable
internal fun SettingsCategoryRail(selectedPage: Int, onSelect: (Int) -> Unit, topInset: Dp) {
    Column(
        modifier = Modifier
            .width(SettingsRailWidth)
            .fillMaxHeight()
            .selectableGroup()
            .verticalScroll(rememberScrollState())
            .padding(PaddingValues(start = 12.dp, end = 12.dp, top = topInset + 12.dp, bottom = 12.dp)),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        SettingsTab.entries.forEach { tab ->
            val selected = tab.ordinal == selectedPage
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(MaterialTheme.shapes.small)
                    .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                    .selectable(selected = selected, role = Role.Tab, onClick = { onSelect(tab.ordinal) })
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val color = if (selected) {
                    MaterialTheme.colorScheme.onSecondaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                }
                Icon(tab.icon, contentDescription = null, tint = color)
                Text(stringResource(tab.labelRes), color = color, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/** Interpolate the underline position and width while a swipe is in progress. */
@Composable
private fun TabIndicator(positions: List<TabPosition>, position: Float) {
    if (positions.isEmpty()) return
    val blend = tabBlend(count = positions.size, position = position)
    val from = positions[blend.from]
    val to = positions[blend.to]
    TabRowDefaults.SecondaryIndicator(
        modifier = Modifier
            .wrapContentSize(Alignment.BottomStart)
            .offset(x = lerp(from.left, to.left, blend.fraction))
            .width(lerp(from.width, to.width, blend.fraction)),
    )
}

internal fun tabBlend(count: Int, position: Float): TabBlend {
    val clamped = position.coerceIn(0f, (count - 1).coerceAtLeast(0).toFloat())
    val lower = floor(clamped).toInt()
    return TabBlend(from = lower, to = ceil(clamped).toInt(), fraction = clamped - lower)
}

internal data class TabBlend(val from: Int, val to: Int, val fraction: Float)
