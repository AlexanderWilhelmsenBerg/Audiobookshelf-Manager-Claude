package com.example.shelfplayer.playback

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioRouting
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import com.example.shelfplayer.core.common.time.AppClock
import com.example.shelfplayer.core.model.playback.FocusBehaviour
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.nanoseconds

/**
 * Generation tokens reject delayed callbacks from a released or replaced AudioTrack. They do not
 * identify a physical Bluetooth device or tell Android where to send audio.
 */
internal class AudioTrackObserverEpoch {
    private val generation = AtomicLong(0)

    fun next(): Long = generation.incrementAndGet()

    fun nextSnapshot(): Long = generation.get()

    fun isCurrent(value: Long): Boolean = generation.get() == value
}

/**
 * Type-only labels for AudioTrack routes excluded from BookWave's selectable output inventory.
 * No route name, address, platform device ID or product metadata is read. A transport/category
 * must never be treated as proof that an unattributed media key came from a physical headset.
 */
internal object AudioTrackRouteTypes {
    @SuppressLint("InlinedApi")
    fun label(type: Int): String = OutputDevices.outputOf(type, null)?.role?.name ?: when (type) {
        AudioDeviceInfo.TYPE_REMOTE_SUBMIX -> "RemoteSubmix"

        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "BluetoothSco"

        AudioDeviceInfo.TYPE_HDMI,
        AudioDeviceInfo.TYPE_HDMI_ARC,
        AudioDeviceInfo.TYPE_HDMI_EARC,
        -> "Hdmi"

        AudioDeviceInfo.TYPE_TELEPHONY -> "Telephony"

        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Earpiece"

        else -> "Unclassified"
    }
}

/**
 * Passive route observations run for normal playback; diagnostic logging remains opt-in.
 * Media3's standard provider creates every output; this class never creates an extra AudioTrack,
 * chooses a route, requests focus or invokes playback transport.
 */
