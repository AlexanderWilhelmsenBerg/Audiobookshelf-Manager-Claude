package com.example.shelfplayer.feature.loopbound

import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.shelfplayer.BuildConfig
import com.example.shelfplayer.R
import java.util.Date

@Composable
internal fun LoopboundUpdateSettings(viewModel: LoopboundUpdateViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val busy = state == LoopboundUpdateState.Busy
    var token by remember { mutableStateOf("") }
    var prText by rememberSaveable { mutableStateOf("") }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val selectedPr = prText.toIntOrNull()?.takeIf { it > 0 }
    val tokenReady = validLoopboundToken(token)
    val activated = (state as? LoopboundUpdateState.Installed)?.revision
    val installed = remember(context, activated) {
        activated ?: context.loopboundBundleVersion().takeIf(LOOPBOUND_REVISION::matches)
    }

    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp)) {
        Text(
            stringResource(R.string.loopbound_updates_title),
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            if (installed == null) {
                stringResource(R.string.loopbound_updates_no_revision)
            } else {
                stringResource(R.string.loopbound_updates_revision, installed.take(8))
            },
        )
        TextButton(onClick = { expanded = !expanded }) {
            Text(stringResource(if (expanded) R.string.loopbound_updates_hide else R.string.loopbound_updates_show))
        }
        if (expanded) {
            BackupExports(viewModel)
            TokenEntry(token, busy) {
                token = it.trim()
                viewModel.clearResult()
            }
            if (BuildConfig.DEBUG) {
                PrEntry(prText, busy, tokenReady, onList = { viewModel.listPullRequests(token) }) {
                    prText = it
                    viewModel.clearResult()
                }
            }
            TextButton(
                onClick = { viewModel.find(token, selectedPr) },
                enabled = !busy && tokenReady && (prText.isEmpty() || selectedPr != null),
            ) { Text(stringResource(R.string.loopbound_updates_check)) }
            LoopboundUpdateResult(
                state,
                canAct = tokenReady,
                install = { viewModel.install(token) },
                request = { viewModel.requestBuild(token, it) },
                select = {
                    prText = it.toString()
                    viewModel.find(token, it)
                },
            )
        }
    }
}

@Composable
private fun BackupExports(viewModel: LoopboundUpdateViewModel) {
    val context = LocalContext.current
    val backups by viewModel.backups.collectAsStateWithLifecycle()
    val exported by viewModel.exportResult.collectAsStateWithLifecycle()
    var pendingId by rememberSaveable { mutableStateOf<String?>(null) }
    val createDocument =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
            val id = pendingId
            pendingId = null
            if (id != null && uri != null) viewModel.exportBackup(id, uri)
        }
    if (backups.isEmpty()) return
    Text(stringResource(R.string.loopbound_backups_title), style = MaterialTheme.typography.titleSmall)
    backups.forEach { backup ->
        val date = remember(context, backup.timestampMillis) {
            val instant = Date(backup.timestampMillis)
            DateFormat.getDateFormat(context).format(instant) + " " + DateFormat.getTimeFormat(context).format(instant)
        }
        val revision = backup.revision?.take(8) ?: stringResource(R.string.loopbound_backup_unknown_revision)
        TextButton(onClick = {
            pendingId = backup.id
            createDocument.launch(backup.exportName)
        }) { Text(stringResource(R.string.loopbound_backup_export, revision, date)) }
    }
    exported?.let {
        Text(stringResource(if (it) R.string.loopbound_backup_exported else R.string.loopbound_backup_export_failed))
    }
}

@Composable
private fun TokenEntry(token: String, busy: Boolean, onToken: (String) -> Unit) {
    Text(stringResource(R.string.loopbound_updates_token_help))
    OutlinedTextField(
        value = token,
        onValueChange = onToken,
        modifier = Modifier.fillMaxWidth(),
        enabled = !busy,
        singleLine = true,
        label = { Text(stringResource(R.string.loopbound_updates_token)) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        visualTransformation = PasswordVisualTransformation(),
    )
}

@Composable
private fun PrEntry(pr: String, busy: Boolean, canList: Boolean, onList: () -> Unit, onPr: (String) -> Unit) {
    OutlinedTextField(
        value = pr,
        onValueChange = onPr,
        modifier = Modifier.fillMaxWidth(),
        enabled = !busy,
        singleLine = true,
        label = { Text(stringResource(R.string.loopbound_updates_pr)) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        supportingText = { Text(stringResource(R.string.loopbound_updates_pr_help)) },
    )
    TextButton(onClick = onList, enabled = canList && !busy) {
        Text(stringResource(R.string.loopbound_updates_list))
    }
}

@Composable
private fun LoopboundUpdateResult(
    state: LoopboundUpdateState,
    canAct: Boolean,
    install: () -> Unit,
    request: (Int) -> Unit,
    select: (Int) -> Unit,
) {
    when (state) {
        LoopboundUpdateState.Idle -> Unit

        LoopboundUpdateState.Busy -> CircularProgressIndicator(Modifier.padding(8.dp))

        LoopboundUpdateState.Requested -> Text(stringResource(R.string.loopbound_updates_requested))

        LoopboundUpdateState.CheckpointFailed -> Text(stringResource(R.string.loopbound_backup_failed))

        LoopboundUpdateState.AccessDenied -> Text(stringResource(R.string.loopbound_updates_access))

        LoopboundUpdateState.Unavailable -> Text(stringResource(R.string.loopbound_updates_failed))

        is LoopboundUpdateState.Installed -> Text(stringResource(R.string.loopbound_updates_installed))

        is LoopboundUpdateState.NoBuild -> {
            Text(stringResource(R.string.loopbound_updates_current))
            state.pr?.let { pr ->
                TextButton(onClick = { request(pr) }, enabled = canAct) {
                    Text(stringResource(R.string.loopbound_updates_request))
                }
            }
        }

        is LoopboundUpdateState.Ready -> {
            Text(stringResource(R.string.loopbound_updates_available, state.build.revision.take(8)))
            TextButton(onClick = install, enabled = canAct) { Text(stringResource(R.string.loopbound_updates_install)) }
        }

        is LoopboundUpdateState.PullRequests -> {
            if (state.entries.isEmpty()) Text(stringResource(R.string.loopbound_updates_no_prs))
            state.entries.forEach { pr ->
                TextButton(onClick = { select(pr.number) }, enabled = canAct) { Text("#${pr.number} ${pr.title}") }
            }
        }
    }
}
