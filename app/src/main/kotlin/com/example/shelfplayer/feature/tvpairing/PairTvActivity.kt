package com.example.shelfplayer.feature.tvpairing

import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.shelfplayer.AppLocale
import com.example.shelfplayer.AppViewModel
import com.example.shelfplayer.BuildConfig
import com.example.shelfplayer.core.designsystem.theme.ShelfPlayerTheme
import com.example.shelfplayer.feature.lock.LockCurtain
import com.example.shelfplayer.feature.lock.LockViewModel
import com.example.shelfplayer.feature.lock.RecentsPrivacy
import com.example.shelfplayer.ui.visualStyle
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import dagger.hilt.android.AndroidEntryPoint

internal fun supportsTvPairingFrom(uiMode: Int): Boolean = !BuildConfig.BOOKWAVE_COMPANION &&
    (uiMode and Configuration.UI_MODE_TYPE_MASK) != Configuration.UI_MODE_TYPE_TELEVISION

/** AUTH-001 — sign in on the phone and hand the TV a freshly issued session. */
@AndroidEntryPoint
class PairTvActivity : ComponentActivity() {
    private val pairing: PairTvViewModel by viewModels()
    private val passwords by lazy { PairTvPasswordManager(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!supportsTvPairingFrom(resources.configuration.uiMode)) {
            finish()
            return
        }
        if (RecentsPrivacy.isSupported()) setRecentsScreenshotEnabled(false)
        intent.getStringExtra(TV_PAIRING_LINK_EXTRA)?.let(pairing::openLink)
        intent.removeExtra(TV_PAIRING_LINK_EXTRA)
        setContent { PairTvContent(pairing, passwords, onScan = ::scan, onClose = ::finish) }
    }

    private fun scan() {
        val viewModel = pairing
        if (!viewModel.startScan()) return
        if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(this) != ConnectionResult.SUCCESS) {
            viewModel.onScanClosed(PairTvMessage.ScannerUnavailable)
            return
        }
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .enableAutoZoom()
            .build()
        GmsBarcodeScanning.getClient(this, options).startScan()
            .addOnSuccessListener { viewModel.onScanned(it.rawValue) }
            .addOnCanceledListener { viewModel.onScanClosed() }
            .addOnFailureListener { viewModel.onScanClosed(PairTvMessage.ScannerUnavailable) }
    }
}

@Composable
private fun PairTvContent(
    pairing: PairTvViewModel,
    passwords: PairTvPasswordManager,
    onScan: () -> Unit,
    onClose: () -> Unit,
    app: AppViewModel = hiltViewModel(),
    lock: LockViewModel = hiltViewModel(),
) {
    val appearance by app.state.collectAsStateWithLifecycle()
    val protection by lock.state.collectAsStateWithLifecycle()
    val dark = appearance.resolveDarkTheme(isSystemInDarkTheme())
    AppLocale(appearance.language) {
        ShelfPlayerTheme(
            darkTheme = dark,
            accent = appearance.accentArgbFor(dark)?.let(::Color),
            dynamicColor = appearance.dynamicColor,
            design = appearance.design.visualStyle(),
            textContrast = appearance.textContrast.contrast,
        ) {
            when {
                !protection.isResolved -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }

                protection.locked != null -> LockCurtain(viewModel = lock)

                else -> PairTvRoute(pairing, passwords, onScan, onClose)
            }
        }
    }
}
