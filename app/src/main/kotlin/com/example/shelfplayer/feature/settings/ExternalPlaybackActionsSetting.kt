package com.example.shelfplayer.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.shelfplayer.R
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.domain.repository.PreferencesRepository
import com.example.shelfplayer.domain.repository.ProfileRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@Composable
internal fun ExternalPlaybackActionsSetting(viewModel: ExternalPlaybackActionsViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val writeFailed by viewModel.writeFailed.collectAsStateWithLifecycle()
    val profile = state ?: return
    SwitchRow(
        label = stringResource(R.string.system_actions_automation),
        checked = profile.enabled,
        summary = stringResource(R.string.system_actions_automation_help),
        onCheckedChange = { viewModel.set(profile.id, it) },
    )
    if (writeFailed) Hint(text = stringResource(R.string.system_actions_failed))
}

@HiltViewModel
internal class ExternalPlaybackActionsViewModel @Inject constructor(
    profiles: ProfileRepository,
    private val preferences: PreferencesRepository,
) : ViewModel() {
    @OptIn(ExperimentalCoroutinesApi::class)
    val state = profiles.observeActiveProfile().flatMapLatest { profile ->
        if (profile == null) {
            flowOf(null)
        } else {
            preferences.observeExternalPlaybackActions(profile.id)
                .map { enabled -> ExternalPlaybackActionsUi(profile.id, enabled) }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val writeFailed = MutableStateFlow(false)

    fun set(profileId: ProfileId, enabled: Boolean) {
        viewModelScope.launch {
            writeFailed.value = preferences.setExternalPlaybackActions(profileId, enabled) is AppResult.Failure
        }
    }
}

internal data class ExternalPlaybackActionsUi(val id: ProfileId, val enabled: Boolean)
