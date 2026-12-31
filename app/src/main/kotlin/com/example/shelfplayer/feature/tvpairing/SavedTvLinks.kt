package com.example.shelfplayer.feature.tvpairing

import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.domain.repository.PlaybackOpenOwner
import kotlinx.coroutines.flow.Flow

internal class SavedTv(val owner: ProfileId, val link: TvLink)

/** AUTH-003. The feature handles profile-scoped TV links without access to storage or keys. */
internal interface SavedTvLinks {
    val active: Flow<SavedTv?>

    suspend fun isCurrent(saved: SavedTv): Boolean
    suspend fun save(owner: PlaybackOpenOwner, link: TvLink): Boolean
    suspend fun forget(saved: SavedTv)
    suspend fun pruneRemovedProfiles()
}
