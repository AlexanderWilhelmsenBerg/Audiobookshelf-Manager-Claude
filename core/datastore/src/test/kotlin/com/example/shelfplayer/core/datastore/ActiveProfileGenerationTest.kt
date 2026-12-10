package com.example.shelfplayer.core.datastore

import androidx.datastore.core.DataStore
import com.example.shelfplayer.core.common.log.LogEvent
import com.example.shelfplayer.core.common.log.Logger
import com.example.shelfplayer.core.model.ProfileId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.util.Optional
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** AUTH-002 / R-115 — mutation-time invalidation must survive conflated A → B → A observations. */
class ActiveProfileGenerationTest {
    @Test
    fun `switching away and back changes the token even without an active profile observer`() = runTest {
        val source = source()
        source.setActiveProfile(A)
        val before = source.activeProfileGeneration

        source.setActiveProfile(B)
        source.setActiveProfile(A)

        assertEquals(A.value, source.current().activeProfileId)
        assertTrue(source.activeProfileGeneration > before)
    }

    @Test
    fun `clearing an active profile invalidates the token but selecting it again is a no op`() = runTest {
        val source = source()
        source.setActiveProfile(A)
        val before = source.activeProfileGeneration
        source.setActiveProfile(A)
        assertEquals(before, source.activeProfileGeneration)

        source.clearActiveProfile()
        assertTrue(source.activeProfileGeneration > before)
        val cleared = source.activeProfileGeneration
        source.clearActiveProfile()
        assertEquals(cleared, source.activeProfileGeneration)
    }

    @Test
    fun `no stable generation is available until the new profile is published`() = runTest {
        val initial = AppSettings.newBuilder().setActiveProfileId(A.value).build()
        val transformed = CompletableDeferred<Unit>()
        val publish = CompletableDeferred<Unit>()
        val store = MemoryStore(initial) {
            transformed.complete(Unit)
            publish.await()
        }
        val source = source(store = store)
        val before = source.stableActiveProfileGeneration
        val write = launch { source.setActiveProfile(B) }
        try {
            transformed.await()
            assertEquals(A, source.activeProfileId.first())
            assertNull(source.stableActiveProfileGeneration)
        } finally {
            publish.complete(Unit)
        }
        write.join()
        assertEquals(B, source.activeProfileId.first())
        assertTrue(requireNotNull(source.stableActiveProfileGeneration) > requireNotNull(before))
    }

    @Test
    fun `existing stored selection and preferences survive without a schema change`() = runTest {
        val existing = AppSettings.newBuilder().setActiveProfileId(A.value).setDynamicColor(true).build()
        val source = source(existing)
        source.setActiveProfile(B)

        assertEquals(B.value, source.current().activeProfileId)
        assertTrue(source.current().dynamicColor)
        assertTrue(source.activeProfileGeneration > 0)
    }

    @Test
    fun `a companion cached selection stays hidden until approved and disappears on revocation`() = runTest {
        val initial = AppSettings.newBuilder().setActiveProfileId(A.value).build()
        val access = LinkedProfileAccess()
        val source = source(initial, access = access)
        assertNull(source.activeProfileId.first())
        access.authorize(B)
        assertNull(source.activeProfileId.first())
        access.authorize(A)
        assertEquals(A, source.activeProfileId.first())
        val authorized = requireNotNull(source.stableActiveProfileGeneration)
        access.authorize(null)
        assertNull(source.activeProfileId.first())
        assertTrue(requireNotNull(source.stableActiveProfileGeneration) > authorized)
    }

    private fun source(
        initial: AppSettings = AppSettings.getDefaultInstance(),
        store: DataStore<AppSettings> = MemoryStore(initial),
        access: LinkedProfileAccess? = null,
    ) = AppSettingsDataSource(
        dataStore = store,
        logger = object : Logger {
            override fun log(event: LogEvent) = Unit
        },
        linkedProfile = Optional.ofNullable(access),
    )

    private class MemoryStore(initial: AppSettings, private val beforePublish: suspend () -> Unit = {}) :
        DataStore<AppSettings> {
        private val state = MutableStateFlow(initial)
        override val data: Flow<AppSettings> = state

        override suspend fun updateData(transform: suspend (t: AppSettings) -> AppSettings): AppSettings =
            transform(state.value).also {
                beforePublish()
                state.value = it
            }
    }

    private companion object {
        val A = ProfileId("profile-a")
        val B = ProfileId("profile-b")
    }
}
