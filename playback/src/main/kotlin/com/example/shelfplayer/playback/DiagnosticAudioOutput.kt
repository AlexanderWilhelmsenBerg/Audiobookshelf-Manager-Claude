package com.example.shelfplayer.playback

import android.media.AudioDeviceInfo
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import java.nio.ByteBuffer

/** Media3's output still owns every buffer, return value and playback effect. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class DiagnosticAudioOutput(
    delegate: AudioOutput,
    private val trace: AudioOutputWriteTrace,
    private val epoch: Long,
    private val format: AudioOutputWriteTrace.Format,
    private val playerProbe: DriveFlushProbe.Player,
    private val observeClock: (Long?) -> Unit = {},
    private val samplePreference: (String) -> Unit,
) : ForwardingAudioOutput(delegate) {
    private var blockedCapture: AudioOutputWriteTrace.Capture? = null
    private var timingCapture: AudioOutputWriteTrace.Capture? = null
    private var lastAcceptedNs: Long? = null
    private var delegateNs = 0L
    private var zeroWrites = 0
    private val position = trace.ClockSampler(AudioOutputWriteTrace.ClockStage.AudioOutput, epoch)

    init {
        playerProbe.trackEpoch = epoch
        trace.startupEvent("output-open", epoch) { "encoding=${format.encoding} sampleRate=${format.sampleRate}" }
        event("audio-output-open")
    }

    override fun setPreferredDevice(device: AudioDeviceInfo?) {
        samplePreference("before-preference-write")
        super.setPreferredDevice(device)
        samplePreference("after-preference-write")
    }

    override fun getPositionUs(): Long {
        val capture = trace.active
        val positionUs = super.getPositionUs()
        observeClock(positionUs)
        capture?.let { position.sample(it, positionUs) }
        return positionUs
    }

    override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
        val capture = trace.active
        val drive = playerProbe.recording
        if (capture == null && drive == null) return super.write(buffer, encodedAccessUnitCount, presentationTimeUs)
        val offset = buffer.position()
        val enteredAt = if (capture == null) 0L else trace.nowNs()
        val completed = super.write(buffer, encodedAccessUnitCount, presentationTimeUs)
        val returnedAt = if (capture == null) 0L else trace.nowNs()
        val accepted = buffer.position() - offset
        drive?.accepted(playerProbe, epoch, format, buffer, offset, accepted)
        if (capture != null) {
            if (timingCapture !== capture) resetTiming(capture)
            delegateNs += returnedAt - enteredAt
            if (accepted == 0) zeroWrites++
            // Keep timing every retry without letting zero-byte writes crowd out evidence of progress.
            if (accepted > 0 || blockedCapture !== capture) {
                trace.write(
                    capture,
                    epoch,
                    returnedAt,
                    AudioOutputWriteTrace.Write(
                        format,
                        presentationTimeUs,
                        offset,
                        accepted,
                        completed,
                        lastAcceptedNs?.let { returnedAt - it },
                        delegateNs,
                        zeroWrites,
                    ),
                )
                blockedCapture = capture.takeIf { accepted == 0 }
            }
            if (accepted > 0) {
                lastAcceptedNs = returnedAt
                delegateNs = 0
                zeroWrites = 0
            }
        }
        return completed
    }

    private fun resetTiming(capture: AudioOutputWriteTrace.Capture?) {
        timingCapture = capture
        lastAcceptedNs = null
        delegateNs = 0
        zeroWrites = 0
    }

    override fun flush() {
        trace.startupEvent("output-flush", epoch, ::audioResetCallers)
        observeClock(null)
        val capture = trace.active
        super.flush()
        blockedCapture = null
        resetTiming(null)
        capture?.let { trace.outputEvent(it, epoch, "audio-output-flush") }
    }

    override fun release() {
        trace.startupEvent("output-release", epoch, ::audioResetCallers)
        observeClock(null)
        val capture = trace.active
        super.release()
        capture?.let { trace.outputEvent(it, epoch, "audio-output-release") }
    }

    private fun event(kind: String) {
        trace.active?.let { trace.outputEvent(it, epoch, kind) }
    }
}
