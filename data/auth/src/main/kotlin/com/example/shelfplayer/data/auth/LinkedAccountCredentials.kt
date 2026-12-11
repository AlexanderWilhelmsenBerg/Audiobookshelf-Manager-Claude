package com.example.shelfplayer.data.auth

import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.auth.AuthToken
import com.example.shelfplayer.core.model.auth.SessionStatus

/** The linked install uses a memory-only credential supplied by its approved BookWave host. */
interface LinkedAccountCredentials {
    fun accessFor(profileId: ProfileId): AuthToken?

    suspend fun renew(profileId: ProfileId): AppResult<SessionStatus>
}
