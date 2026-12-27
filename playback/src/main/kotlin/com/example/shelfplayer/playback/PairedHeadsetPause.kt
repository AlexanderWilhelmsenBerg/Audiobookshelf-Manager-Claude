package com.example.shelfplayer.playback

import android.os.Bundle
import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands
import kotlinx.coroutines.withTimeoutOrNull

/** The app checks the local grant, the installation ID and the other package's signing identity. */
interface PairedPlaybackIdentity {
    val isCompanion: Boolean
    fun peer(): PairedPlaybackPeer?
}

data class PairedPlaybackPeer(val packageName: String, val installation: String)

/**
 * PLAY-001 / ROUTE-001. A headset key can arrive at the car's session. Use the existing Companion
 * v1 wire names so a linked Companion can ask the host to pause. A toggle can only stop an already
 * playing headset here. No session ever learns the other player's queue, position or profile.
 */
@OptIn(UnstableApi::class)
internal object PairedHeadsetPause {
    const val ACTION = "bookwave.playback.paired_headset_transport.v1"
    const val TRANSPORT = "transport"
    const val INSTALLATION = "bookwave.paired_installation"
    private const val TIMEOUT_MS = 2_000L
    private val dispatchers = setOf("com.android.bluetooth", "com.google.android.googlequicksearchbox")
    private val pauseKeys = setOf(
        KeyEvent.KEYCODE_MEDIA_PAUSE,
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        KeyEvent.KEYCODE_HEADSETHOOK,
    )

    fun isPauseKey(controller: MediaSession.ControllerInfo, key: KeyEvent): Boolean =
        controller.isPackageNameVerified && controller.packageName in dispatchers && key.keyCode in pauseKeys

    fun accepts(controller: MediaSession.ControllerInfo, peer: PairedPlaybackPeer?): Boolean =
        peer != null && controller.isPackageNameVerified && controller.packageName == peer.packageName &&
            controller.connectionHints.getString(INSTALLATION) == peer.installation

    fun connection(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult =
        MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
            .setAvailableSessionCommands(SessionCommands.Builder().add(SessionCommand(ACTION, Bundle.EMPTY)).build())
            .setAvailablePlayerCommands(Player.Commands.Builder().build())
            .build()

    fun canPause(transport: String?, headset: String?, heard: String?, playing: Boolean): Boolean =
        playing && headset != null && headset == heard && (transport == "Pause" || transport == "Toggle")

    fun apply(player: Player, transport: String?, headset: String?, heard: String?): Boolean {
        if (!canPause(transport, headset, heard, player.isPlaying)) return false
        player.pause()
        return true
    }

    suspend fun forward(connector: SessionConnector, peer: PairedPlaybackPeer, stillAuthorized: () -> Boolean) {
        val hints = Bundle().apply { putString(INSTALLATION, peer.installation) }
        withTimeoutOrNull(TIMEOUT_MS) {
            val host = try {
                connector.connectPeer(peer.packageName, hints)
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: SecurityException) {
                null
            } ?: return@withTimeoutOrNull
            try {
                val command = SessionCommand(ACTION, Bundle.EMPTY)
                if (host.isConnected && host.isSessionCommandAvailable(command) && stillAuthorized()) {
                    val args = Bundle().apply { putString(TRANSPORT, "Pause") }
                    host.sendCustomCommand(command, args).awaitOutcome()
                }
            } catch (_: IllegalStateException) {
                // A session can close after the command check. Never retry a pause against a new player.
            } finally {
                host.release()
            }
        }
    }
}
