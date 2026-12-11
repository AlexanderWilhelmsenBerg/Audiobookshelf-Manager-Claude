package com.example.shelfplayer.updates

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.shelfplayer.R
import java.io.File

@Composable
internal fun AppUpdateRow(viewModel: AppUpdateViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        when (val current = state) {
            UpdateState.Idle -> CheckButton(viewModel::check)

            UpdateState.Checking -> UpdateProgress(R.string.app_update_checking)

            UpdateState.Current -> {
                UpdateMessage(R.string.app_update_current)
                CheckButton(viewModel::check)
            }

            is UpdateState.Available -> {
                Text(
                    stringResource(R.string.app_update_available, current.update.versionCode),
                    style = MaterialTheme.typography.bodyMedium,
                )
                TextButton(onClick = viewModel::download) { Text(stringResource(R.string.app_update_download)) }
            }

            UpdateState.Downloading -> UpdateProgress(R.string.app_update_downloading)

            is UpdateState.Ready -> {
                UpdateMessage(R.string.app_update_install_help)
                TextButton(
                    onClick = {
                        openInstaller(context, current.apk, viewModel)
                    },
                ) { Text(stringResource(R.string.app_update_install)) }
            }

            UpdateState.Unavailable, UpdateState.Invalid -> {
                val message = if (current ==
                    UpdateState.Invalid
                ) {
                    R.string.app_update_invalid
                } else {
                    R.string.app_update_error
                }
                UpdateMessage(message)
                CheckButton(viewModel::check)
            }
        }
    }
    LoopboundBuildsSettings(viewModel)
}

@Composable
private fun CheckButton(onCheck: () -> Unit) {
    TextButton(onClick = onCheck) { Text(stringResource(R.string.app_update_check)) }
}

@Composable
internal fun UpdateProgress(message: Int) {
    CircularProgressIndicator(Modifier.padding(8.dp))
    UpdateMessage(message)
}

@Composable
internal fun UpdateMessage(message: Int) = UpdateMessage(stringResource(message))

@Composable
internal fun UpdateMessage(message: String) {
    Text(message, style = MaterialTheme.typography.bodyMedium)
}

internal fun openInstaller(
    context: Context,
    apk: File,
    viewModel: AppUpdateViewModel,
    onUnavailable: () -> Unit = viewModel::installUnavailable,
) {
    if (!apk.isFile) {
        onUnavailable()
        return
    }
    try {
        val intent = if (context.packageManager.canRequestPackageInstalls()) {
            viewModel.installIntent(apk)
        } else {
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri())
        }
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        onUnavailable()
    } catch (_: SecurityException) {
        onUnavailable()
    }
}
