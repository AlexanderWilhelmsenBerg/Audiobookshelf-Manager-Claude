package com.example.shelfplayer.feature.tvpairing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.shelfplayer.R
import com.example.shelfplayer.core.designsystem.layout.contentWidth

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PairTvRoute(viewModel: PairTvViewModel, onScan: () -> Unit, onClose: () -> Unit) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val savedServers by viewModel.savedServers.collectAsStateWithLifecycle()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.pair_tv_title)) },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.navigate_back))
                    }
                },
            )
        },
    ) { padding ->
        Box(
            modifier = Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier.contentWidth().padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when (state.step) {
                    PairTvStep.Scan -> PairTvScan(state.isBusy, onScan)

                    PairTvStep.Confirm -> PairTvConfirm(
                        checkNotNull(state.code),
                        viewModel::confirmCode,
                        viewModel::reset,
                    )

                    PairTvStep.Server -> PairTvAddress(state, savedServers, viewModel)

                    PairTvStep.SignIn -> PairTvCredentials(
                        state,
                        savedServers.firstOrNull { it.address == state.address }?.usernames.orEmpty(),
                        viewModel,
                    )

                    PairTvStep.Complete -> PairTvComplete(onClose)
                }
                PairTvFeedback(state)
            }
        }
    }
}

@Composable
private fun PairTvScan(isBusy: Boolean, onScan: () -> Unit) {
    Text(stringResource(R.string.pair_tv_scan_prompt))
    Button(onClick = onScan, enabled = !isBusy, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.pair_tv_scan))
    }
}

@Composable
private fun PairTvConfirm(code: String, onConfirm: () -> Unit, onReset: () -> Unit) {
    Text(stringResource(R.string.pair_tv_compare))
    Text(code, style = MaterialTheme.typography.headlineMedium)
    Button(onClick = onConfirm, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.pair_tv_code_matches))
    }
    TextButton(onClick = onReset, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.pair_tv_scan_again))
    }
}

@Composable
private fun PairTvAddress(state: PairTvState, saved: List<PairTvSavedServer>, viewModel: PairTvViewModel) {
    Text(stringResource(R.string.pair_tv_server_prompt))
    val canCheck = state.address.isNotBlank() && !state.isBusy
    OutlinedTextField(
        value = state.address,
        onValueChange = viewModel::changeAddress,
        label = { Text(stringResource(R.string.sign_in_server_label)) },
        singleLine = true,
        enabled = !state.isBusy,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = { if (canCheck) viewModel.checkAddress() }),
        modifier = Modifier.fillMaxWidth(),
    )
    Button(onClick = { viewModel.checkAddress() }, enabled = canCheck, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.sign_in_continue))
    }
    if (saved.isNotEmpty()) {
        Text(stringResource(R.string.sign_in_known_servers), style = MaterialTheme.typography.titleSmall)
        saved.forEach { server ->
            TextButton(
                onClick = { viewModel.checkAddress(server.address) },
                enabled = !state.isBusy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(server.address)
            }
        }
    }
}

@Composable
private fun PairTvCredentials(state: PairTvState, savedUsernames: List<String>, viewModel: PairTvViewModel) {
    // The secret stays in the visible form until submission and never enters a saved-state bundle or the
    // view model's UI state. Clearing it at submit also leaves failed authentication ready for a fresh entry.
    var password by remember { mutableStateOf("") }
    val canPair = state.username.isNotBlank() && password.isNotEmpty() && !state.isBusy
    val submit = {
        viewModel.pair(password)
        password = ""
    }
    Text(stringResource(R.string.pair_tv_sign_in_prompt, state.address))
    Text(stringResource(R.string.sign_in_encrypted), style = MaterialTheme.typography.bodySmall)
    OutlinedTextField(
        value = state.username,
        onValueChange = viewModel::changeUsername,
        label = { Text(stringResource(R.string.sign_in_username_label)) },
        singleLine = true,
        enabled = !state.isBusy,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth(),
    )
    if (savedUsernames.size > 1) {
        savedUsernames.forEach { username ->
            TextButton(onClick = { viewModel.changeUsername(username) }, enabled = !state.isBusy) {
                Text(username)
            }
        }
    }
    OutlinedTextField(
        value = password,
        onValueChange = { password = it },
        label = { Text(stringResource(R.string.sign_in_password_label)) },
        singleLine = true,
        enabled = !state.isBusy,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = { if (canPair) submit() }),
        modifier = Modifier.fillMaxWidth(),
    )
    Button(onClick = submit, enabled = canPair, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.pair_tv_submit))
    }
    TextButton(onClick = viewModel::changeServer, enabled = !state.isBusy, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.sign_in_change_server))
    }
}

@Composable
private fun PairTvComplete(onClose: () -> Unit) {
    Text(
        stringResource(R.string.pair_tv_complete),
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
    Button(onClick = onClose, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.pair_tv_done))
    }
}

@Composable
private fun PairTvFeedback(state: PairTvState) {
    state.message?.let { error ->
        Text(
            text = stringResource(error.label),
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
        )
    }
    if (state.isBusy) CircularProgressIndicator()
}
