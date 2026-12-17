package com.example.shelfplayer.feature.tv

import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.shelfplayer.R

@Composable
internal fun BookWaveTvPairingRoute(
    state: TvPairingScreenState,
    viewModel: BookWaveTvPairingViewModel,
    window: Window,
    onPaired: () -> Unit,
) {
    // The active QR is a short-lived pairing credential, including on TVs below the Recents API.
    DisposableEffect(window) {
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        val hadSecureFlag = window.attributes.flags and flag != 0
        window.addFlags(flag)
        onDispose { if (!hadSecureFlag) window.clearFlags(flag) }
    }
    LaunchedEffect(state) {
        // The coordinator returns only after the phone has been sent an acknowledgment.
        if (state == TvPairingScreenState.Completed && viewModel.consumeCompletion()) onPaired()
    }
    BackHandler(enabled = state != TvPairingScreenState.Completed, onBack = viewModel::cancel)
    BookWaveTvPairingScreen(state = state, onRetry = viewModel::start, onCancel = viewModel::cancel)
}

@Composable
internal fun BookWaveTvPairingScreen(
    state: TvPairingScreenState,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
) {
    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(48.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
        ) {
            TvHeading(stringResource(R.string.tv_pair_title))
            when (state) {
                TvPairingScreenState.Idle, TvPairingScreenState.Preparing, TvPairingScreenState.Completed -> {
                    CircularProgressIndicator()
                    Text(
                        text = stringResource(R.string.tv_pair_preparing),
                        style = MaterialTheme.typography.titleLarge,
                    )
                }

                is TvPairingScreenState.Ready -> TvPairingCode(state)

                TvPairingScreenState.Expired -> TvPairingNotice(R.string.tv_pair_expired)

                TvPairingScreenState.Failed -> TvPairingNotice(R.string.tv_pair_failed)
            }
            if (state != TvPairingScreenState.Completed) {
                val canRetry = state == TvPairingScreenState.Expired || state == TvPairingScreenState.Failed
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (canRetry) TvAction(stringResource(R.string.tv_pair_new_code), onRetry, initialFocus = true)
                    TvAction(stringResource(R.string.tv_pair_cancel), onCancel, initialFocus = !canRetry)
                }
            }
        }
    }
}

@Composable
private fun TvPairingCode(state: TvPairingScreenState.Ready) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(32.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(stringResource(R.string.tv_pair_phone_settings), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.tv_pair_same_network), style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(R.string.tv_pair_compare), style = MaterialTheme.typography.titleMedium)
            Text(
                text = state.comparisonCode,
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Image(
            bitmap = state.qr,
            contentDescription = stringResource(R.string.tv_pair_qr_description),
            modifier = Modifier.size(224.dp),
            filterQuality = FilterQuality.None,
        )
    }
}

@Composable
private fun TvPairingNotice(message: Int) {
    Text(
        text = stringResource(message),
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}