@OptIn(UnstableApi::class)
@Singleton
internal class AudioTrackRouteMonitor @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val lab: AudioRouteLab,
    private val clock: AppClock,
    private val endpointRegistry: LiveOutputEndpointRegistry = LiveOutputEndpointRegistry(),
) {
    @Volatile
    private var active: AudioTrack? = null

    @Volatile
    private var outputClock: ObservedOutputClock? = null

    fun latestOutputPosition(): AudioTrackTimingSample? = outputClock?.latest

    private var listener: AudioRouting.OnRoutingChangedListener? = null
    internal val headsetTrials = HeadsetOutputTrials()
    var takeBackEnabled: () -> Boolean? = { null }
    var focusPolicy: () -> FocusBehaviour? = { null }

    internal fun headsetTrialEvidence(): String {
        val selected = headsetTrials.active.value
        val captureMode = if (selected.blockCapture) "blocked" else "normal"
        val prefix = "case=${selected.name} targetPcmMs=${selected.targetPcmMs} captureMode=$captureMode " +
            "automaticTakeBack=${takeBackEnabled() ?: "unavailable"} focusPolicy=${focusPolicy()?.name ?: "unknown"}"
        val track = active ?: return "$prefix track=unavailable"
        val token = epoch.nextSnapshot()
        val details = runCatching {
            val capture = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                track.audioAttributes.allowedCapturePolicy.toString()
            } else {
                "unsupported"
            }
            "trackEpoch=$token capturePolicy=$capture bufferFrames=${track.bufferSizeInFrames} " +
                "sampleRate=${track.sampleRate} underruns=${track.underrunCount}"
        }.getOrNull()
        return if (details != null && isCurrent(track, token)) "$prefix $details" else "$prefix track=unavailable"
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val epoch = AudioTrackObserverEpoch()
    private val timing = AudioTrackTimingCapture(
        mainHandler,
        { lab.state.value.recording },
        { sample -> lab.trackTiming(sample, playbackSnapshot()) },
        { clock.elapsed().inWholeMilliseconds },
    )
    private var lastEvidence: String? = null
    private var lastPlaying = false

    init {
        lab.onCaptureStarted = {
            outputClock?.observe(null)
            mainHandler.post {
                lastEvidence = null
                lastPlaying = false
                timing.retire(epoch.nextSnapshot())
                sample()
            }
        }
    }

    /** Used only in memory by the route safety guard. Never exported without diagnostic opt-in. */
    var onRouteChanged: (() -> Unit)? = null

    private val routeObservers = CopyOnWriteArrayList<RouteObservation>()

    /** A manual test and an automatic drive can observe the same track independently. */
    fun observeRoutes(samples: NativeRouteSamples, changed: () -> Unit = {}): RouteObservation =
        RouteObservation(samples, changed).also(routeObservers::add)

    internal inner class RouteObservation(private val samples: NativeRouteSamples, private val changed: () -> Unit) {
        fun sample(source: String) {
            val token = epoch.nextSnapshot()
            observe(source, active, token)
        }

        fun observe(source: String, track: AudioTrack?, token: Long) {
            val recorded = samples.observe(
                source,
                token.takeIf { track != null },
                read = { NativeRoutePair.read(track) },
                isCurrent = { isCurrent(track, token) },
            )
            if (recorded) changed()
        }

        fun close() {
            routeObservers.remove(this)
            samples.seal()
        }
    }

    fun sampleRouteObservers(source: String) = routeObservers.forEach { it.sample(source) }

    /** Read only on the existing main-handler timing callback, and only during diagnostic opt-in. */
    var playbackSnapshot: () -> AudioTrackPlaybackSnapshot? = { null }

    /** Diagnostic only: raw sink aliases survive inventory gaps but never authorize playback. */
    fun currentRouteDiagnostic(): String = currentRouteDiagnostic(active, epoch.nextSnapshot())

    private fun currentRouteDiagnostic(track: AudioTrack?, token: Long): String {
        if (track == null) return "no-current-track"
        if (!isCurrent(track, token)) return "track-replaced-during-query"
        val evidence = runCatching { routeEvidence(track) }.getOrDefault("route-query-failed")
        return if (isCurrent(track, token)) evidence else "track-replaced-during-query"
    }

    private fun trackRouteField(track: AudioTrack?, token: Long): String =
        currentRouteDiagnostic(track, token).substringBefore(' ').removePrefix("playing-to=")

    /** Mapped sinks only; an unregistered path is never turned into an endpoint identity. */
    fun currentRouteIds(): Set<String>? = currentRouteObservation()?.path?.let { path ->
        if (path is AudioTrackPath.Endpoint) setOf(path.id) else emptySet()
    }

    /** A fresh, type-only observation authenticated by the existing current-track observer epoch. */
    fun currentRouteObservation(): AudioTrackObservation? = readPlayingRoutes { routes, token ->
        AudioTrackObservation(token, observedPath(routes))
    }

    /** Keep the local endpoint and native port number from the same actual-track read. */
    fun currentFocusOutput(): FocusOutput? = readPlayingRoutes { routes, _ ->
        routes.singleOrNull()?.let { device ->
            FocusOutput(device.id, (observedPath(routes) as? AudioTrackPath.Endpoint)?.id)
        }
    }

    /** AudioTimestamp and SystemAppClock.elapsed both use CLOCK_MONOTONIC. */
    fun headsetFrame(route: AudioTrackObservation): HeadsetFrameTime? {
        val track = active?.takeIf { isCurrent(it, route.observerEpoch) } ?: return null
        val frame = runCatching {
            val timestamp = AudioTimestamp()
            if (track.getTimestamp(timestamp)) {
                HeadsetFrameTime(
                    route.observerEpoch,
                    timestamp.framePosition,
                    track.sampleRate,
                    timestamp.nanoTime.nanoseconds,
                )
            } else {
                null
            }
        }.getOrNull()
        return frame?.takeIf { currentRouteObservation() == route && isCurrent(track, route.observerEpoch) }
    }

    private fun <T> readPlayingRoutes(read: (List<AudioDeviceInfo>, Long) -> T?): T? {
        val token = epoch.nextSnapshot()
        val track = active ?: return null
        val measured = runCatching {
            if (track.state != AudioTrack.STATE_INITIALIZED || track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                return@runCatching null
            }
            val routed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                track.routedDevices
            } else {
                listOfNotNull(track.routedDevice)
            }
            read(routed, token)
        }.getOrNull() ?: return null
        // Media3 may replace/release the output while the platform route query is in progress.
        // Even an identical endpoint cannot authenticate the successor's playing AudioTrack.
        return measured.takeIf { isCurrent(track, token) }
    }

    internal fun isCurrent(track: AudioTrack?, token: Long): Boolean = epoch.isCurrent(token) && active === track

    private fun observedPath(routes: List<AudioDeviceInfo>): AudioTrackPath = when {
        routes.isEmpty() -> AudioTrackPath.Unresolved

        routes.size > 1 -> AudioTrackPath.Multiple

        routes.single().type == AudioDeviceInfo.TYPE_REMOTE_SUBMIX -> AudioTrackPath.RemoteSubmix

        else -> {
            val route = routes.single()
            endpointRegistry.updateIdentityAccess(context.hasBluetoothIdentityAccess())
            val seen = endpointRegistry.observationOf(route)
            val matched = endpointRegistry.find(seen.platformId, seen.type, seen.productName, seen.identity)
            matched?.let { AudioTrackPath.Endpoint(it.id) }
                ?: endpointRegistry.retainedPlayingIdentity(seen)?.let(AudioTrackPath::RetainedEndpoint)
                ?: AudioTrackPath.Unresolved
        }
    }

    val driveFlush = DriveFlushProbe()

    fun diagnosticSink(sink: AudioSink, probe: DriveFlushProbe.Player): AudioSink =
        DiagnosticAudioSink(sink, lab.outputWrites, probe)

    fun providerForPlayer(probe: DriveFlushProbe.Player): AudioOutputProvider? {
        // Observe route identity in normal playback; diagnostics stay strictly opt-in.
        if (lab.state.value.recording) lab.trackLifecycle("player-create recording=true")
        val delegate = runCatching {
            AudioTrackAudioOutputProvider.Builder(
                context,
            ).setAudioTrackBufferSizeProvider(headsetTrials.bufferProvider).build()
        }
            .getOrElse {
                lab.trackLifecycle("provider-fallback")
                lab.trackObserverStatus("Provider initialization failed; default Media3 output retained")
                return null
            }
        lab.trackLifecycle("provider-installed")
        lab.trackObserverStatus("Installed for this player; awaiting Media3 AudioTrack creation")
        return object : ForwardingAudioOutputProvider(delegate) {
            override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
                // Media3 retains ownership of output creation and its errors.
                val output = super.getAudioOutput(config)
                probe.trackEpoch = null
                if (output !is AudioTrackAudioOutput) {
                    // A new non-track output invalidates any previous track measurement.
                    forget()
                    lab.trackLifecycle("provider-output-unobserved")
                    lab.trackObserverStatus("Media3 output is not an observable AudioTrack")
                    return output
                }
                val observed = runCatching { observe(output.audioTrack) }.getOrElse {
                    forget()
                    lab.trackLifecycle("audio-track-attach-failed")
                    lab.trackObserverStatus("Routing listener could not attach; audio remains Media3-owned")
                    return output
                }
                val channels = Integer.bitCount(config.channelMask)
                val frameBytes = if (channels > 0 && Util.isEncodingLinearPcm(config.encoding)) {
                    Util.getPcmFrameSize(config.encoding, channels)
                } else {
                    null
                }
                val format = AudioOutputWriteTrace.Format(config.encoding, config.sampleRate, frameBytes)
                return DiagnosticAudioOutput(
                    output,
                    lab.outputWrites,
                    observed.epoch,
                    format,
                    probe,
                    observed::observe,
                ) { source ->
                    routeObservers.forEach { it.observe(source, output.audioTrack, observed.epoch) }
                }
            }

            override fun release() {
                forget()
                if (lab.state.value.recording) lab.trackLifecycle("provider-released")
                super.release()
            }
        }
    }

    /** Called by PlaybackService on genuine Media3 playing-state transitions. */
    fun sample() = sample(routeCallback = false)

    private fun sample(routeCallback: Boolean) {
        val track = active ?: return
        val token = epoch.nextSnapshot()
        if (!lab.state.value.recording) return
        requestTiming(track, token)
        val result = runCatching { routeEvidence(track) }.getOrElse { "route-query-unavailable" }
        // A query can race with another track's release. Never publish it against the successor.
        if (!isCurrent(track, token)) return
        val playing = result == "playing-route-unknown" || result.startsWith("playing-to=")
        if (routeCallback) {
            lab.outputWrites.nativeRouteCallback(
                token,
                result.substringBefore(' ').removePrefix("playing-to="),
                changed = playing && lastPlaying && result != lastEvidence,
            )
        }
        if (playing && !lastPlaying) lab.trackLifecycle("audio-track-playing")
        lastPlaying = playing
        if (lastEvidence != result) {
            lastEvidence = result
            lab.actualTrackEvidence(result)
        }
    }

    /** Measure the current sink before the caller changes playback, then start the usual timing burst. */
    fun sampleBoundary(boundary: AudioTimingBoundary) {
        sampleRouteObservers(boundary.name)
        if (!lab.state.value.recording) return
        val playback = playbackSnapshot()
        val atNs = clock.elapsed().inWholeNanoseconds
        val token = epoch.nextSnapshot()
        val track = active
        lab.outputWrites.mark(boundary.name, token.takeIf { track != null }, atNs)
        val route = trackRouteField(track, token)
        val current = track?.takeIf { isCurrent(it, token) }
        val evidence = if (current != null) {
            val last = capturePosition(token)
            "trackEpoch=$token trackRoute=$route outputPositionUs=${last?.outputPositionUs ?: "null"} " +
                "outputPositionMonotonicNs=${last?.monotonicNs ?: "null"}"
        } else {
            val unavailable = if (track == null) "no-current-track" else "track-replaced-during-query"
            "trackEpoch=null trackRoute=$unavailable outputPositionUs=null outputPositionMonotonicNs=null"
        }
        lab.trackTimingBoundary(boundary, atNs, playback, evidence)
        if (current == null) return
        timing.retire(token)
        requestTiming(current, token)
    }

    private fun requestTiming(track: AudioTrack, token: Long) {
        timing.request(token, { isCurrent(track, token) }) { capturePosition(token) }
    }

    private fun capturePosition(token: Long): AudioTrackTimingSample? {
        val start = lab.outputWrites.active?.atNs ?: return null
        return latestOutputPosition()?.takeIf { it.observerEpoch == token && it.monotonicNs >= start }
    }

    private fun routeEvidence(track: AudioTrack): String = when {
        track.state == AudioTrack.STATE_UNINITIALIZED ->
            "released-or-uninitialized-no-route-measurement"

        track.playState == AudioTrack.PLAYSTATE_PAUSED -> "paused-no-route-measurement"

        track.playState == AudioTrack.PLAYSTATE_STOPPED -> "stopped-no-route-measurement"

        track.playState != AudioTrack.PLAYSTATE_PLAYING -> "playstate-unknown-no-route-measurement"

        else -> {
            val routes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                track.routedDevices
            } else {
                listOfNotNull(track.routedDevice)
            }
            if (routes.isEmpty()) "playing-route-unknown" else describe(routes)
        }
    }

    private fun describe(routes: List<AudioDeviceInfo>): String {
        val values = routes.map { device ->
            val role = AudioTrackRouteTypes.label(device.type)
            "${lab.deviceAlias(device.id)}:$role"
        }
        return "playing-to=${values.joinToString("+")} measured=AudioTrack"
    }

    private fun observe(track: AudioTrack): ObservedOutputClock {
        forget()
        val token = epoch.next()
        val observed = ObservedOutputClock(token, clock) {
            lab.outputWrites.active != null ||
                routeObservers.isNotEmpty()
        }
        outputClock = observed
        active = track
        val callback = AudioRouting.OnRoutingChangedListener {
            if (isCurrent(track, token)) {
                routeObservers.forEach { observer -> observer.observe("routing-callback", track, token) }
                if (lab.state.value.recording) {
                    lab.trackLifecycle("audio-track-route-changed")
                    sample(routeCallback = true)
                }
                onRouteChanged?.invoke()
            }
        }
        listener = callback
        track.addOnRoutingChangedListener(callback, mainHandler)
        sampleRouteObservers("track-attached")
        lab.trackLifecycle("audio-track-attached")
        lab.trackObserverStatus("AudioTrack attached; awaiting a playing route sample")
        sample()
        return observed
    }

    private fun forget() {
        val previous = active
        timing.retire(epoch.nextSnapshot())
        val callback = listener
        active = null
        outputClock = null
        listener = null
        epoch.next()
        lastEvidence = null
        lastPlaying = false
        if (previous != null && callback != null) {
            runCatching { previous.removeOnRoutingChangedListener(callback) }
        }
        if (previous != null) {
            sampleRouteObservers("track-retired")
            lab.trackLifecycle("audio-track-released-or-replaced")
            lab.trackObserverStatus("AudioTrack released or replaced; no current route measurement")
        }
    }
}
