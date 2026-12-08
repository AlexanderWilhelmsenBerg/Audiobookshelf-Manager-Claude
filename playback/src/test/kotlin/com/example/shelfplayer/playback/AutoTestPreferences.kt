package com.example.shelfplayer.playback

import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.settings.ChildModeSettings
import com.example.shelfplayer.domain.repository.PreferencesRepository
import kotlinx.coroutines.flow.MutableStateFlow

internal class AutoTestPreferences(initial: Map<ProfileId, ChildModeSettings> = emptyMap()) :
    PreferencesRepository by unusedPlaybackDependency() {
    private val childModes = MutableStateFlow(initial)

    override fun observeChildModes() = childModes
}
