package com.example.shelfplayer.feature.tv

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.shelfplayer.AppLocale
import com.example.shelfplayer.AppViewModel
import com.example.shelfplayer.BuildConfig
import com.example.shelfplayer.MainActivity
import com.example.shelfplayer.core.designsystem.theme.BookWaveDesign
import com.example.shelfplayer.core.designsystem.theme.ShelfPlayerTheme
import com.example.shelfplayer.feature.browse.LocalCoverUrls
import com.example.shelfplayer.feature.browse.coverUrlsFor
import com.example.shelfplayer.feature.lock.LockCurtain
import com.example.shelfplayer.feature.lock.LockViewModel
import com.example.shelfplayer.feature.lock.RecentsPrivacy
import com.example.shelfplayer.playback.PlaybackController
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

/** LIB-002 / PLAY-001 — the launcher on Android TV; playback outlives the window in the media service. */
@AndroidEntryPoint
class BookWaveTvActivity : ComponentActivity() {
    @Inject lateinit var playback: PlaybackController
    private val pairing: BookWaveTvPairingViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!isTvEntryAvailable()) {
            finish()
            return
        }

        if (RecentsPrivacy.isSupported()) setRecentsScreenshotEnabled(false)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { playback.observeExistingSessions() }
        }
        setContent {
            TvContent(
                pairing = pairing,
                window = window,
                onOpenLibrary = {
                    startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
                },
            )
        }
    }

    override fun onStop() {
        if (!isChangingConfigurations && isTvEntryAvailable()) pairing.onActivityStopped()
        super.onStop()
    }

    private fun isTvEntryAvailable(): Boolean {
        val mode = resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
        return !BuildConfig.BOOKWAVE_COMPANION && mode == Configuration.UI_MODE_TYPE_TELEVISION
    }
}

@Composable
private fun TvContent(
    pairing: BookWaveTvPairingViewModel,
    window: Window,
    onOpenLibrary: () -> Unit,
    app: AppViewModel = hiltViewModel(),
    lock: LockViewModel = hiltViewModel(),
) {
    val appearance by app.state.collectAsStateWithLifecycle()
    val protection by lock.state.collectAsStateWithLifecycle()
    val pairingState by pairing.state.collectAsStateWithLifecycle()
    val locked = !protection.isResolved || protection.locked != null
    val showOffer = pairingState != TvPairingScreenState.Idle && !(locked && pairing.receivingBook)
    LaunchedEffect(locked) { if (locked && pairing.receivingBook) pairing.cancel() }
    AppLocale(appearance.language) {
        ShelfPlayerTheme(darkTheme = true, dynamicColor = false, design = BookWaveDesign.Editorial) {
            when {
                showOffer -> BookWaveTvPairingRoute(
                    state = pairingState,
                    viewModel = pairing,
                    window = window,
                    onPaired = onOpenLibrary,
                )

                !protection.isResolved -> TvLoading()

                protection.locked != null -> LockCurtain(viewModel = lock)

                else -> CompositionLocalProvider(LocalCoverUrls provides coverUrlsFor(appearance.serverBaseUrls)) {
                    BookWaveTvRoute(onOpenLibrary, pairing::start, pairing::receiveBook)
                }
            }
        }
    }
}
