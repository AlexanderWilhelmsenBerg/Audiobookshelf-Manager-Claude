package com.example.shelfplayer.feature.player

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.BluetoothAudio
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.example.shelfplayer.BuildConfig
import com.example.shelfplayer.R
import com.example.shelfplayer.core.model.playback.AudioOutput
import com.example.shelfplayer.core.model.playback.AudioOutputLockStatus
import com.example.shelfplayer.core.model.playback.AudioOutputPresentation
import com.example.shelfplayer.core.model.playback.DeviceKind
import com.example.shelfplayer.core.model.playback.OutputDestination
import com.example.shelfplayer.core.model.playback.OutputMeasurement
import com.example.shelfplayer.core.model.playback.OutputTransferStatus
import com.example.shelfplayer.feature.tvpairing.PairTvActivity
import com.example.shelfplayer.feature.tvpairing.supportsTvPairingFrom
import com.example.shelfplayer.playback.R as PlaybackR

/**
 * PRODUCT_SPEC PLAY-002 — the output chooser on the player card.
 *
 * ### It remains available with no listed endpoints
 *
 * Automatic and Car are intent commands, so an empty phone endpoint list must not hide them. The menu also
 * reports the current measurement and transfer state when there are no mapped endpoints.
 *
 * ### Two facts, shown separately
 *
 * The tick is the request: a device, *Car*, or *Automatic*. The measured-output label comes only from the
 * current AudioTrack observation. Framework media policy is a prediction and is never presented as measured.
 *
 * They can disagree, and when they do that is the finding rather than a glitch to paper over: choosing the
 * phone speaker while a headset is connected leaves the sound in the headset on some devices, because
 * `setPreferredDevice` is a request the platform may decline and there is no public API to force it. Showing
 * the choice alone would be a tick that lies; showing the route alone would lose what was asked for.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AudioOutputAction(
    controls: OutputControls,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    var lockRefused by remember(expanded) { mutableStateOf(false) }
    Box(modifier = modifier) {
        if (compact) {
            IconButton(onClick = { onExpandedChange(true) }) {
                Icon(Icons.Filled.Cast, contentDescription = stringResource(R.string.player_listen_on))
            }
        } else {
            OutputChooserButton(controls) { onExpandedChange(true) }
        }
        if (supportsTvPairingFrom(LocalConfiguration.current.uiMode)) {
            if (expanded) {
                ModalBottomSheet(
                    onDismissRequest = { onExpandedChange(false) },
                    sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                ) {
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                        ListenOnHeader { onExpandedChange(false) }
                        EndpointOutputRows(controls, onExpandedChange)
                        RequestedDestinationRows(controls, onExpandedChange)
                        OutputMeasurementStatus(controls.presentation, measuredOutput(controls))
                        OutputTransferStatusRow(controls.presentation)
                        HorizontalDivider()
                        OutputLockControls(controls, lockRefused, onLockRefused = { lockRefused = true }) {
                            onExpandedChange(false)
                        }
                        HeadsetContinuityAccess(controls)
                    }
                }
            }
            return@Box
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) },
        ) {
            RequestedDestinationRows(controls, onExpandedChange)
            OutputMeasurementStatus(controls.presentation, measuredOutput(controls))
            OutputTransferStatusRow(controls.presentation)
            HeadsetContinuityAccess(controls)
            EndpointOutputRows(controls, onExpandedChange)
            OutputLockControls(controls, lockRefused, onLockRefused = { lockRefused = true }) {
                onExpandedChange(false)
            }
        }
    }
}

@Composable
private fun ListenOnHeader(onClose: () -> Unit) {
    val context = LocalContext.current
    var casting by remember { mutableStateOf(false) }
    Text(
        stringResource(R.string.player_listen_on),
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.padding(horizontal = 8.dp),
    )
    LocalTvRemote.current?.let { SavedTvPanel(it) }
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FilledTonalButton(
            onClick = { casting = true },
            modifier = Modifier.weight(1f).heightIn(min = 52.dp),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
        ) {
            Icon(Icons.Filled.Cast, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.listen_cast))
        }
        OutlinedButton(
            onClick = {
                onClose()
                context.startActivity(Intent(context, PairTvActivity::class.java))
            },
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
            modifier = Modifier.weight(1f).heightIn(min = 52.dp),
        ) {
            Icon(Icons.Filled.QrCodeScanner, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.pair_tv_title))
        }
    }
    Text(
        stringResource(R.string.listen_local),
        color = MaterialTheme.colorScheme.primary,
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
    )
    if (casting) CastOptions(onDismiss = { casting = false })
}

@Composable
private fun OutputChooserButton(controls: OutputControls, onClick: () -> Unit) {
    val picker = stringResource(R.string.player_output_current, selectedOutputLabel(controls))
    val measuredStatus = measuredOutput(controls)?.let {
        stringResource(R.string.player_output_playing_here, it.displayName)
    }
    val status = Modifier.semantics { measuredStatus?.let { stateDescription = it } }
    if (controls.headsetPlayAvailable) {
        Row {
            IconButton(onClick = controls.onPlayInHeadset) {
                Icon(
                    painter = painterResource(PlaybackR.drawable.ic_headset_output_play),
                    contentDescription = stringResource(PlaybackR.string.player_headset_play),
                    tint = Color.Unspecified,
                )
            }
            IconButton(onClick = onClick, modifier = status) {
                Icon(Icons.Filled.ArrowDropDown, contentDescription = picker)
            }
        }
        return
    }
    if (BuildConfig.BOOKWAVE_COMPANION) {
        IconButton(onClick = onClick, modifier = status) {
            Icon(Icons.Filled.BluetoothAudio, contentDescription = picker)
        }
        return
    }
    FilledTonalButton(onClick = onClick, modifier = status) {
        Icon(
            imageVector = Icons.Filled.Headset,
            contentDescription = picker,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(ButtonDefaults.IconSize),
        )
        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        Text(stringResource(R.string.player_listen_on))
    }
}

@Composable
private fun selectedOutputLabel(controls: OutputControls): String {
    val presentation = controls.presentation
    return when (presentation?.requested) {
        OutputDestination.Car -> stringResource(R.string.player_output_car)

        OutputDestination.Automatic, null -> stringResource(R.string.player_output_automatic)

        OutputDestination.Output ->
            controls.outputs
                .singleOrNull { it.id == presentation.requestedOutputId }
                ?.displayName ?: stringResource(R.string.player_output_selected_device)
    }
}

private fun measuredOutput(controls: OutputControls) = controls.presentation
    ?.takeIf { it.measurement == OutputMeasurement.Endpoint }
    ?.measuredOutputId
    ?.let { id -> controls.outputs.singleOrNull { it.id == id } }

@Composable
private fun RequestedDestinationRows(controls: OutputControls, onExpandedChange: (Boolean) -> Unit) {
    val presentation = controls.presentation
    OutputRow(
        label = stringResource(R.string.player_output_automatic),
        icon = Icons.Filled.Audiotrack,
        isSelected = if (presentation == null) {
            controls.selectedId == null
        } else {
            presentation.requested == null || presentation.requested == OutputDestination.Automatic
        },
        isRouted = false,
        onClick = {
            controls.onSelect(null)
            onExpandedChange(false)
        },
    )
    OutputRow(
        label = stringResource(R.string.player_output_car),
        icon = Icons.Filled.DirectionsCar,
        isSelected = presentation?.requested == OutputDestination.Car,
        isRouted = false,
        onClick = {
            controls.onSelectCar()
            onExpandedChange(false)
        },
    )
}

@Composable
private fun OutputMeasurementStatus(presentation: AudioOutputPresentation?, measuredOutput: AudioOutput?) {
    if (presentation == null) return
    val label = when (presentation.measurement) {
        OutputMeasurement.RemoteSubmix -> stringResource(R.string.player_output_remote_submix)

        OutputMeasurement.Unresolved -> stringResource(R.string.player_output_unresolved)

        OutputMeasurement.Multiple -> stringResource(R.string.player_output_multiple)

        OutputMeasurement.Unavailable -> stringResource(R.string.player_output_unavailable)

        OutputMeasurement.Endpoint -> if (measuredOutput == null) {
            stringResource(R.string.player_output_unresolved)
        } else {
            null
        }
    }
    if (label != null) OutputStatus(label)
}

@Composable
private fun OutputTransferStatusRow(presentation: AudioOutputPresentation?) {
    val transfer = presentation?.transfer ?: return
    val label = when (transfer) {
        OutputTransferStatus.Waiting -> stringResource(R.string.player_output_transfer_waiting)
        OutputTransferStatus.Verifying -> stringResource(R.string.player_output_transfer_verifying)
        OutputTransferStatus.Verified -> stringResource(R.string.player_output_transfer_verified)
        OutputTransferStatus.Delegated -> stringResource(R.string.player_output_delegated)
        OutputTransferStatus.Failed -> stringResource(R.string.player_output_transfer_failed)
    }
    OutputStatus(label, announce = true)
}

@Composable
private fun EndpointOutputRows(controls: OutputControls, onExpandedChange: (Boolean) -> Unit) {
    val presentation = controls.presentation
    val measuredOutput = measuredOutput(controls)
    controls.outputs.forEach { output ->
        OutputRow(
            label = output.displayName,
            icon = iconFor(output.kind),
            isSelected = if (presentation == null) {
                output.id == controls.selectedId
            } else {
                presentation.requested == OutputDestination.Output &&
                    output.id == presentation.requestedOutputId
            },
            isRouted = output.id == measuredOutput?.id,
            onClick = {
                controls.onSelect(output.id)
                onExpandedChange(false)
            },
        )
    }
}

@Composable
private fun OutputLockControls(
    controls: OutputControls,
    lockRefused: Boolean,
    onLockRefused: () -> Unit,
    onClose: () -> Unit,
) {
    when {
        controls.lockStatus == null && controls.canKeepAudioHere -> KeepAudioHereRow(controls, onLockRefused, onClose)
        controls.lockStatus != null -> ReleaseOutputLockRows(controls, onClose)
    }
    if (lockRefused) {
        OutputStatus(stringResource(R.string.player_output_lock_refused), announce = true)
    }
}

@Composable
private fun KeepAudioHereRow(controls: OutputControls, onLockRefused: () -> Unit, onClose: () -> Unit) {
    DropdownMenuItem(
        text = { Text(stringResource(R.string.player_output_keep_here)) },
        onClick = { if (controls.onKeepAudioHere()) onClose() else onLockRefused() },
    )
}

@Composable
private fun ReleaseOutputLockRows(controls: OutputControls, onClose: () -> Unit) {
    val statusLabel = if (controls.presentation?.hasRetainedPreviousLock == true) {
        stringResource(R.string.player_output_previous_retained)
    } else {
        when (controls.lockStatus) {
            AudioOutputLockStatus.Active -> stringResource(R.string.player_output_kept_here)
            AudioOutputLockStatus.Waiting -> stringResource(R.string.player_output_waiting_here)
            AudioOutputLockStatus.Unverified -> stringResource(R.string.player_output_unverified_here)
            null -> return
        }
    }
    OutputStatus(statusLabel)
    DropdownMenuItem(
        text = { Text(stringResource(R.string.player_output_release_lock)) },
        onClick = {
            controls.onReleaseLock()
            onClose()
        },
    )
}

@Composable
private fun OutputStatus(label: String, announce: Boolean = false) {
    Text(
        text = label,
        color = MaterialTheme.colorScheme.onSurface,
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp).semantics {
            if (announce) liveRegion = LiveRegionMode.Polite
        },
    )
}

@Composable
private fun OutputRow(label: String, icon: ImageVector, isSelected: Boolean, isRouted: Boolean, onClick: () -> Unit) {
    if (supportsTvPairingFrom(LocalConfiguration.current.uiMode)) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).semantics { selected = isSelected }
                .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                text = if (isRouted) stringResource(R.string.player_output_playing_here, label) else label,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge,
            )
            if (isSelected) {
                Icon(
                    Icons.Filled.Check,
                    stringResource(R.string.player_output_selected),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
        return
    }
    DropdownMenuItem(
        text = {
            Text(
                text = if (isRouted) stringResource(R.string.player_output_playing_here, label) else label,
            )
        },
        onClick = onClick,
        modifier = Modifier.semantics { selected = isSelected },
        leadingIcon = { Icon(imageVector = icon, contentDescription = null) },
        trailingIcon = {
            // PRODUCT_SPEC 21 — the tick is drawn *and* announced. Colour alone may not carry a state, and
            // a checkmark with no description is a decoration to a screen reader.
            if (isSelected) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = stringResource(R.string.player_output_selected),
                )
            }
        },
    )
}

/** The glyph for a kind. The same six [DeviceKind]s ROUTE-002's settings list draws. */
private fun iconFor(kind: DeviceKind): ImageVector = when (kind) {
    DeviceKind.Bluetooth -> Icons.Filled.BluetoothAudio
    DeviceKind.Wired -> Icons.Filled.Headset
    DeviceKind.Speaker -> Icons.Filled.Speaker
    DeviceKind.Car -> Icons.Filled.DirectionsCar
    DeviceKind.HearingAid -> Icons.Filled.Hearing
    DeviceKind.Other -> Icons.Filled.Audiotrack
}
