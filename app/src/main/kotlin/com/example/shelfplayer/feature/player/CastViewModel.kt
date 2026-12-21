package com.example.shelfplayer.feature.player

import androidx.lifecycle.ViewModel
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.feature.tvpairing.TvBookHandoff
import com.example.shelfplayer.feature.tvpairing.TvPairingTarget
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
internal class CastViewModel @Inject constructor(private val handoff: TvBookHandoff) : ViewModel() {
    fun currentSource() = handoff.currentSource()

    suspend fun transfer(source: TvBookHandoff.Source?, target: TvPairingTarget): Boolean =
        source != null && handoff.send(source, target) is AppResult.Success
}
