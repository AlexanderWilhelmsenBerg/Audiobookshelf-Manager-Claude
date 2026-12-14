package com.example.shelfplayer.feature.loopbound

import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
    var selectedPr by rememberSaveable { mutableStateOf<Int?>(null) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val activated = (state as? LoopboundUpdateState.Installed)?.revision
    val installed = remember(context, activated) {
        activated ?: context.loopboundBundleVersion().takeIf(LOOPBOUND_REVISION::matches)
    }
    LaunchedEffect(expanded) {
        if (expanded && state == LoopboundUpdateState.Idle) viewModel.check(selectedPr)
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
            if (BuildConfig.DEBUG) {
                LoopboundSourcePicker(viewModel, selectedPr, enabled = !busy) { pr ->
                    selectedPr = pr
                    viewModel.check(pr)
                }
            }
            LoopboundUpdateResult(state, viewModel::install)
            TextButton(onClick = { viewModel.check(selectedPr) }, enabled = !busy) {
                val label = if (selectedPr ==
                    null
                ) {
                    R.string.loopbound_updates_main_check
                } else {
                    R.string.loopbound_updates_check
                }
                Text(stringResource(label))
            }
            BackupExports(viewModel)
        }
    }
}

@Composable
private fun LoopboundSourcePicker(
    viewModel: LoopboundUpdateViewModel,
    selectedPr: Int?,
    enabled: Boolean,
    select: (Int?) -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val requests by viewModel.pullRequests.collectAsStateWithLifecycle()
    val source = if (selectedPr == null) {
        stringResource(R.string.loopbound_updates_main)
    } else {
        stringResource(R.string.loopbound_updates_pr_number, selectedPr)
    }
    Box {
        TextButton(
            onClick = {
                viewModel.listPullRequests()
                menuOpen = true
            },
            enabled = enabled,
        ) { Text(stringResource(R.string.loopbound_updates_source, source)) }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.loopbound_updates_main)) }, onClick = {
                menuOpen = false
                select(null)
            })
            LoopboundPullRequestItems(requests) { pr ->
                menuOpen = false
                select(pr)
            }
        }
    }
}

@Composable
private fun LoopboundPullRequestItems(requests: LoopboundPullRequestList, select: (Int) -> Unit) {
    when (requests) {
        LoopboundPullRequestList.Loading -> Text(
            stringResource(R.string.loopbound_updates_loading_prs),
            Modifier.padding(12.dp),
        )

        LoopboundPullRequestList.Unavailable -> Text(
            stringResource(R.string.loopbound_updates_prs_failed),
            Modifier.padding(12.dp),
        )

        is LoopboundPullRequestList.Loaded -> {
            if (requests.entries.isEmpty()) {
                Text(stringResource(R.string.loopbound_updates_no_prs), Modifier.padding(12.dp))
            }
            requests.entries.forEach { pr ->
                DropdownMenuItem(text = { Text("#${pr.number} ${pr.title}") }, onClick = { select(pr.number) })
            }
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
private fun LoopboundUpdateResult(state: LoopboundUpdateState, install: () -> Unit) {
    when (state) {
        LoopboundUpdateState.Idle -> Unit

        LoopboundUpdateState.Busy -> CircularProgressIndicator(Modifier.padding(8.dp))

        LoopboundUpdateState.CheckpointFailed -> Text(stringResource(R.string.loopbound_backup_failed))

        LoopboundUpdateState.RateLimited -> Text(stringResource(R.string.loopbound_updates_rate_limit))

        LoopboundUpdateState.Unavailable -> Text(stringResource(R.string.loopbound_updates_failed))

        is LoopboundUpdateState.Installed -> {
            LoopboundRepositoryVersions(state.result)
            Text(stringResource(R.string.loopbound_updates_installed))
        }

        is LoopboundUpdateState.Checked -> {
            LoopboundRepositoryVersions(state.result)
            if (state.result.update != null) {
                TextButton(onClick = install) { Text(stringResource(R.string.loopbound_updates_install)) }
            } else if (state.result.repositoryRevision == state.result.publishedRevision) {
                Text(stringResource(R.string.loopbound_updates_current))
            }
        }
    }
}

@Composable
private fun LoopboundRepositoryVersions(result: LoopboundUpdateCheck) {
    Text(stringResource(R.string.loopbound_updates_repository_revision, result.repositoryRevision.take(8)))
    result.publishedRevision?.let { published ->
        Text(stringResource(R.string.loopbound_updates_published_revision, published.take(8)))
    }
    if (result.publishedRevision != result.repositoryRevision) {
        Text(stringResource(R.string.loopbound_updates_package_pending))
    }
}
