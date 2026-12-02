package com.example.shelfplayer.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player

/** The service-owned boundary for commands that can make the current Media3 item audible. */
internal interface PlaybackCommands {
    fun prepare(current: Player, stillAuthorized: () -> Boolean, holdForSeek: Boolean = false): Boolean

    fun play(current: Player, stillAuthorized: () -> Boolean, beforeRawPlay: () -> Unit = {}): Boolean

    /** A paused holder/materialization uses the same authorization without preparing or starting audio. */
    fun install(
        current: Player,
        item: MediaItem,
        startPositionMs: Long,
        authorizedBeforeInstall: () -> Boolean,
        stillAuthorizedAfterInstall: () -> Boolean,
    ): Boolean

    /** Installs a newly accepted queue and makes it ready only while the originating request still owns it. */
    fun installAndPrepare(
        current: Player,
        item: MediaItem,
        startPositionMs: Long,
        authorizedBeforeInstall: () -> Boolean,
        stillAuthorizedAfterInstall: () -> Boolean,
        startPlaying: Boolean,
    ): Boolean
}

/** Synchronous by design: all callers run on Media3's existing player thread. */
internal class PlaybackCommandEffects(
    private val currentPlayer: () -> Player?,
    private val itemGeneration: () -> Long,
    private val isAttached: (Player) -> Boolean,
    private val protectOutput: (Player, Boolean, Boolean) -> ManualPlayProtection,
    private val canRunDecoder: (Player) -> Boolean = { true },
    private val allowPlayWithFocus: () -> Boolean = { true },
    private val onQueueInstall: (Long) -> Unit = {},
) : PlaybackCommands {
    override fun prepare(current: Player, stillAuthorized: () -> Boolean, holdForSeek: Boolean): Boolean {
        val expectedItemGeneration = itemGeneration()
        if (!canActivate(current, expectedItemGeneration, stillAuthorized)) return false
        if (current.playWhenReady &&
            protectOutput(current, true, holdForSeek) == ManualPlayProtection.Denied
        ) {
            return false
        }
        if (!canActivate(current, expectedItemGeneration, stillAuthorized) ||
            (holdForSeek && current.playWhenReady)
        ) {
            return false
        }
        current.prepare()
        return isCurrent(current, expectedItemGeneration, stillAuthorized)
    }

    override fun play(current: Player, stillAuthorized: () -> Boolean, beforeRawPlay: () -> Unit): Boolean =
        activate(current, stillAuthorized, beforeRawPlay) {
            protectOutput(current, true, false) != ManualPlayProtection.Denied
        }

    /** Continuation of an interrupted Play with its own same-output proof. */
    internal fun resumeOnSameOutput(
        current: Player,
        stillAuthorized: () -> Boolean,
        prepareOutput: () -> Boolean,
    ): Boolean = activate(current, stillAuthorized, {}, prepareOutput)

    private fun activate(
        current: Player,
        stillAuthorized: () -> Boolean,
        beforeRawPlay: () -> Unit,
        prepareOutput: () -> Boolean,
    ): Boolean {
        val expectedItemGeneration = itemGeneration()
        if (!canActivate(current, expectedItemGeneration, stillAuthorized) ||
            (!current.playWhenReady && !prepareOutput())
        ) {
            return false
        }
        if (!canActivate(current, expectedItemGeneration, stillAuthorized) ||
            (!current.playWhenReady && !allowPlayWithFocus())
        ) {
            return false
        }
        beforeRawPlay()
        if (!canActivate(current, expectedItemGeneration, stillAuthorized)) return false
        current.play()
        return true
    }

    override fun install(
        current: Player,
        item: MediaItem,
        startPositionMs: Long,
        authorizedBeforeInstall: () -> Boolean,
        stillAuthorizedAfterInstall: () -> Boolean,
    ): Boolean {
        val beforeInstall = itemGeneration()
        // Installing a paused/armed queue must not inherit a stale playWhenReady from an empty player.
        if (!isCurrent(current, beforeInstall, authorizedBeforeInstall) || shouldRefuseInheritedPlayback(current)) {
            return false
        }
        onQueueInstall(startPositionMs)
        current.setMediaItem(item, startPositionMs)
        val installedGeneration = itemGeneration()
        val installed = {
            current.currentMediaItem == item && stillAuthorizedAfterInstall()
        }
        return isCurrent(current, installedGeneration, installed)
    }

    override fun installAndPrepare(
        current: Player,
        item: MediaItem,
        startPositionMs: Long,
        authorizedBeforeInstall: () -> Boolean,
        stillAuthorizedAfterInstall: () -> Boolean,
        startPlaying: Boolean,
    ): Boolean {
        if (!install(current, item, startPositionMs, authorizedBeforeInstall, stillAuthorizedAfterInstall)) return false
        val installed = { current.currentMediaItem == item && stillAuthorizedAfterInstall() }
        if (!prepare(current, installed)) return false
        return !startPlaying || play(current, installed)
    }

    private fun isCurrent(current: Player, expectedItemGeneration: Long, stillAuthorized: () -> Boolean): Boolean =
        currentPlayer() === current && isAttached(current) &&
            itemGeneration() == expectedItemGeneration && stillAuthorized()

    private fun canActivate(current: Player, expectedItemGeneration: Long, stillAuthorized: () -> Boolean): Boolean =
        isCurrent(current, expectedItemGeneration, stillAuthorized) && canRunDecoder(current)

    private fun shouldRefuseInheritedPlayback(current: Player): Boolean {
        if (!current.playWhenReady) return false
        if (protectOutput(current, false, true) == ManualPlayProtection.Denied) return true
        return current.playWhenReady
    }
}
