package com.example.shelfplayer.systemactions

import android.app.KeyguardManager
import android.content.Context
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.domain.lock.ProfileLockGuard
import com.example.shelfplayer.domain.repository.PlaybackOpenOwner
import com.example.shelfplayer.domain.repository.PreferencesRepository
import com.example.shelfplayer.domain.repository.ProfileRepository
import com.example.shelfplayer.domain.repository.capturePlaybackOpenOwner
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import javax.inject.Inject

internal class SystemActionPolicy @Inject constructor(
    @ApplicationContext context: Context,
    private val profiles: ProfileRepository,
    private val lock: ProfileLockGuard,
    private val preferences: PreferencesRepository,
) {
    private val keyguard = context.getSystemService(KeyguardManager::class.java)

    suspend fun owner(): PlaybackOpenOwner? = (profiles.capturePlaybackOpenOwner() as? AppResult.Success)?.value

    suspend fun denial(owner: PlaybackOpenOwner, needsOptIn: Boolean = false): SystemActionResult? = when {
        keyguard?.isDeviceLocked != false || lock.isActiveProfileLocked() -> SystemActionResult.Locked

        !owner.isCurrent(profiles) -> SystemActionResult.Unavailable

        needsOptIn && !preferences.observeExternalPlaybackActions(
            owner.profileId,
        ).first() -> SystemActionResult.Disabled

        else -> null
    }
}
