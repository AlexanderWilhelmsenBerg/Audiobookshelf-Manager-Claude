package com.example.shelfplayer.playback

import android.os.Handler
import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import com.example.shelfplayer.core.common.time.AppClock
import com.example.shelfplayer.core.model.playback.PlaybackSettings

/** Bridges Media3's key callback to the existing transport boundary. */
@OptIn(UnstableApi::class)
internal class ServiceButtonRouting(
    private val outputs: AudioOutputRouter,
    private val clock: AppClock,
    private val currentScope: () -> ButtonPlayScope,
    private val carPresent: () -> Boolean,
    private val carPackages: Set<String>,
) {
    private class PauseRelay(val session: MediaSession, val player: Player)

    private val requests = ButtonPlayRequests()
    private var pauseRelay: PauseRelay? = null
    private var enabled = true
    private var sonyEnabled = false
    var sony: SonyTapMonitor? = null

    fun settings(settings: PlaybackSettings) {
        if (enabled != settings.headsetButtonRouting || sonyEnabled != settings.sonyTapDetection) requests.clear()
        enabled = settings.headsetButtonRouting
        sonyEnabled = settings.sonyTapDetection
        updateMonitor()
    }

    fun updateMonitor() {
        val listen = enabled && sonyEnabled && carPresent()
        sony?.update(listen, if (listen) outputs.localOutputs.buttonCandidates() else emptySet())
    }

    fun clear() {
        requests.clear()
        pauseRelay = null
    }

    fun sonyTap(id: String) {
        if (enabled && sonyEnabled && carPresent()) requests.sonyTap(id, currentScope(), now())
    }

    fun takePairedHeadsetTap(id: String): Boolean =
        sony?.canUseTap(id) == true && requests.takePhysicalTap(id, currentScope(), now())

    fun key(session: MediaSession, controller: MediaSession.ControllerInfo, event: KeyEvent?) {
        observePauseRelay(session, controller, event)
        if (event?.action == KeyEvent.ACTION_UP && !event.isCanceled) return
        val trusted = controller.isPackageNameVerified && carPresent()
        if (event == null || !trusted || !event.isInitialDown()) {
            requests.clear()
            return
        }
        val car = controller.packageName in carPackages
        if (!enabled && !car) {
            requests.clear()
            return
        }
        val ids = outputs.localOutputs.buttonCandidates()
        val claim = requests.down(
            ButtonDown(
                event.keyCode,
                controller.caller(),
                car,
                currentScope(),
                ids,
                now(),
                outputs.localOutputs.soleButtonHeadset(ids),
            ),
        ) ?: return
        // Media3 1.11 can deliver an explicit Play as its own notification controller, inline in this
        // dispatch. Expire relay permission on the next looper turn. Delayed toggles need the original caller.
        Handler(session.player.applicationLooper).post { requests.endDispatch(claim) }
    }

    private fun observePauseRelay(session: MediaSession, controller: MediaSession.ControllerInfo, event: KeyEvent?) {
        pauseRelay = null
        val explicitPause = event?.keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE && event.isInitialDown()
        if (!explicitPause || !controller.isPackageNameVerified || controller.packageName !in carPackages) return
        val relay = PauseRelay(session, session.player)
        pauseRelay = relay
        // Media3 1.11 dispatches explicit Pause inline through its notification controller. Never
        // correlate delayed keys or ordinary app commands, even when the key has no event timestamp.
        Handler(relay.player.applicationLooper).post { if (pauseRelay === relay) pauseRelay = null }
    }

    fun consumeCarPauseRelay(play: Boolean, session: MediaSession?): Boolean {
        val relay = pauseRelay ?: return false
        pauseRelay = null
        if (play || session == null) return false
        if (session !== relay.session || session.player !== relay.player) return false
        val controller = session.controllerForCurrentRequest
        return controller?.isPackageNameVerified == true && session.isMediaNotificationController(controller)
    }

    fun transport(play: Boolean, session: MediaSession?, player: Player): ButtonDestination? {
        val controller = session?.controllerForCurrentRequest
        val directCar = controller != null && controller.packageName in carPackages && controller.isPackageNameVerified
        val freshPlay = play && (!player.playWhenReady || player.playerError != null)
        if (directCar || !freshPlay || !carPresent()) {
            clear()
            return null
        }
        return requests.consume(
            ButtonCommand(
                true,
                controller?.caller(),
                controller?.isPackageNameVerified == true && session.isMediaNotificationController(controller),
            ),
            currentScope(),
            outputs.localOutputs.buttonCandidates(),
            now(),
        )
    }

    /** Only listener intent is submitted. The caller's existing guarded Play owns any player start. */
    fun apply(target: ButtonDestination?): Boolean {
        if (outputs.outputLock.value != null || target == null) return true
        return when (target) {
            ButtonDestination.Car -> outputs.selectCarFromGenericController()

            ButtonDestination.Refused -> false

            is ButtonDestination.Headset -> {
                val id = target.id
                val candidates = outputs.localOutputs.buttonCandidates()
                val valid = if (target.exact) {
                    sony?.canUseTap(id) == true
                } else {
                    outputs.localOutputs.soleButtonHeadset(candidates) == id
                }
                valid && id in candidates &&
                    (
                        outputs.explicitSelection.value?.outputId == id ||
                            outputs.handoffs.select(id, OutputIntentOwner.Destination.Output)
                        )
            }
        }
    }

    fun close() {
        clear()
        sony?.close()
        sony = null
    }

    private fun now() = clock.elapsed().inWholeMilliseconds
    private fun KeyEvent.isInitialDown() = action == KeyEvent.ACTION_DOWN && repeatCount == 0 && !isCanceled
    private fun MediaSession.ControllerInfo.caller() = ButtonController(packageName, uid)
}
