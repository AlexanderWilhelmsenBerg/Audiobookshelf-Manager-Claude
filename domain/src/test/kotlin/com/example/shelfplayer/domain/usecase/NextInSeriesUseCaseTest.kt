package com.example.shelfplayer.domain.usecase

import com.example.shelfplayer.core.model.LibraryId
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.playback.PlaybackSettings
import com.example.shelfplayer.core.model.settings.ChildModeSettings
import com.example.shelfplayer.domain.FakeLibraryRepository
import com.example.shelfplayer.domain.FakeProfileRepository
import com.example.shelfplayer.domain.FakeSettingsRepository
import com.example.shelfplayer.domain.TEST_INSTANT
import com.example.shelfplayer.domain.TEST_PROFILE
import com.example.shelfplayer.domain.book
import com.example.shelfplayer.domain.repository.PlaybackSettingsRepository
import com.example.shelfplayer.domain.repository.PreferencesRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration

class NextInSeriesUseCaseTest {
    @Test
    fun `queue and service agree and a profile change withdraws both`() = runTest {
        val profiles = FakeProfileRepository()
        val preferences = ChildPreferences()
        val other = ProfileId("adult")
        val books = FakeLibraryRepository(
            listOf(
                book("one", sequence = "1"),
                book("two", sequence = "2", playedAt = TEST_INSTANT, isFinished = true),
                book("three", sequence = "3"),
            ),
        )
        val settings = object : PlaybackSettingsRepository by FakeSettingsRepository() {
            val values = MutableStateFlow(PlaybackSettings(autoAdvanceSeries = false))
            override fun observeSettings() = values
        }
        val next = NextInSeriesUseCase(profiles, books, settings, preferences, StandardTestDispatcher(testScheduler))
        val book = LibraryItemId("one")
        val preview = next.observeChildQueue(TEST_PROFILE, book)
        assertNull(preview.first())
        assertNull(next(TEST_PROFILE, book))
        preferences.modes.value = mapOf(TEST_PROFILE to ChildModeSettings(enabled = true))
        assertEquals("two", preview.first())
        assertEquals(Duration.ZERO, next(TEST_PROFILE, book)?.startAt)
        profiles.setActiveProfile(other)
        assertNull(preview.first())
        assertNull(next(TEST_PROFILE, book))
        assertNull(next(other, book))
        settings.values.value = PlaybackSettings(autoAdvanceSeries = true)
        assertEquals("three", next(other, book)?.book?.title)
        assertNull(next(other, book)?.startAt)
        assertNull(next.observeChildQueue(other, book).first())
    }

    private class ChildPreferences : PreferencesRepository {
        val modes = MutableStateFlow(emptyMap<ProfileId, ChildModeSettings>())
        override fun observeChildModes() = modes
        override fun observeExternalPlaybackActions(profileId: ProfileId) = error("unused")
        override suspend fun setExternalPlaybackActions(profileId: ProfileId, enabled: Boolean) = error("unused")
        override suspend fun updateChildMode(profileId: ProfileId, update: (ChildModeSettings) -> ChildModeSettings) =
            error("unused")
        override fun observePreferences() = error("unused")
        override suspend fun setDefaultLibrary(libraryId: LibraryId?) = error("unused")
        override suspend fun setSortOrder(libraryId: LibraryId?, order: String) = error("unused")
        override suspend fun forget(profileId: ProfileId) = error("unused")
    }
}
