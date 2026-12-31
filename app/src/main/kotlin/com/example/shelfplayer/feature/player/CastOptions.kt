package com.example.shelfplayer.feature.player

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.example.shelfplayer.R
import com.example.shelfplayer.feature.tvpairing.TvPairingTarget
import com.example.shelfplayer.feature.tvpairing.readTvPlaybackTarget
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import kotlinx.coroutines.launch

/** PLAY-002. System casting is device-wide and always requires a separate explicit choice. */
@Composable
internal fun CastOptions(onDismiss: () -> Unit, viewModel: CastViewModel = hiltViewModel()) {
    val source = remember { viewModel.currentSource() }
    CastDialog(onDismiss, viewModel::pair, source != null) { target -> viewModel.transfer(source, target) }
}

private typealias PairRemote = suspend (TvPairingTarget, Boolean) -> Boolean

@Composable
internal fun CastDialog(
    onDismiss: () -> Unit,
    pair: PairRemote? = null,
    hasBook: Boolean = true,
    transfer: suspend (TvPairingTarget) -> Boolean,
) {
    val context = LocalContext.current
    var unavailable by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    val dismiss = { if (!sending) onDismiss() }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.listen_cast)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                BookWaveTvChoice(sending, { sending = it }, onDismiss, pair, hasBook, transfer)
                HorizontalDivider()
                Text(stringResource(R.string.listen_cast_explain))
                if (unavailable) {
                    Text(stringResource(R.string.listen_cast_unavailable), color = MaterialTheme.colorScheme.error)
                } else {
                    TextButton(enabled = !sending, onClick = {
                        try {
                            context.startActivity(Intent(Settings.ACTION_CAST_SETTINGS))
                            onDismiss()
                        } catch (_: ActivityNotFoundException) {
                            unavailable = true
                        } catch (_: SecurityException) {
                            unavailable = true
                        }
                    }) { Text(stringResource(R.string.listen_cast_system)) }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !sending, onClick = dismiss) { Text(stringResource(R.string.tv_pair_cancel)) }
        },
    )
}

@Composable
private fun BookWaveTvChoice(
    sending: Boolean,
    setSending: (Boolean) -> Unit,
    onDismiss: () -> Unit,
    pair: PairRemote?,
    hasBook: Boolean,
    transfer: suspend (TvPairingTarget) -> Boolean,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var target by remember { mutableStateOf<TvPairingTarget?>(null) }
    var failed by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    var save by remember { mutableStateOf(pair != null) }
    var away by remember { mutableStateOf(false) }
    val selected = target
    Text(stringResource(R.string.listen_tv_title), style = MaterialTheme.typography.titleMedium)
    when {
        sending -> Text(stringResource(if (save) R.string.tv_remote_waiting else R.string.listen_cast_waiting))

        selected != null -> {
            EnrollmentOptions(selected.comparisonCode(), pair != null && hasBook, save, away, {
                save = it
            }, { away = it })
            Button(onClick = {
                setSending(true)
                scope.launch {
                    val accepted = if (save && pair != null) pair(selected, away) else transfer(selected)
                    setSending(false)
                    if (accepted) {
                        val message = if (save) R.string.tv_remote_paired else R.string.listen_cast_received
                        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                        onDismiss()
                    } else {
                        failed = true
                        target = null
                    }
                }
            }) { Text(stringResource(if (save) R.string.tv_remote_pair else R.string.listen_cast_confirm)) }
        }

        else -> {
            Text(stringResource(R.string.listen_tv_instructions))
            if (failed) {
                val error = if (save) R.string.tv_remote_pair_failed else R.string.listen_cast_failed
                Text(stringResource(error), color = MaterialTheme.colorScheme.error)
            }
            Button(enabled = !scanning, onClick = {
                scanning = true
                away = false
                failed = false
                scanTvPlaybackCode(context) { raw, cancelled ->
                    scanning = false
                    target = raw?.let(::readTvPlaybackTarget)
                    failed = target == null && !cancelled
                }
            }) { Text(stringResource(R.string.listen_cast_scan)) }
        }
    }
}

@Composable
internal fun EnrollmentOptions(
    comparisonCode: String,
    allowOneTime: Boolean,
    save: Boolean,
    away: Boolean,
    setSave: (Boolean) -> Unit,
    setAway: (Boolean) -> Unit,
) {
    val hint = if (save) R.string.tv_remote_pair_hint else R.string.listen_cast_compare
    Text(stringResource(hint, comparisonCode))
    if (allowOneTime) RemoteCheck(stringResource(R.string.tv_remote_remember), save, setSave)
    if (save) {
        RemoteCheck(stringResource(R.string.tv_remote_away_option), away, setAway)
        if (away) Text(stringResource(R.string.tv_remote_privacy), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun RemoteCheck(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(checked, role = Role.Checkbox, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Checkbox(checked, onCheckedChange = null)
        Text(label)
    }
}

private fun scanTvPlaybackCode(context: android.content.Context, result: (String?, Boolean) -> Unit) {
    if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) != ConnectionResult.SUCCESS) {
        result(null, false)
        return
    }
    val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).enableAutoZoom().build()
    GmsBarcodeScanning.getClient(context, options).startScan()
        .addOnSuccessListener { result(it.rawValue, false) }
        .addOnCanceledListener { result(null, true) }
        .addOnFailureListener { result(null, false) }
}
