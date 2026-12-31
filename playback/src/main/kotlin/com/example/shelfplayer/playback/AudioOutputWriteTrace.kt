package com.example.shelfplayer.playback

import androidx.media3.common.C
import com.example.shelfplayer.core.common.time.AppClock
import java.time.Instant
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

internal enum class PlaybackPositionWrite {
    RouteCheckpoint,
    SessionSeek,
    SessionQueue,
    QueueInstall,
    ResumeFreshness,
    DecoderRecovery,
    NotificationSkip,
    AutoRewind,
    SleepTimerRewind,
}

/** In-memory pre-roll and bounded post-roll. Playback never writes diagnostic files. */
internal class AudioOutputWriteTrace(private val clock: AppClock) {
    class Capture(val atNs: Long)

    enum class ClockStage { AudioOutput, Media3Sink }

    /** One sampler per audio boundary, called by its Media3 playback thread. */
    inner class ClockSampler(private val stage: ClockStage, private val epoch: Long? = null) {
        private var previousCapture: Capture? = null
        private var lastNs = 0L
        private var hadPosition = false

        fun sample(capture: Capture, positionUs: Long) {
            val atNs = nowNs()
            val position = positionUs.takeUnless { it == Long.MIN_VALUE || it == C.TIME_UNSET }
            val hasPosition = position != null
            if (capture === previousCapture && hasPosition == hadPosition && atNs - lastNs < CLOCK_INTERVAL_NS) {
                return
            }
            previousCapture = capture
            lastNs = atNs
            hadPosition = hasPosition
            clockSample(capture, epoch, atNs, stage, position)
        }
    }

    data class Format(val encoding: Int, val sampleRate: Int, val pcmFrameBytes: Int?)

    data class Write(
        val format: Format,
        val ptsUs: Long,
        val offsetBytes: Int,
        val acceptedBytes: Int,
        val completed: Boolean,
        val gapNs: Long?,
        val delegateNs: Long,
        val zeroWrites: Int,
    ) {
        fun fields(): String {
            val frames = format.pcmFrameBytes?.takeIf { acceptedBytes % it == 0 }?.let { acceptedBytes / it }
            val pts = ptsUs.takeUnless { it == C.TIME_UNSET || it == C.TIME_END_OF_SOURCE }?.toString() ?: "null"
            return "ptsUs=$pts offsetBytes=$offsetBytes acceptedBytes=$acceptedBytes " +
                "acceptedFrames=${frames?.toString() ?: "null"} complete=$completed " +
                "encoding=${format.encoding} sampleRate=${format.sampleRate} " +
                "pcmFrameBytes=${format.pcmFrameBytes?.toString() ?: "null"} " +
                "gapUs=${gapNs.micros()} delegateUs=${delegateNs.nanoseconds.inWholeMicroseconds} " +
                "outsideWriteUs=${gapNs?.minus(delegateNs).micros()} zeroWrites=$zeroWrites"
        }

        private fun Long?.micros(): String = this?.nanoseconds?.inWholeMicroseconds?.toString() ?: "null"
    }

    private inner class Row(
        val capture: Capture,
        val atNs: Long,
        val trackEpoch: Long?,
        val kind: String,
        val write: Write? = null,
        val fields: String = "",
    ) {
        // PLAY-002 — uptime stops during deep sleep. Anchor each observation to UTC as it arrives,
        // preserving the original monotonic sample time for write durations and clock comparisons.
        val at: Instant = clock.now().minusNanos(nowNs() - atNs)

        fun outsidePreRollOf(latest: Row): Boolean = latest.atNs - atNs > PRE_ROLL_NS ||
            latest.at.toEpochMilli() - at.toEpochMilli() > PRE_ROLL_MS

        fun line(): String {
            val details = write?.fields() ?: fields
            return "$at $kind monotonicNs=$atNs trackEpoch=${trackEpoch?.toString() ?: "null"} $details".trimEnd()
        }
    }

    private class Window(val marker: Row, val rows: MutableList<Row>) {
        private val end = marker.at.plusNanos(POST_ROLL_NS)
        fun includes(row: Row): Boolean = row.capture === marker.capture &&
            row.atNs <= marker.atNs + POST_ROLL_NS && row.at <= end
    }

    @Volatile
    var active: Capture? = null
        private set

    private val rolling = ArrayDeque<Row>()
    private val windows = ArrayDeque<Window>()
    private val retainedEvents = ArrayDeque<Row>()

    @Synchronized
    fun start() {
        rolling.clear()
        active = Capture(nowNs())
    }

    @Synchronized
    fun stop() {
        active = null
        rolling.clear()
    }

    @Synchronized
    fun clear(keepRecording: Boolean) {
        stop()
        windows.clear()
        retainedEvents.clear()
        if (keepRecording) start()
    }

    @Synchronized
    fun write(capture: Capture, epoch: Long, returnedAt: Long, write: Write) {
        if (active !== capture) return
        add(Row(capture, returnedAt, epoch, "audio-write", write))
    }

    @Synchronized
    fun outputEvent(capture: Capture, epoch: Long?, kind: String) {
        if (active !== capture) return
        add(Row(capture, nowNs(), epoch, kind))
    }

    /** Keep sparse reset evidence even if a route marker never opens a write window. */
    fun startupEvent(event: String, epoch: Long? = null, details: () -> String = { "" }) {
        val capture = active ?: return
        val row = Row(capture, nowNs(), epoch, "audio-startup", fields = "event=$event ${details()}")
        keepEvent(row)
    }

