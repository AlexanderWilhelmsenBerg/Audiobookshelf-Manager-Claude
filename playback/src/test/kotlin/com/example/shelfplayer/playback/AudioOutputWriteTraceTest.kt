package com.example.shelfplayer.playback

import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioOutput
import com.example.shelfplayer.core.testing.TestAppClock
import org.junit.Test
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@androidx.annotation.OptIn(UnstableApi::class)
class AudioOutputWriteTraceTest {
    @Test
    fun `sleep during recording keeps each event in its own UTC window`() {
        val clock = TestAppClock()
        val trace = AudioOutputWriteTrace(clock)
        val output = output(trace, pcm, ::consume)
        trace.start()
        val before = clock.now()
        trace.startupEvent("transport")
        output.write(ByteBuffer.allocateDirect(4), 1, 10)
        clock.setWallClock(before.plusSeconds(56_256))
        clock.advanceBy(100.milliseconds)
        val after = clock.now()
        output.write(ByteBuffer.allocateDirect(4), 1, 20)
        trace.underrun(44_100, 500, 843, 123, 456, 789)
        clock.advanceBy(1.seconds)
        trace.stop()

        val rows = trace.entries()
        assertTrue(rows.single { " audio-startup " in it }.startsWith("$before "))
        assertTrue(rows.single { " audio-underrun " in it }.startsWith("$after "))
        assertTrue(rows.single { "ptsUs=20 " in it }.startsWith("$after "))
        assertTrue(rows.none { "ptsUs=10 " in it })
        clock.setWallClock(before.plusSeconds(86_401))
        assertTrue(trace.entries().none { " audio-startup " in it })
        assertTrue(trace.entries().any { " audio-underrun " in it })
    }

    @Test
    fun `startup capture includes every reset with a caller and survives stop without a route marker`() {
        val clock = TestAppClock()
        val trace = AudioOutputWriteTrace(clock)
        val output = output(trace, pcm, ::consume)
        output.flush()
        trace.start()

        repeat(14) {
            trace.startupEvent("load-started") { "task=$it" }
            output.flush()
            clock.advanceBy(200.milliseconds)
        }
        trace.stop()
        output.release()

        val rows = trace.entries()
        assertEquals(14, rows.count { "event=load-started" in it })
        val flushes = rows.filter { "event=output-flush" in it }
        assertEquals(14, flushes.size)
        assertTrue(flushes.all { "trackEpoch=7" in it && "DiagnosticAudioOutput.flush" in it })
        assertTrue(rows.none { "event=output-release" in it })
        trace.clear(keepRecording = false)
        assertTrue(trace.entries().isEmpty())
    }

    @Test
    fun `partial writes preserve the result and count only accepted frames`() {
        val clock = TestAppClock()
        val trace = AudioOutputWriteTrace(clock)
        val output = output(trace, pcm) { buffer ->
            buffer.position(buffer.position() + 4)
            !buffer.hasRemaining()
        }
        val buffer = ByteBuffer.allocateDirect(8)
        trace.start()

        assertFalse(output.write(buffer, 1, 100))
        clock.advanceBy(1.seconds)
        assertTrue(output.write(buffer, 1, 100))
        output.flush()
        trace.mark("RouteSafetyPause", 7)
        output.release()

        val rows = trace.entries()
        val writes = rows.filter { " audio-write " in it }
        assertEquals(2, writes.size)
        assertTrue(writes[0].contains("ptsUs=100 offsetBytes=0 acceptedBytes=4 acceptedFrames=1 complete=false"))
        assertTrue(writes[1].contains("ptsUs=100 offsetBytes=4 acceptedBytes=4 acceptedFrames=1 complete=true"))
        assertTrue(rows.any { " audio-output-flush " in it && "trackEpoch=7" in it })
        assertTrue(rows.any { " audio-output-release " in it && "trackEpoch=7" in it })
    }

    @Test
    fun `retains only a bounded interval around a boundary and distinguishes encoded bytes`() {
        val clock = TestAppClock()
        val trace = AudioOutputWriteTrace(clock)
        val output = output(trace, AudioOutputWriteTrace.Format(C.ENCODING_AC3, 48_000, null), ::consume)
        trace.start()
        output.write(ByteBuffer.allocateDirect(4), 3, 10)
        clock.advanceBy(5.seconds)
        output.write(ByteBuffer.allocateDirect(4), 3, 20)
        clock.advanceBy(2.seconds)
        trace.mark("RouteSafetyPause", 7)
        clock.advanceBy(1.seconds)
        output.write(ByteBuffer.allocateDirect(4), 3, 30)
        clock.advanceBy(3.seconds)
        output.write(ByteBuffer.allocateDirect(4), 3, 40)
        trace.stop()

        val writes = trace.entries().filter { " audio-write " in it }
        assertEquals(2, writes.size)
        assertTrue(writes[0].contains("ptsUs=20 offsetBytes=0 acceptedBytes=4 acceptedFrames=null"))
        assertTrue(writes[1].contains("ptsUs=30"))
    }

