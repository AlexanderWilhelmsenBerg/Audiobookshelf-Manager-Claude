package com.example.shelfplayer.updates

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.shelfplayer.BuildConfig
import com.example.shelfplayer.R
import com.example.shelfplayer.feature.loopbound.hasLoopboundBundle
import com.example.shelfplayer.feature.loopbound.loopboundBundleVersion
import java.io.File

private const val LOOPBOUND_BRANCHES = "https://github.com/AlexanderWilhelmsenBerg/Loopbound/branches"
private const val BOOKWAVE_APK_BUILDS =
    "https://github.com/AlexanderWilhelmsenBerg/Audiobookshelf-Manager-Claude/actions/workflows/loopbound-test.yml"
private const val APK_MIME = "application/vnd.android.package-archive"
private val REVISION = Regex("[0-9a-f]{40}")

@Composable
internal fun LoopboundBuildsSettings(viewModel: AppUpdateViewModel) {
    val context = LocalContext.current
    val bundled = remember(context) { context.hasLoopboundBundle() }
    if (!BuildConfig.DEBUG && !bundled) return
    val revision = remember(context) { context.loopboundBundleVersion().takeIf(REVISION::matches) }
    val state by viewModel.loopbound.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.prepareLoopbound(uri)
    }

    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp)) {
        Text(
            stringResource(R.string.loopbound_builds_title),
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleMedium,
        )
        val buildLabel = when {
            !bundled -> stringResource(R.string.loopbound_builds_not_installed)
            revision == null -> stringResource(R.string.loopbound_builds_unknown_revision)
            else -> stringResource(R.string.loopbound_builds_revision, revision.take(8))
        }
        UpdateMessage(buildLabel)
        LoopboundBuildLinks()
        LoopboundApkInstall(state) { apk ->
            openInstaller(context, apk, viewModel, viewModel::loopboundInstallUnavailable)
        }
        TextButton(
            onClick = { picker.launch(arrayOf(APK_MIME, "application/octet-stream")) },
            enabled = state != UpdateState.Checking,
        ) { Text(stringResource(R.string.loopbound_builds_choose_apk)) }
    }
}

@Composable
private fun LoopboundBuildLinks() {
    val uris = LocalUriHandler.current
    var linkUnavailable by remember { mutableStateOf(false) }
    fun open(url: String) {
        linkUnavailable = try {
            uris.openUri(url)
            false
        } catch (_: IllegalArgumentException) {
            true
        } catch (_: SecurityException) {
            true
        }
    }

    TextButton(onClick = { open(LOOPBOUND_BRANCHES) }) {
        Text(stringResource(R.string.loopbound_builds_browse))
    }
    TextButton(onClick = { open(BOOKWAVE_APK_BUILDS) }) {
        Text(stringResource(R.string.loopbound_builds_workflow))
    }
    val variant = if (BuildConfig.DEBUG) "debug" else "release"
    UpdateMessage(stringResource(R.string.loopbound_builds_workflow_help, variant))
    if (linkUnavailable) UpdateMessage(R.string.loopbound_builds_browser_error)
}

@Composable
private fun LoopboundApkInstall(state: UpdateState, onInstall: (File) -> Unit) {
    when (state) {
        UpdateState.Checking -> UpdateProgress(R.string.loopbound_builds_verifying)

        UpdateState.Invalid -> UpdateMessage(R.string.loopbound_builds_invalid)

        UpdateState.Unavailable -> UpdateMessage(R.string.loopbound_builds_unavailable)

        is UpdateState.Ready -> {
            UpdateMessage(R.string.loopbound_builds_install_help)
            TextButton(onClick = { onInstall(state.apk) }) {
                Text(stringResource(R.string.loopbound_builds_install))
            }
        }

        UpdateState.Idle, UpdateState.Current, UpdateState.Downloading, is UpdateState.Available -> Unit
    }
}
