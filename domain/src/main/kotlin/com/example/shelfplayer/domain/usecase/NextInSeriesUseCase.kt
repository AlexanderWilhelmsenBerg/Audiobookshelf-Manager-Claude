package com.example.shelfplayer.domain.usecase

import com.example.shelfplayer.core.common.dispatcher.Dispatcher
import com.example.shelfplayer.core.common.dispatcher.ShelfDispatcher
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.domain.library.SeriesAdvance
import com.example.shelfplayer.domain.library.seriesAdvance
import com.example.shelfplayer.domain.repository.LibraryRepository
import com.example.shelfplayer.domain.repository.PlaybackSettingsRepository
import com.example.shelfplayer.domain.repository.PreferencesRepository
import com.example.shelfplayer.domain.repository.ProfileRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import javax.inject.Inject

/**
 * PRODUCT_SPEC 6.4 step 6 — the book to play when this one ends, or `null` for every reason there is none.
 *
 * ### Why the setting is read here
 *
 * So the caller has one question to ask rather than two, and cannot get the order wrong. The service asks
 * *"what should play next"* and gets either a book or nothing; whether the listener turned the feature off,
 * whether the book was in a series at all, and whether anything follows it are all the same answer at the
 * call site — which is the point, because a `STATE_ENDED` handler that has to branch on three separate
 * facts is one that will eventually branch on two.
 *
 * ### Accessibility is the repository's job, not this one's
 *
 * `observeAccessibleBooks` is already filtered by the profile's grant, so a book the profile may not see
 * is not in the list and cannot be returned. That is P1-01 doing its work rather than a check repeated
 * here — and repeating it is how the two would drift.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NextInSeriesUseCase @Inject constructor(
    private val profiles: ProfileRepository,
    private val library: LibraryRepository,
    private val settings: PlaybackSettingsRepository,
    private val preferences: PreferencesRepository,
    @param:Dispatcher(ShelfDispatcher.Default) private val defaultDispatcher: CoroutineDispatcher,
) {
    suspend operator fun invoke(profileId: ProfileId, bookId: LibraryItemId): SeriesAdvance? =
        observe(profileId, bookId, previewOnly = false).first()

    /** The player previews the same grant-filtered candidate that the service resolves again at the end. */
    fun observeChildQueue(profileId: ProfileId, bookId: LibraryItemId): Flow<String?> =
        observe(profileId, bookId, previewOnly = true).map { it?.book?.title }.distinctUntilChanged()

    private fun observe(profileId: ProfileId, bookId: LibraryItemId, previewOnly: Boolean): Flow<SeriesAdvance?> =
        combine(
            profiles.observeActiveProfile(),
            preferences.observeChildModes(),
            settings.observeSettings(),
        ) { active, modes, playback ->
            val child = modes[profileId]?.enabled == true
            when {
                active?.id != profileId -> null
                child -> true
                !previewOnly && playback.autoAdvanceSeries -> false
                else -> null
            }
        }.distinctUntilChanged().flatMapLatest { child ->
            if (child == null) {
                flowOf(null)
            } else {
                library.observeAccessibleBooks(profileId).map { books ->
                    seriesAdvance(books, bookId, childMode = child, autoAdvance = true)
                }
            }
        }.flowOn(defaultDispatcher)
}
