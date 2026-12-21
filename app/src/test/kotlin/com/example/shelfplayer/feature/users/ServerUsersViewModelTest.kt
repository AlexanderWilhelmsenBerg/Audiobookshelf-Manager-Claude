package com.example.shelfplayer.feature.users

import androidx.lifecycle.viewModelScope
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.NewServerUser
import com.example.shelfplayer.core.model.Profile
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.ProfileRole
import com.example.shelfplayer.core.model.Server
import com.example.shelfplayer.core.model.ServerId
import com.example.shelfplayer.core.model.ServerUser
import com.example.shelfplayer.domain.repository.ProfileRepository
import com.example.shelfplayer.domain.repository.ServerUserDirectory
import com.example.shelfplayer.domain.repository.ServerUserRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ServerUsersViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val profiles = Profiles()
    private val users = Users()
    private lateinit var viewModel: ServerUsersViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        viewModel = ServerUsersViewModel(users, profiles)
    }

    @After
    fun tearDown() {
        viewModel.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun `an admin can reset a listener but cannot edit root`() = runTest(dispatcher) {
        runCurrent()
        val root = viewModel.uiState.value.rows.first { it.user.id == "root" }
        assertFalse(root.canSetPassword)
        viewModel.openPasswordEditor("root")
        assertNull(viewModel.uiState.value.passwordTarget)

        viewModel.openPasswordEditor("listener")
        viewModel.setPassword("new-password", currentPassword = null)
        runCurrent()

        assertEquals(listOf(PasswordWrite(ADMIN.id, "listener", false)), users.writes)
        assertTrue(viewModel.uiState.value.passwordChanged)
        assertNull(viewModel.uiState.value.passwordTarget)
    }

    @Test
    fun `changing the selected admin profile clears the open password form`() = runTest(dispatcher) {
        runCurrent()
        viewModel.openPasswordEditor("admin")
        assertTrue(viewModel.uiState.value.passwordTarget?.isCurrentUser == true)

        profiles.active.value = ADMIN.copy(id = ProfileId("second-admin"), serverId = ServerId("second-server"))
        runCurrent()
        viewModel.setPassword("new-password", currentPassword = "old-password")
        runCurrent()

        assertNull(viewModel.uiState.value.passwordTarget)
        assertTrue(users.writes.isEmpty())
    }

    private class Profiles : ProfileRepository {
        val active = MutableStateFlow<Profile?>(ADMIN)

        override fun observeActiveProfile() = active

        override fun observeProfiles() = flowOf(listOf(ADMIN))

        override fun observeServers() = flowOf(emptyList<Server>())

        override suspend fun activeProfileId() = active.value?.id

        override suspend fun setActiveProfile(profileId: ProfileId): AppResult<Unit> = error("Unused in this test")
    }

    private class Users : ServerUserRepository {
        val writes = mutableListOf<PasswordWrite>()

        override suspend fun list(profileId: ProfileId): AppResult<ServerUserDirectory> = AppResult.Success(
            ServerUserDirectory(
                "admin",
                listOf(user("root", "root"), user("admin", "admin"), user("listener", "user")),
            ),
        )

        override suspend fun create(profileId: ProfileId, user: NewServerUser): AppResult<ServerUser> =
            error("Unused in this test")

        override suspend fun setActive(profileId: ProfileId, userId: String, isActive: Boolean): AppResult<Unit> =
            error("Unused in this test")

        override suspend fun setPassword(
            profileId: ProfileId,
            userId: String,
            newPassword: String,
            currentPassword: String?,
        ): AppResult<Unit> {
            writes += PasswordWrite(profileId, userId, currentPassword != null)
            return AppResult.Success(Unit)
        }
    }

    private data class PasswordWrite(val profileId: ProfileId, val userId: String, val hasCurrentPassword: Boolean)

    private companion object {
        val ADMIN = Profile(
            id = ProfileId("profile-admin"),
            serverId = ServerId("server"),
            username = "admin",
            displayName = "Admin",
            role = ProfileRole.Admin,
            requiresReauthentication = false,
            lastUsedAt = null,
            isFixture = false,
        )

        fun user(id: String, accountType: String) = ServerUser(
            id = id,
            username = id,
            accountType = accountType,
            isActive = true,
            isLocked = false,
            canDownload = false,
            canUpdate = false,
            canDelete = false,
            canUpload = false,
            hasAllLibraryAccess = false,
            accessibleLibraryIds = emptyList(),
        )
    }
}
