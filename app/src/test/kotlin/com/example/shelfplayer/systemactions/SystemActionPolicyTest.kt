package com.example.shelfplayer.systemactions

import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.Profile
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.Server
import com.example.shelfplayer.domain.repository.ProfileRepository
import com.example.shelfplayer.testing.FakePreferences
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SystemActionPolicyTest {
    private val context = RuntimeEnvironment.getApplication()
    private val profiles = TestProfiles()
    private val settings = FakePreferences()
    private var locked = false
    private val policy = SystemActionPolicy(context, profiles, { locked }, settings)

    @Test
    fun `external opt in applies only to the captured profile`() = runTest {
        val first = assertNotNull(policy.owner())
        assertEquals(SystemActionResult.Disabled, policy.denial(first, needsOptIn = true))
        assertNull(policy.denial(first))

        settings.setExternalPlaybackActions(first.profileId, true)
        assertNull(policy.denial(first, needsOptIn = true))

        profiles.setActiveProfile(ProfileId("other"))
        assertEquals(SystemActionResult.Unavailable, policy.denial(first))
        assertEquals(SystemActionResult.Disabled, policy.denial(assertNotNull(policy.owner()), needsOptIn = true))
    }

    @Test
    fun `a profile lock or intervening switch blocks an earlier request`() = runTest {
        val owner = assertNotNull(policy.owner())
        locked = true
        assertEquals(SystemActionResult.Locked, policy.denial(owner))
        locked = false
        profiles.setActiveProfile(ProfileId("other"))
        profiles.setActiveProfile(owner.profileId)
        assertEquals(SystemActionResult.Unavailable, policy.denial(owner))
    }

    private class TestProfiles : ProfileRepository {
        private var id = ProfileId("first")
        private var generation = 0L

        override fun observeProfiles() = flowOf(emptyList<Profile>())
        override fun observeServers() = flowOf(emptyList<Server>())
        override fun observeActiveProfile() = flowOf(null)
        override suspend fun activeProfileId() = id
        override fun activeProfileGeneration() = generation
        override suspend fun setActiveProfile(profileId: ProfileId): AppResult<Unit> {
            id = profileId
            generation += 1
            return AppResult.Success(Unit)
        }
    }
}
