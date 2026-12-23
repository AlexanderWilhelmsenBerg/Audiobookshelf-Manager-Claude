package com.example.shelfplayer.feature.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.shelfplayer.R
import com.example.shelfplayer.feature.tvpairing.TvOp
import com.example.shelfplayer.feature.tvpairing.TvReport
import kotlin.time.Duration.Companion.seconds

/** Keep Listen on reachable even after the phone has relinquished its local media session. */
@Composable
internal fun HomeListenOn() {
    if (LocalTvRemote.current == null) return
    val outputs = LocalPhoneOutputs.current ?: return
    var open by remember { mutableStateOf(false) }
    AudioOutputAction(outputs, open, { open = it }, compact = true)
}

@Composable
internal fun SavedTvPanel(model: CastViewModel) {
    val current by model.remote.collectAsStateWithLifecycle()
    val card = current ?: return
    LifecycleStartEffect(model, card.name, card.awayEnabled) {
        model.control(TvOp.Check)
        onStopOrDispose { }
    }
    TvControls(card, model.currentSource() != null, model::control, model::forget)
}

@Composable
internal fun TvControls(card: RemoteCard, canTransfer: Boolean, onAction: (TvOp) -> Unit, onForget: () -> Unit) {
    var confirm by remember(card.name) { mutableStateOf(false) }
    val report = card.report
    Surface(
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.large,
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Filled.CastConnected, contentDescription = null)
                Column(Modifier.weight(1f)) {
                    Text(card.name, style = MaterialTheme.typography.titleMedium)
                    val route = when {
                        report?.away == true -> R.string.tv_remote_away
                        report != null -> R.string.tv_remote_local
                        card.awayEnabled -> R.string.tv_remote_away_enabled
                        else -> R.string.tv_remote_local_only
                    }
                    Text(stringResource(route), style = MaterialTheme.typography.bodySmall)
                }
                IconButton(enabled = !card.busy, onClick = { onAction(TvOp.Check) }) {
                    Icon(Icons.Filled.Refresh, stringResource(R.string.tv_remote_refresh))
                }
            }
            when {
                card.busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
                card.uncertain -> Text(stringResource(R.string.tv_remote_uncertain))
                report == null -> Text(stringResource(R.string.tv_remote_offline))
                report.state == TvOp.Idle -> Text(stringResource(R.string.tv_remote_ready))
                else -> TvTransport(report, onAction)
            }
            if (canTransfer && !card.busy && report != null) {
                Button(onClick = { onAction(TvOp.Handoff) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.listen_cast_confirm))
                }
            }
            TextButton(onClick = { confirm = true }, enabled = !card.busy) {
                Text(stringResource(R.string.tv_remote_forget))
            }
        }
    }
    if (confirm) ForgetTvDialog({ confirm = false }, onForget)
}

@Composable
private fun TvTransport(report: TvReport, onAction: (TvOp) -> Unit) {
    val playing = report.state == TvOp.Playing
    val label = stringResource(if (playing) R.string.tv_remote_playing else R.string.tv_remote_paused)
    report.title?.let { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) }
    Text(
        "$label · ${report.position.asChapterClock()} / ${report.length.asChapterClock()}",
        style = MaterialTheme.typography.bodySmall,
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        IconButton(onClick = { onAction(TvOp.Back) }) {
            Icon(SkipIcons.back(30.seconds), stringResource(R.string.tv_remote_back))
        }
        IconButton(onClick = { onAction(if (playing) TvOp.Pause else TvOp.Play) }) {
            Icon(
                if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                stringResource(if (playing) R.string.player_pause else R.string.player_play),
            )
        }
        IconButton(onClick = { onAction(TvOp.Forward) }) {
            Icon(SkipIcons.forward(30.seconds), stringResource(R.string.tv_remote_forward))
        }
        IconButton(onClick = { onAction(TvOp.Stop) }) {
            Icon(Icons.Filled.Stop, stringResource(R.string.tv_remote_stop))
        }
    }
}

@Composable
private fun ForgetTvDialog(dismiss: () -> Unit, forget: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        text = { Text(stringResource(R.string.tv_remote_remove)) },
        confirmButton = {
            TextButton(onClick = {
                dismiss()
                forget()
            }) { Text(stringResource(R.string.tv_remote_forget)) }
        },
        dismissButton = {
            TextButton(onClick = dismiss) { Text(stringResource(R.string.tv_pair_cancel)) }
        },
    )
}
