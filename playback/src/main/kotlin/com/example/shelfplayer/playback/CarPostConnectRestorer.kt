package com.example.shelfplayer.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.example.shelfplayer.core.common.log.LogField
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.library.PlaybackSession
import com.example.shelfplayer.domain.repository.PlaybackOpenOwner

/**
 * Issue #88 / #185 — installs the last book into an idle player once a car controller is connected.
 *
 * It owns only the decision and the install; every collaborator is a narrow function so the behaviour is
 * testable against a real player without constructing the service. Behaviour is the service's original
 * post-connect behaviour, with AUTH-002 profile checks across suspensions:
 * - On a cold player, Arm shows the last book first, then replaces the display item with a prepared, paused queue.
 * - ArmAndPlay opens and plays the queue, falling back to the cached book for display if opening fails.
 * - None (the Never policy) installs the display-only holder: no prepare, no play, no /play session.
 * - Every install re-checks profile identity, the profile lock and player contents after suspension, because the
 *   driver or phone may have changed state while a network read was in flight.
 */
internal class CarPostConnectRestorer(
    private val activeProfileId: suspend () -> ProfileId?,
    private val profileGeneration: () -> Long?,
    private val isRequestCurrent: () -> Boolean = { true },
    private val commands: PlaybackCommands,
    private val isProfileLocked: suspend () -> Boolean,
    /** The last played book id, after one allowed account refresh when the cache was empty. */
    private val lastPlayedBookId: suspend () -> LibraryItemId?,
    /** The metadata-only holder for the resume candidate, optionally allowing one account refresh. */
    private val heldResume: suspend (allowRefresh: Boolean) -> AutoLibrary.HeldResume?,
    private val openQueue: suspend (PlaybackOpenOwner, LibraryItemId) -> Prepared?,
    private val acceptQueue: suspend (Prepared, suspend () -> Boolean, () -> Unit) -> Boolean,
    private val observer: Observer,
) {
    data class Prepared(val session: PlaybackSession, val queue: MediaItems.Queue)

    /** Diagnostics seam; implementations must not affect behaviour. */
    interface Observer {
        /** [player] is null for messages that never carried player fields. */
        fun note(message: String, player: Player?)

        fun installing(direction: String, item: MediaItem, extraFields: List<LogField>)
    }

    /** Applies the policy [action] to [current]. Named `restore` so it never reads as the scope function. */
    suspend fun restore(action: AutoStartAction, current: Player) {
        val generation = profileGeneration() ?: return
        val profileId = activeProfileId() ?: return
        val claim = PlaybackOpenOwner(profileId, generation)
        if (superseded(current, claim)) return
        when (action) {
            AutoStartAction.ArmAndPlay -> startLastBook(current, claim, play = true)

            AutoStartAction.Arm -> {
                // Setting an item on a previously prepared player can prepare it immediately.
                val holder = if (current.playbackState == Player.STATE_IDLE) {
                    holdLastBook(current, claim) ?: return
                } else {
                    null
                }
                startLastBook(current, claim, play = false, holder = holder)
            }

            AutoStartAction.Suppressed ->
                observer.note("A car connected while the account was locked; nothing started", null)

            // "Never react" means no audio/session side effect. Issue #88 still publishes the last
            // identity so Android Auto is not left in STATE_NONE with an empty playback surface.
            AutoStartAction.None -> holdLastBook(current, claim)
        }
    }

    /** Loads the last played book, playing it or leaving it paused. Silent when there is nothing to load. */
    private suspend fun startLastBook(
        current: Player,
        claim: PlaybackOpenOwner,
        play: Boolean,
        holder: MediaItem? = null,
    ) {
        val bookId = holder?.let(MediaItems::bookIdOf) ?: lastPlayedBookId()
        if (bookId == null) {
            observer.note("Android Auto post-connect found no resumable book", null)
            return
        }
        if (superseded(current, claim, holder)) {
            observer.note("Android Auto post-connect playable install was superseded", current)
            return
        }
        val prepared = openQueue(claim, bookId)
        if (prepared == null) {
            observer.note("Android Auto post-connect could not open the resume queue", null)
            if (holder == null && !superseded(current, claim)) {
                holdLastBook(current, claim, expectedBookId = bookId)
            }
            return
        }
        if (prepared.session.profileId != claim.profileId || superseded(current, claim, holder)) {
            observer.note("Android Auto post-connect playable queue was superseded", current)
            return
        }
        var effectsApplied = false
        val accepted = acceptQueue(prepared, { !superseded(current, claim, holder) }) {
            effectsApplied = install(current, claim, prepared.queue, play, holder)
        }
        if (!accepted || !effectsApplied) {
            observer.note("Android Auto post-connect output was no longer authorized", current)
        }
    }

    private fun install(
        current: Player,
        claim: PlaybackOpenOwner,
        queue: MediaItems.Queue,
        play: Boolean,
        holder: MediaItem?,
    ): Boolean {
        observer.installing(
            direction = "installing",
            item = queue.item,
            extraFields = listOf(
                LogField.Public("mode", if (play) "play" else "arm"),
                LogField.Millis("startAt", queue.startPositionMs),
            ),
        )
        return commands.installAndPrepare(
            current = current,
            item = queue.item,
            startPositionMs = queue.startPositionMs,
            authorizedBeforeInstall = { ownsPlacement(current, claim, holder) },
            stillAuthorizedAfterInstall = { ownsPlacement(current, claim, queue.item) },
            startPlaying = play,
        )
    }

    /**
     * Publishes a paused display item and returns it only if this request installed it.
     *
     * The second profile/lock/emptiness check is after the possible account reconcile.
     */
    private suspend fun holdLastBook(
        current: Player,
        claim: PlaybackOpenOwner,
        expectedBookId: LibraryItemId? = null,
    ): MediaItem? {
        val held = heldResume(expectedBookId == null)
        if (held == null) {
            observer.note("Android Auto held resume candidate was empty", null)
            return null
        }
        if (superseded(current, claim)) {
            observer.note("Android Auto held resume install was superseded", current)
            return null
        }
        if (expectedBookId != null && MediaItems.bookIdOf(held.item) != expectedBookId) {
            observer.note("Android Auto cached resume candidate changed after queue open failed", null)
            return null
        }
        observer.installing(
            direction = "installing-holder",
            item = held.item,
            extraFields = listOf(LogField.Millis("startAt", held.startPositionMs)),
        )
        val installed = commands.install(
            current,
            held.item,
            held.startPositionMs,
            authorizedBeforeInstall = { ownsPlacement(current, claim) },
            stillAuthorizedAfterInstall = { ownsPlacement(current, claim, held.item) },
        )
        if (installed) observer.note("A car connected and the last book was held for display", current)
        return held.item.takeIf { installed }
    }

    private suspend fun superseded(current: Player, claim: PlaybackOpenOwner, expected: MediaItem? = null): Boolean {
        // Check the lock after the identity lookup, which can suspend while the profile becomes locked.
        val validProfile = activeProfileId() == claim.profileId && !isProfileLocked()
        return !validProfile || !ownsPlacement(current, claim, expected)
    }

    private fun ownsPlacement(current: Player, claim: PlaybackOpenOwner, expected: MediaItem? = null): Boolean {
        if (profileGeneration() != claim.generation || !isRequestCurrent()) return false
        return if (expected == null) {
            current.mediaItemCount == 0
        } else {
            current.mediaItemCount == 1 && current.currentMediaItem == expected
        }
    }
}