    @Synchronized
    private fun keepEvent(row: Row) {
        if (active !== row.capture) return
        if (retainedEvents.size == MAX_RETAINED_EVENTS) retainedEvents.removeFirst()
        retainedEvents.addLast(row)
    }

    @Synchronized
    fun underrun(
        bufferSize: Int,
        bufferSizeMs: Long,
        elapsedSinceLastFeedMs: Long,
        eventElapsedRealtimeMs: Long,
        bookPositionMs: Long,
        sourceBufferedMs: Long,
    ) {
        val capture = active ?: return
        val duration = bufferSizeMs.takeUnless { it == C.TIME_UNSET }?.toString() ?: "null"
        // Analytics delivery can follow track replacement. The surrounding writes carry the actual track epochs.
        val row = Row(
            capture,
            nowNs(),
            null,
            "audio-underrun",
            fields = "bufferBytes=$bufferSize bufferMs=$duration elapsedSinceLastFeedMs=$elapsedSinceLastFeedMs " +
                "eventElapsedRealtimeMs=$eventElapsedRealtimeMs bookPositionMs=$bookPositionMs " +
                "sourceBufferedMs=$sourceBufferedMs",
        )
        keepEvent(row)
        retainWindow(row)
    }

    @Synchronized
    private fun clockSample(capture: Capture, epoch: Long?, atNs: Long, stage: ClockStage, positionUs: Long?) {
        if (active !== capture) return
        val position = positionUs?.toString() ?: "null"
        add(Row(capture, atNs, epoch, "audio-clock", fields = "stage=$stage positionUs=$position"))
    }

    fun positionWrite(stage: PlaybackPositionWrite, targetMs: Long) {
        val capture = active ?: return
        positionWrite(capture, stage, targetMs)
    }

    @Synchronized
    private fun positionWrite(capture: Capture, stage: PlaybackPositionWrite, targetMs: Long) {
        if (active !== capture) return
        val target = targetMs.takeUnless { it == C.TIME_UNSET }?.toString() ?: "null"
        val atNs = nowNs()
        val fields = "stage=$stage targetMs=$target"
        add(Row(capture, atNs, null, "position-action", fields = fields))
        keepEvent(Row(capture, atNs, null, "audio-startup", fields = "event=position-action $fields"))
    }

    @Synchronized
    fun nativeRouteCallback(epoch: Long, measuredRoute: String, changed: Boolean) {
        val capture = active ?: return
        val atNs = nowNs()
        add(Row(capture, atNs, epoch, "audio-output-route-callback", fields = "trackRoute=$measuredRoute"))
        if (changed) mark("NativeRouteChange", epoch, atNs)
    }

    @Synchronized
    fun mark(trigger: String, epoch: Long?, atNs: Long = nowNs(), capture: Capture? = active) {
        if (capture == null || active !== capture) return
        retainWindow(Row(capture, atNs, epoch, "audio-write-boundary", fields = "trigger=$trigger"))
    }

    private fun retainWindow(marker: Row) {
        add(marker)
        if (windows.lastOrNull()?.includes(marker) == true) return
        if (windows.size == MAX_WINDOWS) windows.removeFirst()
        windows.addLast(Window(marker, rolling.toMutableList()))
    }

    private fun add(row: Row) {
        while (rolling.isNotEmpty() && (rolling.size >= MAX_PRE_ROWS || rolling.first().outsidePreRollOf(row))) {
            rolling.removeFirst()
        }
        rolling.addLast(row)
        windows.lastOrNull()?.let { window ->
            if (window.includes(row) && window.rows.size < MAX_WINDOW_ROWS) window.rows.add(row)
        }
    }

    fun entries(): List<String> {
        val cutoff = clock.now().minusSeconds(24.hours.inWholeSeconds)
        return snapshot().distinct()
            .filter { it.at >= cutoff }
            .map(Row::line)
    }

    /** Copy references under the audio-thread lock, then format evidence outside it. */
    fun pauseEvidence(): List<String> {
        val cutoff = nowNs() - PRE_ROLL_NS
        val earliest = clock.now().minusNanos(PRE_ROLL_NS)
        val recent = synchronized(this) { rolling.filter { it.atNs >= cutoff && it.at >= earliest } }
        return (
            recent.filter { it.write == null }.takeLast(MAX_PAUSE_CLOCK_ROWS) +
                recent.filter { it.write != null }.takeLast(MAX_PAUSE_WRITE_ROWS)
            )
            .sortedBy { it.atNs }.map(Row::line)
    }

    @Synchronized
    private fun snapshot(): List<Row> = windows.flatMap(Window::rows) + retainedEvents

    fun nowNs(): Long = clock.elapsed().inWholeNanoseconds

    private companion object {
        const val MAX_PAUSE_CLOCK_ROWS = 120
        const val MAX_PAUSE_WRITE_ROWS = 4
        val CLOCK_INTERVAL_NS = 100.milliseconds.inWholeNanoseconds
        val PRE_ROLL_NS = 6.seconds.inWholeNanoseconds
        val PRE_ROLL_MS = PRE_ROLL_NS.nanoseconds.inWholeMilliseconds
        val POST_ROLL_NS = 2.seconds.inWholeNanoseconds
        const val MAX_PRE_ROWS = 768
        const val MAX_WINDOW_ROWS = 1_024
        const val MAX_WINDOWS = 6
        const val MAX_RETAINED_EVENTS = 512
    }
}
