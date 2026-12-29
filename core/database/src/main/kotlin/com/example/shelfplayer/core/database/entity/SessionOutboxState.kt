package com.example.shelfplayer.core.database.entity

/**
 * PRODUCT_SPEC PLAY-005 — the states a [PlaybackSessionEntity] passes through.
 *
 * Stored as strings rather than ordinals, for the reason PRODUCT_SPEC 13 gives about type converters: an
 * exported schema and a hand-written migration are read by a person, and `'Pending'` says what `2` does not.
 * Only [OPEN] and [PENDING] may be uploaded. Preserve any unrecognized state for later recovery.
 */
object SessionOutboxState {
    /** Awaiting player acceptance. Never upload this row as listening history. */
    const val PREPARED: String = "Prepared"

    /** Installed from a server reply while a local position still awaits retry. No listening yet. */
    const val UNOBSERVED: String = "Unobserved"

    /** Being listened to now. Still uploaded on a drain — see `SessionOutboxDao.pending`. */
    const val OPEN: String = "Open"

    /** Final, and the server has not accepted it. */
    const val PENDING: String = "Pending"

    /** Accepted. Kept for seven days, then compacted. */
    const val SYNCED: String = "Synced"
}