    @Test
    fun `disabled capture and writes in flight during clear leave no stale evidence`() {
        val trace = AudioOutputWriteTrace(TestAppClock())
        output(trace, pcm, ::consume).write(ByteBuffer.allocateDirect(4), 1, 10)
        trace.start()
        val old = output(trace, pcm) { buffer ->
            trace.clear(keepRecording = true)
            consume(buffer)
        }
        assertTrue(old.write(ByteBuffer.allocateDirect(4), 1, 20))
        val current = output(trace, pcm, ::consume)
        current.write(ByteBuffer.allocateDirect(4), 1, 30)
        trace.mark("Skipping", null)
        val writes = trace.entries().filter { " audio-write " in it }
        assertEquals(1, writes.size)
        assertTrue(writes.single().contains("ptsUs=30"))
        trace.clear(keepRecording = false)
        assertTrue(trace.entries().isEmpty())
    }

    @Test
    fun `position events are opt-in and clocks are sampled on the same timeline`() {
        val clock = TestAppClock()
        val trace = AudioOutputWriteTrace(clock)
        val output = trace.ClockSampler(AudioOutputWriteTrace.ClockStage.AudioOutput, 7)
        val sink = trace.ClockSampler(AudioOutputWriteTrace.ClockStage.Media3Sink)
        trace.positionWrite(PlaybackPositionWrite.SessionSeek, 10)
        trace.start()
        val capture = requireNotNull(trace.active)
        output.sample(capture, 100_000)
        sink.sample(capture, 3_500_000)
        clock.advanceBy(50.milliseconds)
        output.sample(capture, 150_000)
        trace.positionWrite(PlaybackPositionWrite.RouteCheckpoint, 3_400)
        clock.advanceBy(50.milliseconds)
        sink.sample(capture, Long.MIN_VALUE)
        trace.mark("ProjectionDeparture", 7)
        output.sample(capture, 200_000)
        trace.stop()

        val events = trace.entries().filter { " audio-clock " in it || " position-action " in it }
        assertEquals(
            listOf(
                "trackEpoch=7 stage=AudioOutput positionUs=100000",
                "trackEpoch=null stage=Media3Sink positionUs=3500000",
                "trackEpoch=null stage=RouteCheckpoint targetMs=3400",
                "trackEpoch=null stage=Media3Sink positionUs=null",
                "trackEpoch=7 stage=AudioOutput positionUs=200000",
            ),
            events.map { it.substring(it.indexOf("trackEpoch=")) },
        )
        trace.clear(keepRecording = true)
        output.sample(capture, 900_000)
        output.sample(requireNotNull(trace.active), 200_000)
        trace.mark("Skipping", 7)
        assertTrue(trace.entries().any { "positionUs=200000" in it })
        assertTrue(trace.entries().none { "positionUs=900000" in it })
    }

    @Test
    fun `write gap separates time in the delegate and between calls including retries`() {
        val clock = TestAppClock()
        val trace = AudioOutputWriteTrace(clock)
        var accept = true
        val output = output(trace, pcm) { buffer ->
            clock.advanceBy(5.milliseconds)
            accept && consume(buffer)
        }
        trace.start()
        output.write(ByteBuffer.allocateDirect(4), 1, 10)
        accept = false
        clock.advanceBy(200.milliseconds)
        val next = ByteBuffer.allocateDirect(4)
        repeat(2) { output.write(next, 1, 20) }
        clock.advanceBy(300.milliseconds)
        accept = true
        output.write(next, 1, 20)
        trace.mark("ProjectionDeparture", 7)

        val row = trace.entries().last { " audio-write " in it }
        assertTrue("gapUs=515000 delegateUs=15000 outsideWriteUs=500000 zeroWrites=2" in row, row)
    }

