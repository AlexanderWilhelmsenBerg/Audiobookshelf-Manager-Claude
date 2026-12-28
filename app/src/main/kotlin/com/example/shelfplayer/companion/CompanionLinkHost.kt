package com.example.shelfplayer.companion

import android.content.Context
import android.os.Bundle
import android.os.IBinder
import com.example.shelfplayer.core.common.dispatcher.Dispatcher
import com.example.shelfplayer.core.common.dispatcher.ShelfDispatcher
import com.example.shelfplayer.core.database.dao.ProfileDao
import com.example.shelfplayer.core.database.entity.ProfileEntity
import com.example.shelfplayer.core.model.AppError
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.ProfileRole
import com.example.shelfplayer.core.model.auth.SessionStatus
import com.example.shelfplayer.data.auth.SessionTokenProvider
import com.example.shelfplayer.domain.lock.ProfileLockGuard
import com.example.shelfplayer.domain.repository.AuthRepository
import com.example.shelfplayer.domain.repository.PreferencesRepository
import com.example.shelfplayer.domain.repository.ProfileLockRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
internal class CompanionLinkHost @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val profiles: ProfileDao,
    private val preferences: PreferencesRepository,
    private val locks: ProfileLockRepository,
    private val activeLock: ProfileLockGuard,
    private val tokens: SessionTokenProvider,
    private val auth: AuthRepository,
    @param:Dispatcher(ShelfDispatcher.Io) private val io: CoroutineDispatcher,
) {
    private val storage = context.getSharedPreferences("companion-approval", Context.MODE_PRIVATE)
    private val _isLinked = MutableStateFlow(storage.contains(GRANT))
    val isLinked = _isLinked.asStateFlow()

    private val car = CompanionCarPlayback()
    val companionPlaying = car.playing

    @Synchronized
    fun reportPlayback(installation: String, token: IBinder?) {
        car.update(installation, playbackInstallation(), token)
    }

    fun playbackInstallation(): String? =
        CompanionLinkProtocol.installation(storage.getString(GRANT, null)?.substringBefore(':'))

    suspend fun eligibleProfiles(): List<ProfileEntity> = withContext(io) {
        if (activeLock.isActiveProfileLocked()) return@withContext emptyList()
        profiles.observeProfiles().first().filter { eligible(it) && snapshot(it) != null }
    }

    suspend fun approve(installation: String, profileId: ProfileId): Boolean = withContext(io) {
        if (activeLock.isActiveProfileLocked()) return@withContext false
        val profile = profiles.findProfile(profileId.value) ?: return@withContext false
        if (!eligible(profile) || snapshot(profile) == null) return@withContext false
        saveGrant("$installation:${profileId.value}")
    }

    suspend fun revoke(): Boolean = withContext(io) { saveGrant(null) }

    @Synchronized
    private fun saveGrant(grant: String?): Boolean {
        val stored = storage.edit().putString(GRANT, grant).commit()
        if (stored) {
            car.clear()
            _isLinked.value = grant != null
        }
        return stored
    }

    suspend fun respond(installation: String, rejected: String?): Bundle? {
        val grant = storage.getString(GRANT, null) ?: return null
        val profile = approvedProfile(grant, installation) ?: return null
        return when (val result = renewIfRejected(ProfileId(profile.profileId), rejected)) {
            is AppResult.Success -> {
                if (result.value == SessionStatus.Active) readSnapshot(grant, installation) else null
            }

            is AppResult.Failure -> if (result.error is AppError.Authentication) null else CompanionLinkProtocol.retry()
        }
    }

    private suspend fun renewIfRejected(profileId: ProfileId, rejected: String?): AppResult<SessionStatus> =
        if (rejected != null && tokens.accessTokenFor(profileId)?.value == rejected) {
            auth.renewSession(profileId)
        } else {
            AppResult.Success(SessionStatus.Active)
        }

    private suspend fun readSnapshot(grant: String, installation: String): Bundle? =
        approvedProfile(grant, installation)?.let { snapshot(it) }?.encode()
            ?.takeIf { storage.getString(GRANT, null) == grant }

    private suspend fun approvedProfile(grant: String, installation: String): ProfileEntity? {
        if (!grant.startsWith("$installation:") || storage.getString(GRANT, null) != grant) return null
        return profiles.findProfile(grant.substringAfter(':'))?.takeIf { eligible(it) }
    }

    private suspend fun eligible(profile: ProfileEntity): Boolean =
        isCompanionListener(profile) && !locks.hasPasscode(ProfileId(profile.profileId))

    private suspend fun snapshot(profile: ProfileEntity): CompanionSnapshot? {
        val profileId = ProfileId(profile.profileId)
        val server = profiles.findServer(profile.serverId)?.takeIf { it.baseUrl.startsWith("https://") } ?: return null
        val childMode = preferences.observeChildModes().first()[profileId]?.takeIf { it.enabled } ?: return null
        val access = tokens.accessTokenFor(profileId) ?: return null
        return CompanionSnapshot(profile, server, childMode, access)
    }

    private companion object {
        const val GRANT = "grant-v1"
    }
}

/** A bearer permits everything the server allows for its account. Approve child listener accounts only. */
internal fun isCompanionListener(profile: ProfileEntity): Boolean =
    !profile.isFixture && !profile.requiresReauthentication &&
        profile.role == ProfileRole.Listener.name && profile.accountType in setOf("user", "guest") &&
        !profile.canUpdate && !profile.canDelete && !profile.canUpload
