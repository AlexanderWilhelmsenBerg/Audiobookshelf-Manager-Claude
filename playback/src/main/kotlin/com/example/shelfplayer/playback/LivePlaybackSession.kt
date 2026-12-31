package com.example.shelfplayer.playback

import androidx.media3.common.MediaItem
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionToken
import com.example.shelfplayer.core.model.library.Chapter
import com.example.shelfplayer.domain.repository.PlaybackOpenOwner
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * PRODUCT_SPEC PLAY-001 / issue #75 — the direct token of the MediaSession that already exists in this
 * process.
 *
 * This is deliberately **not playback state**. A token says only that [PlaybackService] has built a live
 * session; whether that session contains a book, is playing, is paused, or is empty remains a fact owned by
 * Media3 and projected by [PlaybackController].
 *
 * The distinction is what keeps ordinary app launch lazy. [SessionConnector] can use this direct session
 * token to attach the phone UI to a service that is already alive, while the normal service-component token
 * remains reserved for explicit playback commands that are allowed to start the service.
 *
 * The service and activity share a process (the service declares no `android:process`), so no persisted
 * flag, exported intent extra, or second playback repository is needed.
 */
@Singleton
class LivePlaybackSession @Inject constructor() {
    private val lock = Any()
    private val _token = MutableStateFlow<SessionToken?>(null)
    private var session: MediaSession? = null
    private var resolution: ControllerQueueResolution? = null

    /**
     * Session availability, not playback state.
     *
     * A STARTED UI may observe this so a session that appears or is replaced while the Activity is already
     * foreground can be attached without polling or using the service-component token.
     */
    val token: StateFlow<SessionToken?> = _token.asStateFlow()

    /** TV control may stay reachable for an existing session without exposing Media3 tokens to the app. */
    val available: Flow<Boolean> = token.map { it != null }.distinctUntilChanged()

    /** Only the service can publish a queue policy and a live, in-process player. */
    internal fun publish(current: MediaSession, policy: ControllerQueueResolution? = null) =
        publish(current.token, current, policy)

    fun publish(sessionToken: SessionToken) = publish(sessionToken, null, null)

    private fun publish(sessionToken: SessionToken, current: MediaSession?, policy: ControllerQueueResolution?) =
        synchronized(lock) {
            session = current
            resolution = policy
            _token.value = sessionToken
        }

    /** Bind the request to this service and decoder. A replacement cannot inherit it. */
    internal fun installation(
        token: SessionToken?,
        owner: PlaybackOpenOwner,
        queue: MediaItems.Queue,
    ): DirectBookInstallation? = synchronized(lock) {
        val current = session?.takeIf { _token.value == token } ?: return null
        val player = current.player as? ResumeFreshnessPlayer ?: return null
        val policy = resolution ?: return null
        DirectBookInstallation(player, queue, owner, policy) {
            currentToken() == token && current.player === player
        }
    }

    private fun playerFor(token: SessionToken?): ResumeFreshnessPlayer? = synchronized(lock) {
        session?.takeIf { _token.value == token }?.player as? ResumeFreshnessPlayer
    }

    /** Take one player-thread snapshot for a command, even if the controller still presents the old book. */
    internal fun installedBook(token: SessionToken?): InstalledBook? {
        val player = playerFor(token) ?: return null
        val item = player.installedItem?.takeUnless(MediaItems::isResumePlaceholder) ?: return null
        return InstalledBook(player, item) { playerFor(token) === player && player.installedItem === item }
    }

    /** A TV may request status or send a command before the controller receives the new timeline. */
    internal fun installedPlayback(
        token: SessionToken,
        chapters: List<Chapter>,
        positions: AudioOutputRouter.PositionAccess,
    ): PlaybackUiState? = playerFor(token)?.installedPlayback(chapters, positions)

    /** An ordinary Stop also revokes an empty session's pending Play or a display-only holder. */
    internal fun stop(token: SessionToken?, command: () -> Long) {
        val player = playerFor(token) ?: return
        val item = player.installedItem
        player.stopInstalled(command) { playerFor(token) === player && player.installedItem === item }
    }

    /**
     * PLAY-002. On the player thread, route even an already-paused transfer through the normal
     * command path. Resolve the player now because decoder recovery can replace it in this session.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    internal fun pauseForTv(token: SessionToken, expected: MediaItem): Boolean {
        val player = playerFor(token) ?: return false
        if (!sameBook(player.installedItem, expected)) return false
        player.pause()
        return playerFor(token) === player
    }

    private fun sameBook(item: MediaItem?, expected: MediaItem) =
        item != null && !MediaItems.isResumePlaceholder(item) &&
            MediaItems.bookIdOf(item) == MediaItems.bookIdOf(expected) &&
            MediaItems.ownerOf(item) == MediaItems.ownerOf(expected)

    /** Returns a direct token only when this process currently owns a live session. */
    fun currentToken(): SessionToken? = _token.value

    /**
     * Clears only the session being destroyed.
     *
     * Matching matters if service teardown ever overlaps replacement: a late destroy from an older session
     * must not erase the newer session's attach handle.
     */
    fun clear(sessionToken: SessionToken) = synchronized(lock) {
        if (_token.value == sessionToken) {
            session = null
            resolution = null
            _token.value = null
        }
    }
}
