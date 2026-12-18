package com.example.shelfplayer.companion

import android.app.Activity
import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.shelfplayer.BuildConfig
import com.example.shelfplayer.R
import com.example.shelfplayer.core.designsystem.layout.contentWidth
import com.example.shelfplayer.playback.PlaybackController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@Composable
internal fun CompanionSetup(client: CompanionLinkClient, phase: CompanionLinkPhase) {
    var message by rememberSaveable { mutableStateOf<Int?>(null) }
    var checking by rememberSaveable { mutableStateOf(false) }
    var selectHost by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val approval = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val host = result.data?.getStringExtra(CompanionLinkProtocol.HOST)
        if (result.resultCode == Activity.RESULT_OK && host != null) {
            scope.launch {
                checking = true
                try {
                    if (!client.importFrom(host)) message = R.string.companion_import_failed
                } finally {
                    checking = false
                }
            }
        }
    }
    val launchApproval: (String) -> Unit = { host ->
        selectHost = false
        scope.launch {
            try {
                val intent = client.approvalIntent(host)
                if (intent == null) message = R.string.companion_import_failed else approval.launch(intent)
            } catch (_: ActivityNotFoundException) {
                message = R.string.companion_import_missing
            } catch (_: SecurityException) {
                message = R.string.companion_import_missing
            }
        }
    }
    CompanionPanel {
        Text(stringResource(R.string.companion_app_name), style = MaterialTheme.typography.headlineMedium)
        Text(stringResource(R.string.companion_import_summary))
        if (checking || phase == CompanionLinkPhase.Checking) {
            CircularProgressIndicator()
        } else if (selectHost) {
            for (host in client.hosts()) {
                Button(onClick = { launchApproval(host) }) { Text(stringResource(hostLabel(host))) }
            }
            TextButton(onClick = { selectHost = false }) { Text(stringResource(R.string.companion_cancel)) }
        } else {
            CompanionImportButton(client, launchApproval, onSelectHost = { selectHost = true }, onMissing = {
                message = R.string.companion_import_missing
            })
        }
        message?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun CompanionImportButton(
    client: CompanionLinkClient,
    launchApproval: (String) -> Unit,
    onSelectHost: () -> Unit,
    onMissing: () -> Unit,
) {
    Button(onClick = {
        val hosts = client.hosts()
        when (hosts.size) {
            0 -> onMissing()
            1 -> launchApproval(hosts.single())
            else -> onSelectHost()
        }
    }) {
        Text(stringResource(R.string.companion_import))
    }
}

@Composable
internal fun CompanionPanel(content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
            Column(
                modifier = Modifier.contentWidth().padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                content()
            }
        }
    }
}

@Composable
internal fun CompanionLinkedProfile(onBack: () -> Unit) {
    CompanionPanel {
        Text(stringResource(R.string.companion_app_name), style = MaterialTheme.typography.headlineMedium)
        Text(stringResource(R.string.companion_profile_managed))
        TextButton(onClick = onBack) { Text(stringResource(R.string.companion_back)) }
    }
}

private fun hostLabel(host: String): Int =
    if (host == CompanionLinkProtocol.BOOKWAVE_DEBUG) R.string.companion_source_debug else R.string.app_name

@Composable
internal fun CompanionLinkSetting() {
    if (BuildConfig.BOOKWAVE_COMPANION) return
    val viewModel: CompanionLinkSettingsViewModel = hiltViewModel()
    val linked by viewModel.linked.collectAsStateWithLifecycle()
    if (linked) {
        val state by viewModel.headsetStart.collectAsStateWithLifecycle()
        CompanionHeadsetPlay(state, viewModel::playInHeadset)
        TextButton(onClick = viewModel::revoke) { Text(stringResource(R.string.companion_unlink)) }
    }
}

@Composable
internal fun CompanionHeadsetPlay(state: HeadsetStart, onPlay: () -> Unit) {
    TextButton(onClick = onPlay, enabled = state != HeadsetStart.Starting) {
        Text(stringResource(R.string.companion_play_in_headset))
    }
    if (state == HeadsetStart.Unavailable) {
        Text(
            text = stringResource(R.string.companion_headset_unavailable),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

internal enum class HeadsetStart { Idle, Starting, Unavailable }

@HiltViewModel
internal class CompanionLinkSettingsViewModel @Inject constructor(
    private val host: CompanionLinkHost,
    private val playback: PlaybackController,
) : ViewModel() {
    val linked = host.isLinked
    private val _headsetStart = MutableStateFlow(HeadsetStart.Idle)
    val headsetStart = _headsetStart.asStateFlow()

    fun playInHeadset() {
        if (!linked.value || _headsetStart.value == HeadsetStart.Starting) return
        _headsetStart.value = HeadsetStart.Starting
        viewModelScope.launch {
            _headsetStart.value = if (playback.system.playInHeadset()) HeadsetStart.Idle else HeadsetStart.Unavailable
        }
    }

    fun revoke() {
        viewModelScope.launch { host.revoke() }
    }
}
