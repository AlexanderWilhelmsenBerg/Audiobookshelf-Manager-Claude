package com.example.shelfplayer.playback

import androidx.media3.common.MediaItem
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionToken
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

    /**
     * Session availability, not playback state.
     *
     * A STARTED UI may observe this so a session that appears or is replaced while the Activity is already
     * foreground can be attached without polling or using the service-component token.
     */
    val token: StateFlow<SessionToken?> = _token.asStateFlow()

    /** TV control may stay reachable for an existing session without exposing Media3 tokens to the app. */
    val available: Flow<Boolean> = token.map { it != null }.distinctUntilChanged()

    /** Only the owning service can provide the in-process TV pause target. */
    internal fun publish(current: MediaSession) = publish(current.token, current)

    fun publish(sessionToken: SessionToken) = publish(sessionToken, null)

    private fun publish(sessionToken: SessionToken, current: MediaSession?) = synchronized(lock) {
        session = current
        _token.value = sessionToken
    }

    /**
     * PLAY-002. On the player thread, route even an already-paused transfer through the normal
     * command path. Resolve the player now because decoder recovery can replace it in this session.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    internal fun pauseForTv(token: SessionToken, expected: MediaItem): Boolean {
        val current = synchronized(lock) { session?.takeIf { _token.value == token } } ?: return false
        val player = current.player as? ResumeFreshnessPlayer ?: return false
        if (!sameBook(player.currentMediaItem, expected)) return false
        player.pause()
        return current.player === player && currentToken() == token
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
            _token.value = null
        }
    }
}
