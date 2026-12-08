package com.example.shelfplayer.feature.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.shelfplayer.R
import com.example.shelfplayer.core.model.ServerStatus

/** LIB-002/spec21: the accessible status distinguishes an offline phone from an unreachable server. */
@Composable
internal fun ServerStatusIndicator(status: ServerStatus, isOffline: Boolean, modifier: Modifier = Modifier) {
    val description = stringResource(
        if (isOffline) {
            R.string.home_server_offline
        } else {
            when (status) {
                ServerStatus.Connecting -> R.string.home_server_connecting
                ServerStatus.Reachable -> R.string.home_server_reachable
                ServerStatus.Unreachable -> R.string.home_server_unreachable
                ServerStatus.Unknown -> R.string.home_server_unknown
            }
        },
    )
    val tint = homeStatusTint(
        status = status,
        isOffline = isOffline,
        background = MaterialTheme.colorScheme.surface.compositeOver(MaterialTheme.colorScheme.background),
        neutral = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Canvas(
        modifier.size(12.dp).semantics {
            contentDescription = description
            if (!isOffline && status == ServerStatus.Connecting) liveRegion = LiveRegionMode.Polite
        },
    ) {
        // Keep the round marker distinguishable in monochrome.
        val stroke = Stroke(width = 2.dp.toPx())
        val radius = (size.minDimension - stroke.width) / 2
        when {
            isOffline -> drawArc(tint, 135f, 270f, useCenter = false, style = stroke)
            status == ServerStatus.Connecting -> drawArc(tint, 0f, 230f, useCenter = false, style = stroke)
            status == ServerStatus.Unreachable -> drawCircle(tint, radius = radius, style = stroke)
            status == ServerStatus.Unknown -> drawCircle(tint, radius = radius / 2)
            else -> drawCircle(tint, radius = radius)
        }
    }
}

/** Select a semantic shade against the resolved app surface over its ground. */
internal fun homeStatusTint(status: ServerStatus, isOffline: Boolean, background: Color, neutral: Color): Color {
    val candidates = if (isOffline) {
        listOf(neutral)
    } else {
        when (status) {
            ServerStatus.Connecting -> listOf(ConnectingDark, ConnectingLight)
            ServerStatus.Reachable -> listOf(ReachableDark, ReachableLight)
            ServerStatus.Unreachable -> listOf(UnreachableDark, UnreachableLight)
            ServerStatus.Unknown -> listOf(neutral)
        }
    }
    val semantic = candidates.maxBy { statusContrast(it, background) }
    // Custom surfaces can defeat both semantic shades. Keep the marker visible.
    return if (statusContrast(semantic, background) >= MIN_STATUS_CONTRAST) {
        semantic
    } else {
        listOf(Color.Black, Color.White).maxBy { statusContrast(it, background) }
    }
}

private fun statusContrast(foreground: Color, background: Color): Float {
    val first = foreground.luminance()
    val second = background.luminance()
    return (maxOf(first, second) + CONTRAST_OFFSET) / (minOf(first, second) + CONTRAST_OFFSET)
}

private const val MIN_STATUS_CONTRAST = 3f
private const val CONTRAST_OFFSET = 0.05f
private val ReachableDark = Color(0xFF6EE7A0)
private val ReachableLight = Color(0xFF15803D)
private val ConnectingDark = Color(0xFFFFCF70)
private val ConnectingLight = Color(0xFF896000)
private val UnreachableDark = Color(0xFFFF8A80)
private val UnreachableLight = Color(0xFFC62828)
