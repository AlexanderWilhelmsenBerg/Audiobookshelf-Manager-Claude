package com.example.shelfplayer.feature.tv

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.shelfplayer.core.common.dispatcher.Dispatcher
import com.example.shelfplayer.core.common.dispatcher.ShelfDispatcher
import com.example.shelfplayer.core.model.AppError
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.feature.tvpairing.SavedTvLinks
import com.example.shelfplayer.feature.tvpairing.TvBookHandoff
import com.example.shelfplayer.feature.tvpairing.TvPairingCoordinator
import com.example.shelfplayer.feature.tvpairing.TvPairingOffer
import com.example.shelfplayer.feature.tvpairing.tvPairingAppLink
import com.google.zxing.BarcodeFormat
import com.google.zxing.WriterException
import com.google.zxing.qrcode.QRCodeWriter
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** AUTH-001 / AUTH-003 — one pairing attempt, scoped to the visible TV activity. */
@HiltViewModel
internal class BookWaveTvPairingViewModel @Inject constructor(
    private val coordinator: TvPairingCoordinator,
    private val handoff: TvBookHandoff,
    private val links: SavedTvLinks,
    @param:Dispatcher(ShelfDispatcher.Default) private val defaultDispatcher: CoroutineDispatcher,
    @param:Dispatcher(ShelfDispatcher.MainImmediate) private val mainDispatcher: CoroutineDispatcher,
) : ViewModel() {
    private val _state = MutableStateFlow<TvPairingScreenState>(TvPairingScreenState.Idle)
    val state = _state.asStateFlow()
    private var attempt: Job? = null
    private var pending: CompletableDeferred<Boolean>? = null
    val hasPhone = links.active.map { it != null }

    fun forgetPhone() {
        cancel()
        viewModelScope.launch { links.active.first()?.let { links.forget(it) } }
    }

    fun decide(approved: Boolean) {
        pending?.complete(approved)
    }

    private suspend fun approve(away: Boolean): Boolean = withContext(mainDispatcher) {
        val code = (state.value as? TvPairingScreenState.Ready)?.comparisonCode ?: return@withContext false
        val decision = CompletableDeferred<Boolean>()
        pending = decision
        _state.value = TvPairingScreenState.Approval(away, code)
        try {
            decision.await()
        } finally {
            if (pending === decision) pending = null
        }
    }
    var receivingBook = false
        private set

    fun receiveBook() {
        if (state.value != TvPairingScreenState.Idle) return
        receivingBook = true
        start()
    }

    fun start() {
        when (state.value) {
            TvPairingScreenState.Idle, TvPairingScreenState.Expired, TvPairingScreenState.Failed -> Unit

            TvPairingScreenState.Preparing, is TvPairingScreenState.Ready,
            is TvPairingScreenState.Approval, TvPairingScreenState.Completed,
            -> return
        }
        val previous = attempt
        _state.value = TvPairingScreenState.Preparing
        attempt = viewModelScope.launch {
            // Wait for cancellation to close the old listener before offering a new code.
            previous?.join()
            val result = try {
                if (receivingBook) handoff.listen(::showOffer, ::approve) else coordinator.listen(::showOffer)
            } catch (_: WriterException) {
                AppResult.Failure(AppError.Validation(summary = "The TV pairing code could not be generated."))
            }
            currentCoroutineContext().ensureActive()
            _state.value = when (result) {
                is AppResult.Success -> TvPairingScreenState.Completed

                is AppResult.Failure -> if (result.error is AppError.Timeout) {
                    TvPairingScreenState.Expired
                } else {
                    TvPairingScreenState.Failed
                }
            }
        }
    }

    private suspend fun showOffer(offer: TvPairingOffer) {
        val qr = withContext(defaultDispatcher) {
            pairingQr(if (receivingBook) offer.qrValue else tvPairingAppLink(offer.qrValue))
        }
        withContext(mainDispatcher) { _state.value = TvPairingScreenState.Ready(qr, offer.confirmationCode) }
    }

    fun cancel() {
        attempt?.cancel()
        receivingBook = false
        _state.value = TvPairingScreenState.Idle
    }

    fun onActivityStopped() {
        if (state.value != TvPairingScreenState.Completed) cancel()
    }

    fun consumeCompletion(): Boolean {
        if (state.value != TvPairingScreenState.Completed) return false
        receivingBook = false
        _state.value = TvPairingScreenState.Idle
        return true
    }
}

internal sealed interface TvPairingScreenState {
    data object Idle : TvPairingScreenState

    data object Preparing : TvPairingScreenState

    class Ready(val qr: ImageBitmap, val comparisonCode: String) : TvPairingScreenState

    class Approval(val away: Boolean, val comparisonCode: String) : TvPairingScreenState

    data object Expired : TvPairingScreenState

    data object Failed : TvPairingScreenState

    data object Completed : TvPairingScreenState
}

private fun pairingQr(value: String): ImageBitmap {
    val matrix = QRCodeWriter().encode(value, BarcodeFormat.QR_CODE, QR_SIZE_PIXELS, QR_SIZE_PIXELS)
    val pixels = IntArray(matrix.width * matrix.height) { index ->
        if (matrix[index % matrix.width, index / matrix.width]) Color.BLACK else Color.WHITE
    }
    return Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888).asImageBitmap()
}

private const val QR_SIZE_PIXELS = 512
