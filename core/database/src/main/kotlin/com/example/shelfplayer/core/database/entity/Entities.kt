package com.example.shelfplayer.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/*
 * PRODUCT_SPEC 13 — the Phase 0 subset of the conceptual schema.
 *
 * Every remote entity carries `serverId` + `remoteId` alongside its derived key column
 * (see [EntityKey]), and every entity carries the freshness columns PRODUCT_SPEC 13.2 requires:
 * `remoteUpdatedAt`, `lastFetchedAt` and `isDeleted`. They are populated from the first commit
 * rather than added later, because retrofitting a soft-delete column onto a shipped database is
 * exactly the kind of change that tempts a destructive migration.
 *
 * Timestamps are epoch milliseconds and durations are milliseconds. Both are stored as `INTEGER`
 * with no type converter, so the exported schema is readable and a migration never has to guess how
 * a converter used to behave.
 */
/**
 * `[]` rather than `''`, even though `StringListConverters` reads both as an empty list.
 *
 * A schema default is read by a human comparing `1.json` with `2.json`, and `[]` says "an empty JSON
 * array" where `''` says "we are not sure what this column holds".
 */
private const val EMPTY_JSON_ARRAY = "[]"

/**
 * PRODUCT_SPEC SYNC-001 — the capability handshake is persisted here rather than in its own table.
 *
 * PRODUCT_SPEC 13 names a conceptual `ServerCapabilityEntity` and allows normalization to vary. A row
 * per capability would buy per-capability queries, and nothing needs them: a handshake is written as
 * one set and read as one set, always for a single server. Two JSON columns and a timestamp carry the
 * same information with one fewer table, one fewer DAO and no join.
 *
 * The stored set is only the *supported* capabilities. A capability the handshake did not confirm is
 * simply absent, which is what makes "unknown means unsupported" a property of the storage shape
 * rather than a rule the reading code has to remember (PRODUCT_SPEC SYNC-001).
 */
@Entity(tableName = "servers")
data class ServerEntity(
    @PrimaryKey val serverId: String,
    val displayName: String,
    val baseUrl: String,
    val detectedVersion: String?,
    val isFixture: Boolean,
    val lastFetchedAt: Long,
    /** The authentication modes `GET /status` reported, e.g. `["local"]`. JSON array. */
    @ColumnInfo(defaultValue = EMPTY_JSON_ARRAY) val authMethodsJson: String,
    /** Names of the confirmed [com.example.shelfplayer.core.model.ServerCapability] values. JSON array. */
    @ColumnInfo(defaultValue = EMPTY_JSON_ARRAY) val capabilitiesJson: String,
    /** `null` until a handshake has run, which the UI must distinguish from "nothing is supported". */
    val capabilitiesDetectedAt: Long?,
)

