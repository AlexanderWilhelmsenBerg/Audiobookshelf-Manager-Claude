package com.example.shelfplayer.data.auth

import com.example.shelfplayer.core.common.dispatcher.Dispatcher
import com.example.shelfplayer.core.common.dispatcher.ShelfDispatcher
import com.example.shelfplayer.core.database.dao.ProfileDao
import com.example.shelfplayer.core.model.AppError
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.NewServerUser
import com.example.shelfplayer.core.model.Profile
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.ProfileRole
import com.example.shelfplayer.core.model.ServerUser
import com.example.shelfplayer.core.model.asFailure
import com.example.shelfplayer.core.model.map
import com.example.shelfplayer.core.network.gateway.AudiobookshelfGateway
import com.example.shelfplayer.domain.lock.ProfileLockGuard
import com.example.shelfplayer.domain.repository.AuthRepository
import com.example.shelfplayer.domain.repository.ProfileRepository
import com.example.shelfplayer.domain.repository.ServerUserDirectory
import com.example.shelfplayer.domain.repository.ServerUserRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * PRODUCT_SPEC EPIC USER — server accounts, read fresh and never stored.
 *
 * ### The permission is checked here as well as by the server
 *
 * PRODUCT_SPEC principle 4 enforces permissions twice, and this is the second place. The server refuses a
 * non-admin with a `403`, and that would be enough to keep the data safe — but a screen that opens, spins
 * and then says "forbidden" is worse than one that never offers itself, and an administrator's account list
 * is the last screen anybody should have to probe for.
 *
 * The check is on the account **type** rather than on any grant, matching what the server actually gates
 * on: an account with every permission set is still refused if its type is `user`.
 */
@Singleton
class DefaultServerUserRepository @Inject constructor(
    private val gateway: AudiobookshelfGateway,
    private val profiles: ProfileRepository,
    private val profileDao: ProfileDao,
    private val auth: AuthRepository,
    private val lock: ProfileLockGuard,
    @param:Dispatcher(ShelfDispatcher.Io) private val ioDispatcher: CoroutineDispatcher,
) : ServerUserRepository {

    override suspend fun list(profileId: ProfileId): AppResult<ServerUserDirectory> = withAdmin(profileId) { profile ->
        val currentUserId = profileDao.findProfile(profile.id.value)?.remoteUserId
        gateway.management.listUsers(profile.id).map { ServerUserDirectory(currentUserId, it) }
    }

    override suspend fun create(profileId: ProfileId, user: NewServerUser): AppResult<ServerUser> =
        withAdmin(profileId) { profile -> gateway.management.createUser(profile.id, user) }

    override suspend fun setActive(profileId: ProfileId, userId: String, isActive: Boolean): AppResult<Unit> =
        withAdmin(profileId) { profile ->
            if (!isActive && profileDao.findProfile(profile.id.value)?.remoteUserId == userId) {
                AppError.Validation(summary = "You cannot disable the administrator account you are using.").asFailure()
            } else {
                gateway.management.setUserActive(profile.id, userId, isActive)
            }
        }

    override suspend fun setPassword(
        profileId: ProfileId,
        userId: String,
        newPassword: String,
        currentPassword: String?,
    ): AppResult<Unit> = withAdmin(profileId) { profile ->
        val currentUserId = profileDao.findProfile(profile.id.value)?.remoteUserId
        when {
            currentUserId.isNullOrBlank() ->
                AppError.ApiCompatibility(summary = "The server did not identify the signed-in account.").asFailure()

            newPassword.isBlank() -> AppError.Validation(summary = "Enter a new password.").asFailure()

            userId == currentUserId && currentPassword != null ->
                auth.changeOwnPassword(profile.id, currentPassword, newPassword)

            userId != currentUserId && currentPassword == null ->
                gateway.management.setUserPassword(profile.id, userId, newPassword)

            else -> AppError.Validation(summary = "The selected account changed. Open the password form again.")
                .asFailure()
        }
    }

    private suspend fun <T> withAdmin(
        expectedProfile: ProfileId,
        block: suspend (Profile) -> AppResult<T>,
    ): AppResult<T> = withContext(ioDispatcher) {
        val profile = profiles.observeActiveProfile().first()
            ?: return@withContext AppError.Authentication(summary = "Sign in to a server first.").asFailure()
        if (profile.id != expectedProfile || profile.requiresReauthentication) {
            return@withContext AppError.Authentication(summary = "Open server accounts from the signed-in profile.")
                .asFailure()
        }
        if (profile.role != ProfileRole.Admin) {
            return@withContext AppError.Authorization(
                summary = "Only an administrator can manage accounts on this server.",
                missingPermission = "user.manage",
            ).asFailure()
        }
        if (lock.isActiveProfileLocked()) {
            return@withContext AppError.Security(summary = "Unlock the administrator profile to manage users.")
                .asFailure()
        }
        block(profile)
    }
}
