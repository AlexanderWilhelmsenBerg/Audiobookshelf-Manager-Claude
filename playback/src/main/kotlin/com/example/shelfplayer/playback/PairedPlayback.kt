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
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull

/** The app supplies the approved install and its signature-checked package. No credentials cross this channel. */
interface PairedPlaybackIdentity {
    val isCompanion: Boolean
    val companionPlaying: StateFlow<Boolean>? get() = null
    fun reportCarPlaying(playing: Boolean) = Unit
    fun peer(): PairedPlaybackPeer?
}

data class PairedPlaybackPeer(val packageName: String, val installation: String)

internal enum class HeadsetTransport { Play, Pause, Toggle }

/** A toggle is interpreted by the main player, never against Companion's car state. */
@OptIn(UnstableApi::class)
internal fun pairedHeadsetKey(controller: MediaSession.ControllerInfo, key: KeyEvent): HeadsetTransport? {
    if (!controller.isPackageNameVerified || controller.packageName !in pairedHeadsetDispatchers) return null
    return when (key.keyCode) {
        KeyEvent.KEYCODE_MEDIA_PLAY -> HeadsetTransport.Play
        KeyEvent.KEYCODE_MEDIA_PAUSE -> HeadsetTransport.Pause
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> HeadsetTransport.Toggle
        else -> null
    }
}

internal fun KeyEvent.isVirtualToggle(): Boolean {
    val toggle = keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || keyCode == KeyEvent.KEYCODE_HEADSETHOOK
    return toggle && (deviceId <= 0 || device?.isVirtual == true)
}

private val pairedHeadsetDispatchers = setOf("com.android.bluetooth", "com.google.android.googlequicksearchbox")

internal fun AudioOutputRouter.headsetTarget(acceptSelection: Boolean): String? {
    val outputs = localOutputs
    val candidates = outputs.buttonCandidates()
    if (acceptSelection) {
        selectedId.value?.takeIf { it in candidates }?.let {
            if (outputs.soleButtonHeadset(setOf(it)) == it) return it
        }
    }
    return outputs.soleButtonHeadset(candidates)
}

/** The focus change is applied on Media3's playback thread before the car acknowledges the handoff. */
@OptIn(UnstableApi::class)
internal suspend fun releaseMedia3FocusForHeadset(player: ExoPlayer): Boolean {
    player.setAudioAttributes(player.audioAttributes, false)
    return OutputHandoffPreparation.awaitMessage(player)
}

@OptIn(UnstableApi::class)
internal class PairedPlayback(private val identity: PairedPlaybackIdentity, private val connector: SessionConnector) {
    private var headsetLease: MediaController? = null
    private var headsetPeer: PairedPlaybackPeer? = null
    private var headsetOutput: String? = null
    private var carLease: MediaSession.ControllerInfo? = null

    /** The car keeps its current transport policy across Pause while this connection exists. */
    val carYielded: Boolean get() = carLease != null
    val mainOwnsFocus: Boolean get() {
        val controller = headsetLease ?: return false
        return controller.isConnected && controller.isSessionCommandAvailable(
            SessionCommand(SHARE_FOCUS, Bundle.EMPTY),
        ) &&
            headsetPeer != null && identity.peer() == headsetPeer
    }

    fun accepts(controller: MediaSession.ControllerInfo): Boolean = acceptsPeer(controller, identity.peer())

    fun connection(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
        if (!accepts(controller)) return MediaSession.ConnectionResult.reject()
        val action = if (identity.isCompanion) SHARE_FOCUS else HEADSET_TRANSPORT
        return MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
            .setAvailableSessionCommands(SessionCommands.Builder().add(SessionCommand(action, Bundle.EMPTY)).build())
            .setAvailablePlayerCommands(Player.Commands.Builder().build())
            .build()
    }

    fun authorizeCarLease(controller: MediaSession.ControllerInfo) {
        carLease = controller
    }

    /** A call may outlive the link or the controller that originally shared focus. */
    fun carResumeAuthorization(): (() -> Boolean)? {
        val original = carLease ?: return null
        return { carLease === original && accepts(original) }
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
        if (mainOwnsFocus) {
            val existing = checkNotNull(headsetLease)
            return headsetOutput == output && authorized() && requestCarFocusRelease(existing) && authorized()
        }
        val peer = identity.peer()?.takeIf { authorized() } ?: return false
        val controller = connect(peer) ?: return false
        val current = { authorized() && identity.peer() == peer }
        try {
            val accepted = current() && requestCarFocusRelease(controller) && current()
            if (accepted) {
                headsetLease?.release()
                headsetPeer = peer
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
        headsetPeer = null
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
        const val HEADSET_TRANSPORT = "bookwave.playback.paired_headset_transport.v1"
        const val SHARE_FOCUS = "bookwave.playback.paired_share_focus.v1"
        const val TRANSPORT = "transport"
        const val INSTALLATION = "bookwave.paired_installation"
        private const val CONNECT_TIMEOUT_MS = 2_000L

        fun acceptsPeer(controller: MediaSession.ControllerInfo, peer: PairedPlaybackPeer?): Boolean =
            peer != null && controller.isPackageNameVerified && controller.packageName == peer.packageName &&
                controller.connectionHints.getString(INSTALLATION) == peer.installation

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