    @Test
    fun `current player underrun captures writes before and after the callback`() {
        val clock = TestAppClock()
        val trace = AudioOutputWriteTrace(clock)
        val output = output(trace, pcm, ::consume)
        val listener = StartupTraceListener(trace) { true }
        val retired = StartupTraceListener(trace) { false }
        val event = AnalyticsListener.EventTime(2_500, Timeline.EMPTY, 0, null, 0, Timeline.EMPTY, 0, null, 123, 90_000)
        listener.onAudioUnderrun(event, 12, 500, 800)
        trace.start()
        output.write(ByteBuffer.allocateDirect(4), 1, 10)
        clock.advanceBy(1.seconds)
        retired.onAudioUnderrun(event, 34, 500, 900)
        assertFalse(trace.entries().any { " audio-underrun " in it || " audio-write " in it })
        listener.onAudioUnderrun(event, 96_000, 500, 800)
        clock.advanceBy(1.seconds)
        output.write(ByteBuffer.allocateDirect(4), 1, 20)
        clock.advanceBy(2.seconds)
        output.write(ByteBuffer.allocateDirect(4), 1, 30)
        trace.stop()

        val rows = trace.entries()
        val underrun = rows.single { " audio-underrun " in it }
        assertTrue("bufferBytes=96000 bufferMs=500 elapsedSinceLastFeedMs=800" in underrun, underrun)
        assertTrue("eventElapsedRealtimeMs=2500 bookPositionMs=123 sourceBufferedMs=90000" in underrun, underrun)
        assertEquals(2, rows.count { " audio-write " in it })
        assertTrue(rows.none { "ptsUs=30 " in it })
    }

    @Test
    fun `write timing does not bridge a flush or a new capture`() {
        val clock = TestAppClock()
        val trace = AudioOutputWriteTrace(clock)
        val output = output(trace, pcm) { buffer ->
            clock.advanceBy(5.milliseconds)
            consume(buffer)
        }
        trace.start()
        output.write(ByteBuffer.allocateDirect(4), 1, 10)
        output.flush()
        clock.advanceBy(500.milliseconds)
        output.write(ByteBuffer.allocateDirect(4), 1, 20)
        trace.mark("RouteSafetyPause", 7)

        val afterFlush = trace.entries().last { " audio-write " in it }
        assertTrue("gapUs=null delegateUs=5000 outsideWriteUs=null zeroWrites=0" in afterFlush, afterFlush)
        trace.clear(keepRecording = true)
        clock.advanceBy(500.milliseconds)
        output.write(ByteBuffer.allocateDirect(4), 1, 30)
        trace.mark("RouteSafetyPause", 7)

        val afterRestart = trace.entries().single { " audio-write " in it }
        assertTrue("gapUs=null delegateUs=5000 outsideWriteUs=null zeroWrites=0" in afterRestart, afterRestart)
    }

    @Test
    fun `native preference observations bracket exactly one Media3 delegate write`() {
        val calls = mutableListOf<String>()
        val type = AudioOutput::class.java
        val delegate = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, _ ->
            calls.add(method.name)
            null
        } as AudioOutput
        val output =
            DiagnosticAudioOutput(
                delegate,
                AudioOutputWriteTrace(TestAppClock()),
                7,
                pcm,
                DriveFlushProbe().Player(),
                samplePreference = calls::add,
            )
        output.setPreferredDevice(null)
        assertEquals(listOf("before-preference-write", "setPreferredDevice", "after-preference-write"), calls)
    }

    @Test
    fun `each normal position request is forwarded once and flush and release discard the observation`() {
        val clock = TestAppClock()
        val observed = ObservedOutputClock(7, clock) { true }
        val calls = mutableListOf<String>()
        val type = AudioOutput::class.java
        val delegate = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, _ ->
            calls += method.name
            if (method.name == "getPositionUs") 12_345L else null
        } as AudioOutput
        val output =
            DiagnosticAudioOutput(
                delegate,
                AudioOutputWriteTrace(clock),
                7,
                pcm,
                DriveFlushProbe().Player(),
                observed::observe,
            ) {
            }
        assertEquals(12_345L, output.positionUs)
        assertEquals(12_345L, observed.latest?.outputPositionUs)
        output.flush()
        assertEquals(null, observed.latest)
        assertEquals(12_345L, output.positionUs)
        output.release()
        assertEquals(null, observed.latest)
        assertEquals(listOf("getPositionUs", "flush", "getPositionUs", "release"), calls)
    }

    private fun output(
        trace: AudioOutputWriteTrace,
        format: AudioOutputWriteTrace.Format,
        write: (ByteBuffer) -> Boolean,
    ): DiagnosticAudioOutput {
        val type = AudioOutput::class.java
        val delegate = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
            when (method.name) {
                "write" -> write(requireNotNull(args)[0] as ByteBuffer)
                "flush", "release" -> null
                else -> error("Unexpected AudioOutput call: ${method.name}")
            }
        } as AudioOutput
        return DiagnosticAudioOutput(delegate, trace, 7, format, DriveFlushProbe().Player()) {}
    }

    private fun consume(buffer: ByteBuffer): Boolean {
        buffer.position(buffer.limit())
        return true
    }

    private val pcm = AudioOutputWriteTrace.Format(C.ENCODING_PCM_16BIT, 48_000, 4)
}