@Entity(
    tableName = "profiles",
    foreignKeys = [
        ForeignKey(
            entity = ServerEntity::class,
            parentColumns = ["serverId"],
            childColumns = ["serverId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("serverId")],
)
data class ProfileEntity(
    @PrimaryKey val profileId: String,
    val serverId: String,
    /**
     * The server's own id for this account, when it sent one (PRODUCT_SPEC 13.1).
     *
     * Stored even though [profileId] is derived from it, because PRODUCT_SPEC 5.2 refreshes
     * permissions from `POST /api/authorize` after a `403`: comparing the account that responds with
     * the account this profile was created for is what catches a stored token that now belongs to
     * someone else. Nullable, because a server that did not send one is not given a made-up value.
     */
    val remoteUserId: String?,
    val username: String,
    val displayName: String,
    val role: String,
    val requiresReauthentication: Boolean,
    val lastUsedAt: Long?,
    val isFixture: Boolean,
    /**
     * PRODUCT_SPEC 5.2 — the server's library grant, persisted rather than kept in the session.
     *
     * A sync has to apply the grant while holding nothing but a profile id: the session object that
     * carried it lives only for the duration of a sign-in, and the sync that must honour it runs later,
     * possibly after a process restart. Storing it is what makes the Phase 1 exit criterion —
     * "unauthorized libraries never appear" — enforceable at the moment rows would be written.
     *
     * The two fields are not redundant. `accessAllLibraries` with an **empty** `librariesAccessible`
     * means *all libraries* on Audiobookshelf 2.36.0, so an empty list cannot be read as "none".
     */
    @ColumnInfo(defaultValue = EMPTY_JSON_ARRAY) val accessibleLibrariesJson: String,
    @ColumnInfo(defaultValue = "0") val hasAllLibraryAccess: Boolean,
    /**
     * PRODUCT_SPEC 5.2 — whether the server serves this account an unfiltered *item* list.
     *
     * Separate from the library grant because Audiobookshelf restricts twice, and only an account with
     * both may be trusted to say a book is gone by not returning it. Defaults to `0`: an account whose
     * item access is unknown adds rows but never deletes them.
     */
    @ColumnInfo(defaultValue = "0") val hasAllTagAccess: Boolean,
    /**
     * PRODUCT_SPEC DL-001 — whether the server lets this account download.
     *
     * `false` for every row written before version 16, which is the safe direction: a profile whose grant has
     * not been re-read is offered no download rather than one the server would refuse. Both sign-in and the
     * `403` permission refresh rewrite this row, so a profile that does have the permission corrects itself
     * on next use.
     *
     * Not nullable, unlike version 14's library rule. There the absence of a value meant "the library has no
     * opinion", a third state worth keeping; here the server either grants it or does not, and a nullable
     * column would invite a reader to treat unknown as permitted.
     */
    @ColumnInfo(defaultValue = "0") val canDownload: Boolean,
    /**
     * PRODUCT_SPEC MGR-001 / MGR-005 / MGR-002 — the three grants every management action is gated on.
     *
     * All three default to `0`, for the reason [canDownload] does and more strongly: a profile whose grants
     * have not been re-read is offered no management action rather than one the server would refuse. The
     * failure of guessing wrong here is not a disabled button — it is a `403` after the user believed they
     * had changed something.
     *
     * Rewritten by sign-in and by the `403` permission refresh, so a profile that does hold them corrects
     * itself on next use.
     *
     * These four carry **Kotlin** defaults as well as column ones, unlike [canDownload] above. That is a
     * decision about which way a forgotten argument fails: omitting a permission here produces a profile
     * that may do nothing, which is the same direction the column default points and the same direction
     * PRODUCT_SPEC principle 4 wants. A required argument would be caught by the compiler, but only after
     * somebody had already decided what to pass.
     */
    @ColumnInfo(defaultValue = "0") val canUpdate: Boolean = false,
    @ColumnInfo(defaultValue = "0") val canDelete: Boolean = false,
    @ColumnInfo(defaultValue = "0") val canUpload: Boolean = false,
    /**
     * PRODUCT_SPEC 5.1 / USER-001 — the account type the server reports: `root`, `admin`, `user`, `guest`.
     *
     * Stored as the server's own string rather than as this app's [ProfileRole], because the two are not the
     * same thing and the mapping is this app's opinion. A type the app has never heard of is preserved and
     * maps to the least privileged role, so a future Audiobookshelf type cannot silently promote anybody.
     *
     * Empty for every row written before version 18, which maps to `Listener`.
     */
    @ColumnInfo(defaultValue = "''") val accountType: String = "",
)

@Entity(
    tableName = "libraries",
    foreignKeys = [
        ForeignKey(
            entity = ServerEntity::class,
            parentColumns = ["serverId"],
            childColumns = ["serverId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("serverId")],
)
data class LibraryEntity(
    @PrimaryKey val libraryKey: String,
    val serverId: String,
    val remoteId: String,
    val name: String,
    val kind: String,
    val displayOrder: Int,
    val remoteUpdatedAt: Long?,
    val lastFetchedAt: Long,
    val isDeleted: Boolean,
    /**
     * PRODUCT_SPEC PLAY-004 / ADR-0013 — `markAsFinishedTimeRemaining`, in **seconds**.
     *
     * The server's own unit, kept. Nullable, and `null` means the library has set no rule rather than a rule
     * of zero seconds. Every row written before version 14 reads `null`, which is the honest value: those
     * syncs parsed the field away.
     *
     * There is no companion column for `markAsFinishedPercentComplete`. A percentage is not a threshold
     * anybody wants on an audiobook — 95% of a hundred-hour book leaves five hours to go — and the app does
     * not read the field. See ADR-0013.
     */
    val finishedTimeRemainingSeconds: Long?,
)

@Entity(tableName = "authors", indices = [Index("serverId")])
data class AuthorEntity(
    @PrimaryKey val authorKey: String,
    val serverId: String,
    val remoteId: String,
    val name: String,
    /** Derived from `imagePath`; the private server filesystem path itself is never persisted. */
    @ColumnInfo(defaultValue = "0") val hasPortrait: Boolean = false,
    /** The author's real server `updatedAt`, used as the image endpoint's cache-busting `ts`. */
    val remoteUpdatedAt: Long? = null,
)

@Entity(tableName = "series", indices = [Index("serverId")])
data class SeriesEntity(
    @PrimaryKey val seriesKey: String,
    val serverId: String,
    val remoteId: String,
    val name: String,
)

@Entity(
    tableName = "books",
    foreignKeys = [
        ForeignKey(
            entity = LibraryEntity::class,
            parentColumns = ["libraryKey"],
            childColumns = ["libraryKey"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("libraryKey"), Index("serverId"), Index("title")],
)
data class BookEntity(
    @PrimaryKey val bookKey: String,
    val serverId: String,
    val remoteId: String,
    val libraryKey: String,
    val title: String,
    val subtitle: String?,
    /** JSON array; see `StringListConverters`. */
    val narratorsJson: String,
    val genresJson: String,
    val tagsJson: String,
    val durationMillis: Long,
    val description: String?,
    val publishedYear: Int?,
    val publisher: String?,
    val language: String?,
    /**
     * PRODUCT_SPEC LIB-002 — searchable identifiers.
     *
     * Nullable and unindexed. Both are absent on most self-hosted items, and an index over a column
     * that is null for 490 of 491 rows costs writes to buy nothing; the search is a `LIKE` over cached
     * rows in memory, not a query.
     */
    val isbn: String?,
    val asin: String?,
    val isExplicit: Boolean,
    val isAbridged: Boolean,
    val coverPath: String?,
    val trackCount: Int,
    val sizeBytes: Long,
    val remoteUpdatedAt: Long?,
    /** PRODUCT_SPEC LIB-002 — the server's own "added" timestamp, not the day this cache fetched it. */
    val addedAt: Long?,
    val lastFetchedAt: Long,
    val isDeleted: Boolean,
    /** PRODUCT_SPEC DL-001 — `NotDownloaded`, `Partial` or `Complete`. */
    val localAvailability: String,
)

@Entity(
    tableName = "book_authors",
    primaryKeys = ["bookKey", "authorKey"],
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["bookKey"],
            childColumns = ["bookKey"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = AuthorEntity::class,
            parentColumns = ["authorKey"],
            childColumns = ["authorKey"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("authorKey")],
)
data class BookAuthorCrossRef(val bookKey: String, val authorKey: String, val position: Int)

@Entity(
    tableName = "book_series",
    primaryKeys = ["bookKey", "seriesKey"],
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["bookKey"],
            childColumns = ["bookKey"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = SeriesEntity::class,
            parentColumns = ["seriesKey"],
            childColumns = ["seriesKey"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("seriesKey")],
)
data class BookSeriesCrossRef(
    val bookKey: String,
    val seriesKey: String,
    /**
     * PRODUCT_SPEC LIB-003 — the sequence exactly as the server sent it.
     *
     * The parsed numeric value is derived on read rather than stored, so a fix to the parser applies
     * to already-synced libraries without a migration.
     */
    val sequenceRaw: String?,
    val isPrimary: Boolean,
)

@Entity(
    tableName = "audio_tracks",
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["bookKey"],
            childColumns = ["bookKey"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("bookKey")],
)
data class AudioTrackEntity(
    @PrimaryKey val trackKey: String,
    val bookKey: String,
    val serverId: String,
    val trackIndex: Int,
    val remoteFileId: String,
    /** PRODUCT_SPEC 11.3 — offset of this track on the global book timeline. */
    val startOffsetMillis: Long,
    val durationMillis: Long,
    val mimeType: String?,
    val sizeBytes: Long,
    val isExcluded: Boolean,
)

@Entity(
    tableName = "chapters",
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["bookKey"],
            childColumns = ["bookKey"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("bookKey")],
)
data class ChapterEntity(
    @PrimaryKey val chapterKey: String,
    val bookKey: String,
    val serverId: String,
    val chapterIndex: Int,
    val title: String,
    val startMillis: Long,
    val endMillis: Long,
)

/**
 * PRODUCT_SPEC 5.2 — which items one profile may actually see.
 *
 * ### Why a table and not a predicate
 *
 * `LibraryAccess` answers "may this profile read this *library*", and that is all the server tells us
 * up front. Audiobookshelf restricts a second time, by tag, *inside* a library — and it reports that
 * restriction nowhere except by silently shortening the item list it serves. So there is no predicate
 * to evaluate: the only evidence of item-level visibility is which ids came back, and the only place to
 * keep it is a row per profile per item.
 *
 * A device run is what forced this. Account A cached 490 books from a shared library; account B, which
 * the server restricts by tag, has `hasAllLibraryAccess = true` and so passed every library-level check
 * — and saw all 490 of A's books, online and offline alike. That is product priority 4, crossing a
 * permission boundary, and it is the one Phase 1 exit criterion that was failing.
 *
 * ### Two deliberate choices
 *
 * **Absence means hidden.** A profile with no rows here sees no books. That is the opposite of the
 * usual "fail open" instinct and it is chosen on purpose: an empty shelf until the first sync is a
 * visible, self-correcting annoyance, whereas showing another account's library is a silent leak.
 *
 * **No foreign key on [bookKey].** The rows are written from the server's catalogue, which lists items
 * whose expanded fetch may have failed and which therefore have no `books` row yet. Visibility is a
 * statement about what the server showed this account, not about what we managed to cache, and a
 * foreign key would make the weaker fact govern the stronger one. The profile key *is* constrained, so
 * removing a profile takes its visibility with it.
 */
@Entity(
    tableName = "profile_visible_books",
    primaryKeys = ["profileId", "bookKey"],
    foreignKeys = [
        ForeignKey(
            entity = ProfileEntity::class,
            parentColumns = ["profileId"],
            childColumns = ["profileId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("bookKey"), Index("profileId", "libraryKey")],
)
data class ProfileVisibleBookEntity(
    val profileId: String,
    val bookKey: String,
    /** Scopes the replace-on-sync: one library's visibility is rewritten without touching another's. */
    val libraryKey: String,
)

/**
 * PRODUCT_SPEC PLAY-004 — one profile's position in one book.
 *
 * [hasUnsyncedChanges] is what stops PRODUCT_SPEC DL-006 from deleting a book whose progress has not
 * reached the server yet.
 */
@Entity(
    tableName = "media_progress",
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["bookKey"],
            childColumns = ["bookKey"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = ProfileEntity::class,
            parentColumns = ["profileId"],
            childColumns = ["profileId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("bookKey"), Index("profileId")],
)
data class MediaProgressEntity(
    @PrimaryKey val progressKey: String,
    val profileId: String,
    val bookKey: String,
    val serverId: String,
    val positionMillis: Long,
    val durationMillis: Long,
    val isFinished: Boolean,
    val updatedAt: Long,
    val hasUnsyncedChanges: Boolean,
)

/** PRODUCT_SPEC LIB-001 — sync status per profile, so the UI can be informative without blocking. */
@Entity(tableName = "sync_state")
data class SyncStateEntity(
    @PrimaryKey val profileId: String,
    val serverId: String,
    val status: String,
    val lastSuccessfulSyncAt: Long?,
    val lastAttemptedAt: Long?,
    val lastErrorCode: String?,
    val lastErrorSummary: String?,
)

/**
 * PRODUCT_SPEC PLAY-008 / SET-002 — one recorded sleep-timer session.
 *
 * ### Why this is a table and not a preference
 *
 * "Did the timer fire, or did I cancel it?" is a question about a *sequence of events*, and the only
 * honest answer to it is a log. A single "last timer" field would answer it for one night and lose the
 * pattern, which is the part worth having.
 *
 * ### No foreign key to books
 *
 * Deliberate, unlike every other table here. A timer's history must outlive the book it was set on: a
 * book that leaves the server, or a library the profile loses access to, would take its rows with it
 * under a cascade — deleting the user's own record of what their phone did. [bookKey] is stored as a
 * plain string and resolved on read, with an unresolvable one rendering as "a book that is no longer in
 * the library".
 *
 * The profile key *does* cascade: removing an account removes what it did (PRODUCT_SPEC AUTH-002).
 *
 * [modeLength] is `0` for an end-of-chapter timer, which has no length of its own.
 */
@Entity(
    tableName = "sleep_timer_sessions",
    foreignKeys = [
        ForeignKey(
            entity = ProfileEntity::class,
            parentColumns = ["profileId"],
            childColumns = ["profileId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("profileId"), Index("startedAt")],
)
data class SleepTimerSessionEntity(
    @PrimaryKey val sessionId: String,
    val profileId: String,
    val bookKey: String,
    /** `Fixed` or `EndOfChapter`; an unrecognized value reads back as `Fixed` (PRODUCT_SPEC SYNC-001). */
    val mode: String,
    val modeLength: Long,
    val startedAt: Long,
    /** `null` while the timer is still running. */
    val endedAt: Long?,
    val outcome: String?,
    val restarts: Int,
)

/**
 * PRODUCT_SPEC PLAY-004 / PLAY-005 — one listening session, and the outbox row that gets it to the server.
 *
 * ### One table, not two
 *
 * An "active session" table plus an "outbox" table would need a hand-off between them, and the hand-off is
 * exactly where a session gets lost: the process dies between the delete and the insert and nobody ever
 * knows the listener was there. One row per session, transitioning through [state], has no hand-off.
 *
 * ### [sessionId] is ours, always
 *
 * A UUIDv4 this device generated (PLAY-005). It is the id the offline route uploads under, and reusing it on
 * a retry is what makes the retry idempotent rather than duplicating the session. [remoteSessionId] is the
 * *separate* id the server issued when the session was opened online, and it is `null` for a session that
 * has never been to the server — which is the whole reason the two are not one column.
 *
 * ### No foreign key to books
 *
 * As with `sleep_timer_sessions`, and for the same reason: an outbox row must survive the book leaving the
 * library, or a server-side deletion would silently discard listening the user has not uploaded yet
 * (PLAY-005 — "a sync conflict never deletes local playback history silently"). The profile key does
 * cascade: removing an account removes what it did.
 *
 * ### [title] and [author] are stored, and that is deliberate
 *
 * The offline route sends `displayTitle`/`displayAuthor`, which is what makes the session legible in the
 * server's own listening history. Resolving them at upload time would fail for exactly the book that left
 * the library, so they are copied when the session opens.
 *
 * @property state `Prepared`, `Open`, `Pending` or `Synced` — see `SessionOutboxState`.
 * @property timeListenedMillis audio actually played. Offline rows hold the session total, and rows with
 *   a server session retain the latest live delta for recovery. This is independent of position:
 *   a seek moves the position without anybody having listened to the difference.
 * @property updatedAt the honest moment [positionMillis] was recorded. The server resolves conflicts on
 *   this, so it is never rounded, defaulted or stamped at upload time.
 * @property wasProgressApplied what the server said about the *position* — `null` until it has answered.
 *   `false` is not a failure: it means the server held something newer (PLAY-004's conflict rule).
 * @property attempts upload attempts, for diagnostics. Not a retry limit: an outbox that gives up loses
 *   progress, which product priority 2 forbids.
 */
@Entity(
    tableName = "playback_sessions",
    foreignKeys = [
        ForeignKey(
            entity = ProfileEntity::class,
            parentColumns = ["profileId"],
            childColumns = ["profileId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("profileId"), Index("state"), Index("updatedAt")],
)
data class PlaybackSessionEntity(
    @PrimaryKey val sessionId: String,
    val profileId: String,
    val serverId: String,
    val bookKey: String,
    /** The server's own item id, which is what the upload carries. `bookKey` is scoped and local. */
    val remoteBookId: String,
    /** Live delivery target. Null for local sessions and sessions committed to batch delivery. */
    val remoteSessionId: String?,
    val title: String,
    val author: String?,
    val state: String,
    val positionMillis: Long,
    val durationMillis: Long,
    val timeListenedMillis: Long,
    val startedAt: Long,
    val updatedAt: Long,
    /** `null` until the server has accepted the row. */
    val syncedAt: Long?,
    val wasProgressApplied: Boolean?,
    val attempts: Int,
    /** The last failure's error code, or `null`. A code, never a message — a message can carry a host. */
    val lastErrorCode: String?,
)

/**
 * PRODUCT_SPEC PLAY-007 — one book's playback speed, for one profile.
 *
 * ### Why a table and not a column on `media_progress`
 *
 * Progress is the server's data: it is uploaded, it is overwritten by a sync, and it is deleted when the
 * server stops listing a book. A speed is none of those things — it is a local preference about how this
 * person listens to this book, and putting it in a row that a sync can replace would lose it silently the
 * first time the server won a conflict.
 *
 * ### Keyed by book rather than by track
 *
 * PLAY-007: "speed persists across local and streamed versions of the same item". [bookKey] is
 * `(serverId, remoteId)` and identifies the *book*, so a downloaded copy and a streamed one are the same
 * row by construction rather than by a rule someone has to remember.
 *
 * The profile cascades, as everywhere else: removing an account removes its preferences (AUTH-002). There
 * is no foreign key to books, for the reason `sleep_timer_sessions` gives — a preference should survive the
 * book briefly leaving the library, and a re-added book keeps the speed its listener chose.
 */
@Entity(
    tableName = "book_playback_settings",
    foreignKeys = [
        ForeignKey(
            entity = ProfileEntity::class,
            parentColumns = ["profileId"],
            childColumns = ["profileId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("profileId")],
)
data class BookPlaybackSettingsEntity(
    /** `profileId` scoped to `bookKey`, as `media_progress` is. */
    @PrimaryKey val settingsKey: String,
    val profileId: String,
    val bookKey: String,
    /**
     * Hundredths, as the preferences store keeps it: the grid PLAY-007 defines survives a round trip, which
     * a float column would not.
     */
    val speedHundredths: Int,
)

/**
 * PRODUCT_SPEC 11.1 / section 8 item 4 — a position in a book the listener wanted to keep, with a note.
 *
 * ### The primary key is the position, because the server has no id
 *
 * `bookmark-create.json` and `me-with-bookmark.json` (Audiobookshelf 2.36.0) return
 * `{createdAt, libraryItemId, time, title}` and nothing else, and the delete route is addressed to the
 * **number of seconds**. So the server's identity for a bookmark is (book, second), and this table uses the
 * same one rather than minting a local id the server could never be asked about.
 *
 * The consequence is deliberate and has to be visible in the UI: **two bookmarks in the same second are one
 * bookmark.** The server overwrites, so a local table that allowed both would show a row that disappears at
 * the next refresh — which is worse than saying so.
 *
 * ### A cache of the user's array, plus what has not reached it yet
 *
 * Bookmarks live on the *user* server-side, so `GET /api/me` returns the whole set for every book and the
 * app already makes that call on every profile refresh. This table is therefore a cache of that array —
 * except for [hasUnsyncedChanges] and [isPendingDelete], which are the two local facts a refresh must not
 * trample:
 *
 *  - a bookmark made offline has not been seen by the server, so a refresh that replaced the table wholesale
 *    would delete it (product priority 2 applies to a listener's notes as much as to their position);
 *  - a bookmark *deleted* offline must not come back on the next refresh, which is exactly what would
 *    happen if the delete were only a local row removal.
 *
 * The profile foreign key cascades, so removing a profile takes its bookmarks with it (PRODUCT_SPEC 5.2).
 */
@Entity(
    tableName = "bookmarks",
    foreignKeys = [
        ForeignKey(
            entity = ProfileEntity::class,
            parentColumns = ["profileId"],
            childColumns = ["profileId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index("profileId"),
        Index(value = ["profileId", "bookKey", "atSeconds"]),
    ],
)
data class BookmarkEntity(
    /** `EntityKey.scoped(profileId, bookKey)` plus the second, so the row is addressable by what it is. */
    @PrimaryKey val bookmarkId: String,
    val profileId: String,
    val bookKey: String,
    /** Whole seconds from the start of the book. The bookmark's identity, on the wire and here. */
    val atSeconds: Long,
    /** The listener's own words. May be empty — a bookmark with no note is an ordinary bookmark. */
    val title: String,
    val createdAt: Long,
    /** Written locally and not yet accepted by the server. A refresh must not overwrite such a row. */
    val hasUnsyncedChanges: Boolean,
    /** Deleted locally and not yet accepted by the server. A refresh must not resurrect such a row. */
    val isPendingDelete: Boolean,
)

/**
 * PRODUCT_SPEC PLAY-003 — where the listener jumped from, and to.
 *
 * ### What this is for
 *
 * A device run produced the report this exists to answer: *"when seeking the multifile book back and forth
 * it stopped"* — and after that, no way to get back to where the listening had actually been. A seek is the
 * one playback action with no undo: the position it replaced is gone the instant it lands, and on a
 * thirty-hour book "somewhere around eleven hours" is not a position.
 *
 * Every jump is therefore written down with both ends, so any of them can be undone by tapping it.
 *
 * ### Discontinuities and decisions, not the passage of time
 *
 * Ordinary playback is not history — it is a line, and recording it would be recording a clock. What goes in
 * here is either a **discontinuity** (a seek, a chapter jump, a skip, a rewind, the position a session opened
 * at) or a **decision** (play, pause, a sleep timer set, extended or expired). The first set is what a
 * listener wants to undo; the second is what they need to make sense of the first.
 *
 * The second set arrived after a device run asked for it: *"Play start and play pause doesn't show. And
 * starting sleep timer doesn't show."*
 *
 * ### Retention
 *
 * Capped per book by `PlaybackHistoryDao.prune`, not by age. A book listened to for a year should still be
 * able to show its last few jumps, and a book seeked around for an hour should not carry six hundred rows
 * forever. The profile foreign key cascades, so removing a profile takes its history with it
 * (PRODUCT_SPEC 5.2).
 */
@Entity(
    tableName = "playback_history",
    foreignKeys = [
        ForeignKey(
            entity = ProfileEntity::class,
            parentColumns = ["profileId"],
            childColumns = ["profileId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index("profileId"),
        Index(value = ["profileId", "bookKey", "at"]),
    ],
)
data class PlaybackHistoryEntity(
    @PrimaryKey val entryId: String,
    val profileId: String,
    val bookKey: String,
    /** Where the listener was. `null` for a marker — a pause did not come from anywhere. */
    val fromMillis: Long?,
    val toMillis: Long,
    /** A `PlaybackEvent` name; an unrecognized value reads back as `Seek` (PRODUCT_SPEC SYNC-001). */
    val reason: String,
    /**
     * A second duration the event carries: a sleep timer's length, or the remainder after an extension.
     *
     * Nullable and added in version 12 rather than folded into [toMillis], because it is not a position.
     * A column that sometimes means "where" and sometimes means "how long" is a column every reader has
     * to check the row type before trusting.
     */
    val detailMillis: Long?,
    val at: Long,
)

/**
 * PRODUCT_SPEC DL-002 / DL-003 — the offline manifest's book half: one physical copy on this device.
 *
 * Keyed by `bookKey`, so **one copy per (server, item)** rather than one per profile. That is the owner's
 * decision 6 — *"I want progress to stay per user and not have to download per user"* — and DL-003 criteria
 * 4 and 5, which allow a blob to be referenced by several profiles and delete it only when none reference it.
 * Which profiles those are is [DownloadRequestEntity]; progress stays where it already lives, on
 * `media_progress`, which is keyed by profile.
 *
 * Deliberately **not** a foreign key onto `books`. A download outlives the catalogue row that described it:
 * a library the profile loses access to, a server row rebuilt by a sync, or a book deleted upstream all
 * remove the `books` row, and cascading would silently delete files the user downloaded and can still play.
 * DL-003's own criteria say the opposite — logging out does not delete downloads, and removing a server
 * offers a choice — so the deletion has to be a decision somebody made, never a side effect of a join.
 */
@Entity(
    tableName = "downloaded_books",
    indices = [Index("serverId"), Index("state")],
)
data class DownloadedBookEntity(
    @PrimaryKey val bookKey: String,
    val serverId: String,
    val remoteItemId: String,
    /** A `DownloadState` name; an unrecognized value reads back as `Failed`, which is the safe direction. */
    val state: String,
    /** `StorageRoot`: retained for future SAF support; current app-specific-volume downloads leave it null. */
    val storageTreeUri: String?,
    /** #20 physical volume owner. null means legacy/unknown, empty means internal, non-empty removable UUID. */
    val storageVolumeUuid: String? = null,
    /** Where the cover was written, or `null`. An absent cover does not make a download incomplete. */
    val coverUri: String?,
    /** Why the last attempt stopped, for the storage screen. Never a URL and never a token. */
    val failureSummary: String?,
    val createdAt: Long,
    val updatedAt: Long,
)

/**
 * PRODUCT_SPEC DL-002 — the offline manifest's file half.
 *
 * One row per audio file, carrying everything the requirement lists: the server's file id, the path, the
 * size, the MIME type, the duration, the completion state, and the validators the capture found
 * (`contracts/item-file.json` records both an `ETag` and a `Last-Modified`).
 *
 * `expectedBytes` is nullable because `Content-Length` is a thing a server *may* send. A resume without one
 * still works — it just has no total to report — and storing zero would be a lie a progress bar would show.
 */
@Entity(
    tableName = "downloaded_files",
    primaryKeys = ["bookKey", "remoteFileId"],
    foreignKeys = [
        ForeignKey(
            entity = DownloadedBookEntity::class,
            parentColumns = ["bookKey"],
            childColumns = ["bookKey"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("bookKey")],
)
data class DownloadedFileEntity(
    val bookKey: String,
    val remoteFileId: String,
    /** Playback order, from the server. Not the filesystem's order, which is alphabetical and wrong. */
    val fileIndex: Int,
    val uri: String,
    val state: String,
    val expectedBytes: Long?,
    val downloadedBytes: Long,
    val mimeType: String?,
    val durationMillis: Long?,
    val eTag: String?,
    val lastModified: String?,
)

/**
 * PRODUCT_SPEC DL-003 criteria 4–5 — which profiles asked for a copy, as a reference count with names on it.
 *
 * The physical files go when the last row for a book goes, and not before. Two profiles on one device that
 * both want the same book cost one download; removing one of them leaves the other's copy alone.
 *
 * The profile foreign key cascades, so deleting a profile decrements the count without anybody remembering
 * to — which is criterion 5 expressed as a constraint rather than as code that could be forgotten. Deleting
 * the *files* is still a deliberate step afterwards, because a cascade cannot touch a filesystem.
 */
@Entity(
    tableName = "download_requests",
    primaryKeys = ["bookKey", "profileId"],
    foreignKeys = [
        ForeignKey(
            entity = DownloadedBookEntity::class,
            parentColumns = ["bookKey"],
            childColumns = ["bookKey"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = ProfileEntity::class,
            parentColumns = ["profileId"],
            childColumns = ["profileId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("bookKey"), Index("profileId")],
)
data class DownloadRequestEntity(
    val bookKey: String,
    val profileId: String,
    val requestedAt: Long,
    /**
     * PD-003 / PRODUCT_SPEC DL-006 — the device-level pin for the one shared physical copy.
     *
     * This column predates PD-003 and lives on the claim row. Repository/DAO writes therefore mirror the same
     * value to every claim for a book; callers never treat it as profile-owned state. Keeping the existing
     * storage shape avoids a migration whose only purpose would be moving an already-unambiguous boolean.
     */
    val isPinned: Boolean,
)

/**
 * PRODUCT_SPEC MGR-001 — an unsaved metadata edit, kept until the user saves or discards it.
 *
 * ### Why the edit is one opaque column
 *
 * Nothing queries inside a draft. It is read whole by the editor that wrote it and by nothing else, so
 * fifteen columns would buy nothing and would cost a migration every time MGR-001's field list changes.
 * A column per field would also make the draft's shape a database concern, when it is the *form's* shape.
 *
 * The trade is that a draft written by a newer build may not parse in an older one. That is handled where
 * it is read — an unreadable draft is discarded rather than crashing the editor — which is the same rule
 * `AuthEntityMappers` applies to an unrecognised capability name, and for the same reason.
 *
 * ### Why it is not an outbox
 *
 * MGR-001 is explicit that privileged edits are not queued for blind offline execution in version 1. So
 * nothing drains this table, no worker looks at it, and a draft never becomes a request on its own. It is
 * a saved form, and the user is the only thing that submits it.
 */
@Entity(
    tableName = "metadata_draft",
    foreignKeys = [
        ForeignKey(
            entity = ProfileEntity::class,
            parentColumns = ["profileId"],
            childColumns = ["profileId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("profileId")],
)
data class MetadataDraftEntity(
    /** `EntityKey.scoped(profileId, bookKey)` — one draft per book per profile, which is the whole rule. */
    @PrimaryKey val draftId: String,
    val profileId: String,
    /**
     * The server's own item id, **not** a server-scoped key like every other table here.
     *
     * A draft belongs to a profile, and a profile belongs to exactly one server, so the server is already
     * decided by [profileId]. Scoping it again would mean looking the server up to read a draft, which is a
     * query to answer a question the row's own owner has already answered.
     */
    val bookKey: String,
    /** The form, serialized. Opaque to Room and to SQL; see the class comment. */
    val payload: String,
    val savedAt: Long,
)
