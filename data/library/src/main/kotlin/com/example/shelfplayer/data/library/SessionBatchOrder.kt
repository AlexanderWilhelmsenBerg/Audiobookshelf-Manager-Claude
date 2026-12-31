package com.example.shelfplayer.data.library

import com.example.shelfplayer.core.database.entity.PlaybackSessionEntity
import com.example.shelfplayer.core.model.playback.OfflineSessionResult

/** PLAY-005. The DAO groups ties by book and then orders them by session start and insertion. */
private fun PlaybackSessionEntity.observation() = bookKey to updatedAt

/** Read one extra row so a normal batch boundary does not separate a rewind from an older tie. */
internal fun List<PlaybackSessionEntity>.completeObservations(
    limit: Int,
    allowSplit: Boolean,
): List<PlaybackSessionEntity> {
    val next = getOrNull(limit) ?: return this
    val complete = take(limit).dropLastWhile { it.observation() == next.observation() }
    return if (complete.isEmpty() && allowSplit) take(limit) else complete
}

/**
 * ABS accepts equal timestamps. If an earlier session failed, keep the later tied sessions
 * queued as well, even when accepted. Sending those same UUIDs and totals again is idempotent.
 * An unrelated book or timestamp can settle independently.
 */
internal fun List<PlaybackSessionEntity>.orderedAcknowledgements(
    accepted: Map<String, OfflineSessionResult>,
): List<PlaybackSessionEntity> {
    val blocked = mutableSetOf<Pair<String, Long>>()
    return filter { row ->
        if (row.sessionId !in accepted) blocked.add(row.observation())
        row.observation() !in blocked
    }
}
