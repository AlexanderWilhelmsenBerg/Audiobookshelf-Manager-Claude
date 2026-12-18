package com.example.shelfplayer.playback

import android.os.Bundle
import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands
import androidx.media3.session.SessionResult
import kotlinx.coroutines.withTimeoutOrNull

/** The app supplies the approved install and its signature-checked package. No credentials cross this channel. */
interface PairedPlaybackIdentity {
    val isCompanion: Boolean
    fun peer(): PairedPlaybackPeer?
}

data class PairedPlaybackPeer(val packageName: String, val installation: String)

internal enum class HeadsetTransport { Play, Pause, Toggle }

internal fun pairedHeadsetKey(
    keyCode: Int,
    bluetoothDispatcher: Boolean,
    matchedPhysicalTap: Boolean,
    uniqueHeadset: Boolean,
): HeadsetTransport? = when {
    !uniqueHeadset -> null
    keyCode == KeyEvent.KEYCODE_MEDIA_PLAY && bluetoothDispatcher -> HeadsetTransport.Play
    keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE && bluetoothDispatcher -> HeadsetTransport.Pause
    keyCode in pairedToggleKeys && matchedPhysicalTap -> HeadsetTransport.Toggle
    else -> null
}

internal val pairedToggleKeys = setOf(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK)

/** The focus change is applied on Media3's playback thread before the car acknowledges the handoff. */
@OptIn(UnstableApi::class)
internal suspend fun releaseMedia3FocusForHeadset(player: ExoPlayer): Boolean {
    player.setAudioAttributes(player.audioAttributes, false)
    return OutputHandoffPreparation.awaitMessage(player)
}

@OptIn(UnstableApi::class)
internal class PairedPlayback(private val identity: PairedPlaybackIdentity, private val connector: SessionConnector) {
    private var headsetLease: MediaController? = null
    private var headsetOutput: String? = null
    private var carLease: MediaSession.ControllerInfo? = null

    /** The car keeps its current transport policy across Pause while this connection exists. */
    val carYielded: Boolean get() = carLease != null
    val mainOwnsFocus: Boolean get() {
        val controller = headsetLease ?: return false
        return controller.isConnected && controller.isSessionCommandAvailable(
            SessionCommand(SHARE_FOCUS, Bundle.EMPTY),
        ) &&
            identity.peer() != null
    }

    fun accepts(controller: MediaSession.ControllerInfo): Boolean {
        val peer = identity.peer() ?: return false
        return controller.isPackageNameVerified && controller.packageName == peer.packageName &&
            controller.connectionHints.getString(INSTALLATION) == peer.installation
    }

    fun authorizeCarLease(controller: MediaSession.ControllerInfo) {
        carLease = controller
    }

    fun retireCarLease(controller: MediaSession.ControllerInfo): Boolean {
        if (carLease != controller) return false
        carLease = null
        return true
    }

    fun endCarLease(session: MediaSession?) {
        val controller = carLease ?: return
        carLease = null
        if (controller in session?.connectedControllers.orEmpty()) {
            session?.setAvailableCommands(
                controller,
                SessionCommands.Builder().build(),
                Player.Commands.Builder().build(),
            )
        }
    }

    /** The successful reply comes after Companion has turned off Media3 focus handling. */
    suspend fun acquireHeadsetLease(output: String, authorized: () -> Boolean): Boolean {
        if (mainOwnsFocus) return headsetOutput == output && authorized()
        val peer = identity.peer()?.takeIf { authorized() } ?: return false
        val controller = connect(peer) ?: return false
        val current = { authorized() && identity.peer() == peer }
        try {
            val accepted = current() && requestCarFocusRelease(controller) && current()
            if (accepted) {
                headsetLease?.release()
                headsetLease = controller
                headsetOutput = output
            }
            return accepted
        } finally {
            if (headsetLease !== controller) controller.release()
        }
    }

    suspend fun sendHeadset(transport: HeadsetTransport, authorized: () -> Boolean) {
        val peer = identity.peer() ?: return
        val controller = connect(peer) ?: return
        try {
            if (authorized() && identity.peer() == peer) {
                val args = Bundle().apply { putString(TRANSPORT, transport.name) }
                send(controller, HEADSET_TRANSPORT, args)
            }
        } finally {
            controller.release()
        }
    }

    fun endHeadsetLease() {
        val controller = headsetLease
        headsetLease = null
        headsetOutput = null
        controller?.release()
    }

    fun outputSelected(output: String?) {
        if (headsetOutput != null && headsetOutput != output) endHeadsetLease()
    }

    fun close() {
        endHeadsetLease()
        carLease = null
    }

    private suspend fun connect(peer: PairedPlaybackPeer): MediaController? = withTimeoutOrNull(CONNECT_TIMEOUT_MS) {
        try {
            connector.connectPeer(peer.packageName, Bundle().apply { putString(INSTALLATION, peer.installation) })
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    private suspend fun requestCarFocusRelease(controller: MediaController): Boolean =
        withTimeoutOrNull(CONNECT_TIMEOUT_MS) { send(controller, SHARE_FOCUS, Bundle.EMPTY) } == true

    companion object {
        const val LOCAL_PLAY = "bookwave.playback.play_in_headset.v1"
        const val HEADSET_TRANSPORT = "bookwave.playback.paired_headset_transport.v1"
        const val SHARE_FOCUS = "bookwave.playback.paired_share_focus.v1"
        const val TRANSPORT = "transport"
        const val BLUETOOTH = "com.android.bluetooth"
        const val GOOGLE = "com.google.android.googlequicksearchbox"
        private const val INSTALLATION = "bookwave.paired_installation"
        private const val CONNECT_TIMEOUT_MS = 2_000L

        suspend fun send(controller: MediaController, action: String, args: Bundle): Boolean {
            val command = SessionCommand(action, Bundle.EMPTY)
            if (!controller.isConnected || !controller.isSessionCommandAvailable(command)) return false
            return try {
                controller.sendCustomCommand(command, args).awaitOutcome().resultCode == SessionResult.RESULT_SUCCESS
            } catch (_: IllegalStateException) {
                // The target session may close between the command check and binder delivery.
                false
            }
        }
    }
}
