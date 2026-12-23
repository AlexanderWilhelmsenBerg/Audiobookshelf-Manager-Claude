package com.example.shelfplayer.feature.player

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.feature.tvpairing.SavedTv
import com.example.shelfplayer.feature.tvpairing.SavedTvLinks
import com.example.shelfplayer.feature.tvpairing.TvBookHandoff
import com.example.shelfplayer.feature.tvpairing.TvOp
import com.example.shelfplayer.feature.tvpairing.TvPairingTarget
import com.example.shelfplayer.feature.tvpairing.TvRemoteClient
import com.example.shelfplayer.feature.tvpairing.TvReport
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

internal val LocalTvRemote = staticCompositionLocalOf<CastViewModel?> { null }
internal val LocalPhoneOutputs = staticCompositionLocalOf<OutputControls?> { null }

internal data class RemoteCard(
    val name: String,
    val awayEnabled: Boolean,
    val report: TvReport? = null,
    val busy: Boolean = false,
    val uncertain: Boolean = false,
)

@HiltViewModel
internal class CastViewModel @Inject constructor(
    private val handoff: TvBookHandoff,
    private val links: SavedTvLinks,
    private val client: TvRemoteClient,
) : ViewModel() {
    private val card = MutableStateFlow<RemoteCard?>(null)
    val remote = card.asStateFlow()
    private var saved: SavedTv? = null
    private var work: Job? = null

    init {
        viewModelScope.launch {
            links.active.collect { link ->
                work?.cancel()
                saved = link
                card.value = link?.let { RemoteCard(it.link.name, it.link.away) }
            }
        }
    }

    fun control(op: TvOp) {
        val device = saved ?: return
        val before = card.value ?: return
        if (before.busy) return
        val source = currentSource()
        card.value = before.copy(busy = true, uncertain = false)
        work = viewModelScope.launch {
            val result = client.request(device, op, before.report, source)
            if (saved === device) {
                card.value = before.copy(report = result, busy = false, uncertain = result == null && op != TvOp.Check)
            }
        }
    }

    fun forget() {
        val device = saved ?: return
        work?.cancel()
        viewModelScope.launch { links.forget(device) }
    }

    suspend fun pair(target: TvPairingTarget, away: Boolean) = handoff.remember(target, away)

    fun currentSource() = handoff.currentSource()

    suspend fun transfer(source: TvBookHandoff.Source?, target: TvPairingTarget): Boolean =
        source != null && handoff.send(source, target) is AppResult.Success
}
