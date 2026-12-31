package com.example.shelfplayer.feature.tvpairing

import com.example.shelfplayer.BuildConfig
import com.example.shelfplayer.core.datastore.security.TokenCipher
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.Profile
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.ProfileRole
import com.example.shelfplayer.core.model.Server
import com.example.shelfplayer.core.model.ServerId
import com.example.shelfplayer.domain.repository.PlaybackOpenOwner
import com.example.shelfplayer.domain.repository.ProfileRepository
import com.example.shelfplayer.tvpairing.EncryptedSavedTvLinks
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SavedTvLinksTest {
    @Test
    fun `restart restores the same profile only and revocation survives reopening`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val profiles = Profiles()
        val cipher = TestCipher()
        fun store(): SavedTvLinks =
            EncryptedSavedTvLinks(RuntimeEnvironment.getApplication(), dispatcher, profiles, cipher)
        val profile = profiles.active.value
        val owner = PlaybackOpenOwner(profile.id, 0L)
        val original = TvLink.create("192.168.1.5", "Shield", true)
        val saved = store().save(owner, original)
        if (BuildConfig.BOOKWAVE_COMPANION) {
            assertFalse(saved)
            assertNull(store().active.first())
            return@runTest
        }
        assertTrue(saved)
        val first = requireNotNull(store().active.first())
        assertEquals(original.topic, first.link.topic)
        profiles.active.value = profile.copy(id = ProfileId("b"))
        assertNull(store().active.first())
        assertFalse(store().save(owner, original))
        profiles.active.value = profile.copy(requiresReauthentication = true)
        assertNull(store().active.first())
        profiles.active.value = profile
        val replacement = TvLink.create("192.168.1.8", "Second TV", false)
        assertTrue(store().save(owner, replacement))
        store().forget(first)
        val second = requireNotNull(store().active.first())
        assertEquals(replacement.topic, second.link.topic)
        store().forget(second)
        assertNull(store().active.first())
        assertTrue(store().save(owner, original))
        cipher.clear()
        assertNull(store().active.first())
    }

    private class TestCipher : TokenCipher {
        private val records = mutableMapOf<String, String>()

        override fun encrypt(plaintext: String): ByteArray {
            val key = randomTvId()
            records[key] = plaintext
            return key.toByteArray()
        }

        override fun decrypt(encrypted: ByteArray) = records[encrypted.decodeToString()]
        override fun clear() = records.clear()
    }

    private class Profiles : ProfileRepository {
        val active = MutableStateFlow(
            Profile(
                ProfileId("a"),
                ServerId("s"),
                "reader",
                "Reader",
                ProfileRole.Listener,
                false,
                Instant.EPOCH,
                false,
            ),
        )

        override fun observeProfiles() = flowOf(listOf(active.value))
        override fun observeActiveProfile() = active
        override fun observeServers() = flowOf(emptyList<Server>())
        override suspend fun activeProfileId() = active.value.id
        override suspend fun setActiveProfile(profileId: ProfileId) = AppResult.Success(Unit)
    }
}
