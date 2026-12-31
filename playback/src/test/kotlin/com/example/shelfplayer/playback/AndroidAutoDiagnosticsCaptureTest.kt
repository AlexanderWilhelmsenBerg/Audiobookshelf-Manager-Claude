package com.example.shelfplayer.playback

import android.content.Context
import com.example.shelfplayer.core.common.log.EventLog
import com.example.shelfplayer.core.common.log.LogLevel
import com.example.shelfplayer.core.testing.TestAppClock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [AudioRouteLabRecorderTest.AtomicFileRenameShadow::class])
class AndroidAutoDiagnosticsCaptureTest {
    @Test
    fun `existing attempt details stay available without obsolete failure counts entering the export index`() {
        val at = Instant.parse("2026-11-19T10:00:00Z")
        val legacy = AndroidAutoCaptureAttempt(1, at, 0.seconds, "projection", true, "headset")
        legacy.interrupted(at, 0.seconds, "audioFocusLoss")
        legacy.end(at.plusSeconds(1), 1.seconds, "projection-disconnect")
        val oldRow = legacy.snapshot(1.seconds).apply {
            remove("recoveryStatsVersion")
            put("nativeRouteSamples", JSONArray().put(JSONObject().put("headFrames", 42)))
        }

        val report = JSONObject(AndroidAutoCaptureReport.format("build test", 34, at, listOf(oldRow)))
        val retained = report.getJSONArray("attempts").getJSONObject(0)
        assertEquals(42, retained.getJSONArray("nativeRouteSamples").getJSONObject(0).getInt("headFrames"))
        assertFalse(retained.has("media3OutputClockSamples"))
        assertEquals(1, report.getInt("legacyAttemptsExcludedFromRecoveryStats"))
        assertEquals(0, report.getJSONArray("failedHeadsetReconnects").length())
        assertFalse(report.getJSONArray("attempts").getJSONObject(0).has("audioSinkFlushes"))
        assertEquals(1, report.getJSONArray("attempts").getJSONObject(0).getJSONArray("headsetReconnects").length())
    }

    @Test
    fun `service counts AudioTrack recovery through an explicit headphone selection`() = runTest {
        PlaybackServiceCommandContinuityFixture(this, seedActualPlayback = true).use { player ->
            player.installServiceContinuityCallbacks()
            player.startHealthyHeadsetWithoutCar()
            val clock = player.service.clock as TestAppClock
            val recorder = AndroidAutoDiagnosticsCapture(
                RuntimeEnvironment.getApplication(),
                clock,
                EventLog(clock),
                backgroundScope,
                StandardTestDispatcher(testScheduler),
                player.service.audioTrackRouteMonitor,
            )
            player.service.androidAutoDiagnostics = recorder
            recorder.setEnabled(true)
            recorder.confirmed("projection", true, null)
            val manual = player.service.audioTrackRouteMonitor.observeRoutes(NativeRouteSamples())
            manual.sample("manual-only")
            manual.close()
            player.service.audioTrackRouteMonitor.sampleBoundary(AudioTimingBoundary.RouteSafetyPause)
            player.service.audioOutputs.outputIntentOwner.select(
                player.endpointId,
                OutputIntentOwner.Destination.Output,
            )
            player.observeAudibleServiceRoute()
            recorder.interrupted("routeSafety")
            clock.advanceBy(700.milliseconds)
            player.observeAudibleServiceRoute()

            val report = JSONObject(recorder.report("build test"))
            val stats = report.getJSONObject("headsetRecoveryMs").getJSONObject("automatic")
            assertEquals(1, stats.getInt("count"))
            assertEquals(700, stats.getInt("minMs"))
            val drive = report.getJSONArray("attempts").getJSONObject(0)
            assertTrue(drive.has("media3OutputClockSamples"))
            val events = drive.getJSONArray("events")
            val output = (0 until events.length()).map(events::getJSONObject)
                .single { it.getString("event") == "headset-output-test" }
            assertTrue(output.getString("details").contains("phase=start case=Normal targetPcmMs=500"))
            assertEquals(0, drive.getJSONArray("audioSinkFlushes").length())
            val samples = drive.getJSONArray("nativeRouteSamples")
            val sources = List(samples.length()) { samples.getJSONObject(it).getString("source") }
            assertTrue("drive-start" in sources)
            assertTrue("RouteSafetyPause" in sources)
            assertFalse("manual-only" in sources)
            assertFalse(player.service.audioRouteLab.state.value.recording)
        }
    }

    @Test
    fun `disabled capture remembers only confirmed connections and never samples the headset`() = runTest {
        val f = Fixture(this)
        PlaybackServiceCommandContinuityFixture(this, seedActualPlayback = true).use { player ->
            f.attachToPlayingHeadset(player)
            f.capture.setEnabled(false)
            player.service.recordConnection("car-bluetooth", confirmed = false)
            f.capture.setEnabled(true)
            assertNull(f.capture.state.value.recordingAttempt, "a hint alone cannot establish a connection")
            f.capture.setEnabled(false)
            player.service.recordConnection("media-session", confirmed = true)
            assertNull(f.capture.state.value.recordingAttempt)
            f.capture.setEnabled(true)
            assertEquals(0, f.routeReads)

            val attempts = f.report().getJSONArray("attempts")
            assertEquals(1, attempts.length())
            val drive = attempts.getJSONObject(0)
            assertEquals("enabled-during-connection", drive.getString("startEvidence"))
            assertTrue(drive.isNull("headsetPresentAtConnect"))
            assertFalse(drive.getBoolean("headsetPlayingAtStart"))
        }
    }

    @Test
    fun `confirmation resamples the heard headset while a duplicate Bluetooth hint has no effect`() = runTest {
        val f = Fixture(this)
        f.capture.setEnabled(true)
        PlaybackServiceCommandContinuityFixture(this, seedActualPlayback = true).use { player ->
            f.attachToPlayingHeadset(player)
            val position = player.player.currentPosition
            val transitions = player.rawPlayTransitions
            val plays = player.rawPlayCalls
            val preferences = player.headsetPreferenceRequests

            player.service.recordConnection("car-bluetooth", confirmed = false)
            assertEquals(2, f.routeReads, "one measurement requires two matching route observations")
            player.service.recordConnection("car-bluetooth", confirmed = false)
            assertEquals(2, f.routeReads)
            player.service.recordConnection("media-session", confirmed = true)
            assertEquals(4, f.routeReads)

            val attempts = f.report().getJSONArray("attempts")
            assertEquals(1, attempts.length())
            val drive = attempts.getJSONObject(0)
            assertTrue(drive.getBoolean("headsetPlayingAtStart"))
            assertTrue(drive.getBoolean("headsetPresentAtConfirmation"))
            assertEquals(plays, player.rawPlayCalls)
            assertEquals(transitions, player.rawPlayTransitions)
            assertEquals(preferences, player.headsetPreferenceRequests)
            assertEquals(position, player.player.currentPosition)
        }
    }

    @Test
    fun `projection confirms an empty inventory after a hint with unknown headset presence`() = runTest {
        val f = Fixture(this)
        f.capture.setEnabled(true)
        PlaybackServiceCommandContinuityFixture(this).use { player ->
            player.service.androidAutoDiagnostics = f.capture
            player.service.recordConnection("car-bluetooth", confirmed = false)
            player.service.audioOutputs.localOutputs.refresh()
            val projection = AndroidAutoProjectionMonitor.State.Projection
            player.service.playbackCall(
                "onCarProjectionUpdate",
                AndroidAutoProjectionMonitor.Update::class.java,
                AndroidAutoProjectionMonitor.Update(null, projection),
            )
            player.service.playbackCall(
                "onCarProjectionUpdate",
                AndroidAutoProjectionMonitor.Update::class.java,
                AndroidAutoProjectionMonitor.Update(projection, AndroidAutoProjectionMonitor.State.NotConnected),
            )

            assertNull(f.capture.state.value.recordingAttempt)
            val drive = f.report().getJSONArray("attempts").getJSONObject(0)
            assertTrue(drive.isNull("headsetPresentAtFirstSignal"))
            assertFalse(drive.getBoolean("headsetPresentAtConfirmation"))
            assertEquals("projection-disconnect", drive.getString("endReason"))
            assertEquals(0, player.rawPlayCalls)
        }
    }

    // Exercise just the diagnostic hook so normal controller and projection route reads cannot mask extra sampling.
    private fun PlaybackService.recordConnection(evidence: String, confirmed: Boolean) {
        PlaybackService::class.java
            .getDeclaredMethod("recordAutoConnection", String::class.java, Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }
            .invoke(this, evidence, confirmed)
    }

    @Test
    fun `only records from the first car signal to the end of the same connection`() = runTest {
        val f = Fixture(this)
        f.capture.setEnabled(true)
        f.key(1)
        f.capture.carBluetoothLink(true, "endpoint-secret")
        f.capture.confirmed("media-session", true, "endpoint-secret")
        f.capture.confirmed("projection", true, "endpoint-secret")
        f.key(127)
        f.capture.disconnected("projection-disconnect")
        f.key(2)

        val report = f.report()
        val attempts = report.getJSONArray("attempts")
        assertEquals(1, attempts.length())
        val attempt = attempts.getJSONObject(0)
        assertEquals(1L, attempt.getLong("attempt"))
        assertTrue(attempt.getBoolean("headsetPresentAtConnect"))
        assertEquals("projection-disconnect", attempt.getString("endReason"))
        val events = attempt.getJSONArray("events").toString()
        assertTrue(events.contains("keyCode=127 caller=BluetoothService"))
        assertFalse(events.contains("keyCode=1 "))
        assertFalse(events.contains("keyCode=2 "))
        assertFalse(report.toString().contains("secret"))
    }

    @Test
    fun `report indexes failed automatic reconnects and separates recovery times after Play`() = runTest {
        val f = Fixture(this)
        f.capture.setEnabled(true)
        f.capture.confirmed("projection", true, "held-headset")
        f.capture.interrupted("audioFocusLoss")
        f.clock.advanceBy(500.milliseconds)
        f.capture.verifiedHeadset("different-headset")
        f.clock.advanceBy(250.milliseconds)
        f.capture.verifiedHeadset("held-headset")
        f.capture.interrupted("routeSafety")
        f.clock.advanceBy(3.seconds)
        f.capture.transport(play = true)
        f.clock.advanceBy(200.milliseconds)
        f.capture.verifiedHeadset("held-headset")
        f.capture.interrupted("routeSafety")
        f.capture.transport(play = false)
        f.capture.disconnected("projection-disconnect")
        f.capture.confirmed("media-session", false, null)
        f.capture.disconnected("final-car-disconnect")

        val report = f.report()
        assertFalse(report.getJSONArray("attemptIndex").getJSONObject(1).getBoolean("headsetPresentAtConnect"))
        val failures = report.getJSONArray("failedHeadsetReconnects")
        assertEquals(1, failures.length())
        assertEquals(2, failures.getJSONObject(0).getInt("reconnect"))
        val stats = report.getJSONObject("headsetRecoveryMs")
        val automatic = stats.getJSONObject("automatic")
        assertEquals(750, automatic.getInt("minMs"))
        assertEquals(750, automatic.getInt("maxMs"))
        assertEquals(750.0, automatic.getDouble("avgMs"))
        assertEquals(3200.0, stats.getJSONObject("afterPlay").getDouble("avgMs"))
    }

    @Test
    fun `projection departure before the observation deadline leaves headset recovery unverified`() = runTest {
        val f = Fixture(this)
        f.capture.setEnabled(true)
        for (observedMs in listOf(306L, 500L)) {
            f.capture.confirmed("projection", true, "held-headset")
            f.capture.interrupted("audioFocusLoss")
            f.clock.advanceBy(observedMs.milliseconds)
            f.capture.disconnected("projection-disconnect")
        }
        f.capture.confirmed("media-session", true, "held-headset")
        f.capture.interrupted("audioFocusLoss")
        f.clock.advanceBy(30.seconds)
        f.capture.disconnected("final-car-disconnect")

        val report = f.report()
        val attempts = report.getJSONArray("attempts")
        val outcomes = (0 until attempts.length()).map { index ->
            attempts.getJSONObject(index).getJSONArray("headsetReconnects").getJSONObject(0).getString("outcome")
        }
        assertEquals(listOf("unverified", "unverified", "not-recovered"), outcomes)
        val failures = report.getJSONArray("failedHeadsetReconnects")
        assertEquals(1, failures.length())
        assertEquals(3L, failures.getJSONObject(0).getLong("attempt"))
    }

    @Test
    fun `export corrects a retained premature v2 failure without losing an earlier verified return`() {
        val at = Instant.parse("2026-11-21T13:29:45Z")
        val attempt = AndroidAutoCaptureAttempt(11, at, 0.seconds, "projection", true, "headset")
        attempt.confirm(at, "projection")
        attempt.interrupted(at, 0.seconds, "routeSafety")
        attempt.verified(at.plusMillis(593), 593.milliseconds, "headset")
        attempt.interrupted(at.plusSeconds(1), 1.seconds, "audioFocusLoss")
        attempt.end(at.plusMillis(1_306), 1_306.milliseconds, "projection-disconnect")
        val retained = attempt.snapshot(1_306.milliseconds)
        val retainedRows = retained.getJSONArray("headsetReconnects")
        retainedRows.getJSONObject(1).put("outcome", "not-recovered")

        val report = JSONObject(AndroidAutoCaptureReport.format("build test", 34, at, listOf(retained)))
        assertEquals(0, report.getJSONArray("failedHeadsetReconnects").length())
        val exported = report.getJSONArray("attempts").getJSONObject(0).getJSONArray("headsetReconnects")
        assertEquals("unverified", exported.getJSONObject(1).getString("outcome"))
        assertEquals(593, report.getJSONObject("headsetRecoveryMs").getJSONObject("automatic").getInt("minMs"))
        assertEquals("not-recovered", retainedRows.getJSONObject(1).getString("outcome"))
    }

    @Test
    fun `unconfirmed car link times out and remains distinguishable from Android Auto`() = runTest {
        val f = Fixture(this)
        f.capture.setEnabled(true)
        f.capture.carBluetoothLink(true, "held-headset")
        f.capture.interrupted("routeSafety")
        f.clock.advanceBy(31.seconds)
        advanceTimeBy(31.seconds)
        runCurrent()

        assertNull(f.capture.state.value.recordingAttempt)
        val report = f.report()
        val attempt = report.getJSONArray("attemptIndex").getJSONObject(0)
        assertTrue(attempt.isNull("connectedAtUtc"))
        assertEquals("connection-unconfirmed", attempt.getString("endReason"))
        assertEquals(1, report.getJSONArray("failedHeadsetReconnects").length())
    }

    @Test
    fun `history survives recreation and Clear keeps the current attempt recording`() = runTest {
        val f = Fixture(this)
        f.capture.setEnabled(true)
        f.capture.confirmed("projection", false, null)
        f.capture.disconnected("projection-disconnect")
        advanceTimeBy(501)
        runCurrent()

        val restored = f.open()
        assertTrue(restored.state.value.enabled)
        assertEquals(1, f.report(restored).getJSONArray("attempts").length())
        restored.confirmed("projection", true, "restored-headset")
        f.key(85)
        restored.clearAndAwait()
        assertEquals(2L, restored.state.value.recordingAttempt)
        f.key(126)

        val attempts = f.report(restored).getJSONArray("attempts")
        assertEquals(1, attempts.length())
        val events = attempts.getJSONObject(0).getJSONArray("events").toString()
        assertFalse(events.contains("keyCode=85"))
        assertTrue(events.contains("keyCode=126"))
    }

    @Test
    fun `newest first history and nonconsecutive export survive recreation and exclude unrelated statistics`() =
        runTest {
            val f = Fixture(this)
            f.capture.setEnabled(true)
            for (present in listOf(true, false, null, true)) {
                f.capture.confirmed("projection", present, "private-headset".takeIf { present == true })
                f.capture.interrupted("routeSafety")
                f.clock.advanceBy(32.seconds)
                f.capture.disconnected("projection-disconnect")
            }
            advanceTimeBy(600)
            runCurrent()
            val restored = f.open()
            val drives = restored.drives.first()
            assertEquals(listOf(4L, 3L, 2L, 1L), drives.map { it.number })
            assertEquals(listOf(true, null, false, true), drives.map { it.headsetPresent })
            val report = JSONObject(restored.report("test", setOf(4, 2, 1)))
            for (key in listOf("attemptIndex", "attempts")) {
                val rows = report.getJSONArray(key)
                assertEquals(listOf(1L, 2L, 4L), List(rows.length()) { rows.getJSONObject(it).getLong("attempt") })
            }
            val latest = JSONObject(restored.report("test", setOf(4)))
            assertEquals(1, latest.getJSONArray("failedHeadsetReconnects").length())
            assertEquals(4, latest.getJSONArray("failedHeadsetReconnects").getJSONObject(0).getInt("attempt"))
            assertEquals(0, JSONObject(restored.report("test", emptySet())).getJSONArray("attempts").length())
        }

    @Test
    fun `departure evidence stays with its drive until the deadline or the next drive and clearing forgets it`() =
        runTest {
            val f = Fixture(this)
            f.capture.setEnabled(true)
            f.capture.carBluetoothLink(null, null)
            f.capture.confirmed("projection", true, "private-headset")
            f.capture.confirmed("media-session", false, null)
            f.capture.disconnected("projection-disconnect")
            f.capture.positionDiscontinuity(1, 10, 20, true)
            assertEquals(true, f.capture.drives.first().single().headsetPresent)
            f.capture.confirmed("projection", false, null)
            f.capture.positionDiscontinuity(1, 30, 40, true)
            f.capture.disconnected("projection-disconnect")
            advanceTimeBy(6.seconds)
            runCurrent()
            f.capture.positionDiscontinuity(1, 50, 60, true)
            val rows = f.report().getJSONArray("attempts")
            val first = rows.getJSONObject(0).getJSONArray("events").toString()
            val second = rows.getJSONObject(1).getJSONArray("events").toString()
            assertTrue(first.contains("nextMs=20"))
            assertFalse(first.contains("nextMs=40"))
            assertTrue(second.contains("nextMs=40"))
            assertFalse(second.contains("nextMs=60"))
            f.capture.clearAndAwait()
            assertTrue(f.capture.drives.first().isEmpty())
        }

    @Test
    fun `drive export distinguishes a changed buffer case from its initial case`() = runTest {
        PlaybackServiceCommandContinuityFixture(this).use { player ->
            player.installServiceContinuityCallbacks()
            val monitor = player.service.audioTrackRouteMonitor
            val f = Fixture(this)
            val recorder = f.open(monitor)
            recorder.setEnabled(true)
            recorder.confirmed("projection", true, null)
            monitor.headsetTrials.select(HeadsetOutputCase.Disconnect1000, player.endpointId)
            monitor.takeBackEnabled = { false }
            recorder.outputTestChanged()
            val events = f.report(recorder).getJSONArray("attempts").getJSONObject(0).getJSONArray("events")
            val tests = (0 until events.length()).map(events::getJSONObject)
                .filter { it.getString("event") == "headset-output-test" }.map { it.getString("details") }
            assertEquals(2, tests.size)
            assertTrue(tests.first().startsWith("phase=start case=Normal targetPcmMs=500"))
            assertTrue(tests.last().startsWith("phase=changed case=Disconnect1000 targetPcmMs=1000"))
            assertTrue(tests.last().contains("captureMode=normal automaticTakeBack=false"))
        }
    }

    private class Fixture(scope: TestScope) {
        private val context: Context = RuntimeEnvironment.getApplication()
        private val dispatcher = StandardTestDispatcher(scope.testScheduler)
        private val background = scope.backgroundScope
        val clock = TestAppClock()
        private val log = EventLog(clock)
        val capture = open()
        var routeReads = 0
            private set

        fun attachToPlayingHeadset(player: PlaybackServiceCommandContinuityFixture) {
            player.installServiceContinuityCallbacks()
            player.startHealthyHeadsetWithoutCar()
            // The service's final playing callback queues the normal headset preference request.
            // Settle it before taking the baseline so the first report cannot flush it into the result.
            dispatcher.scheduler.runCurrent()
            player.service.androidAutoDiagnostics = capture
            val router = player.service.audioOutputs
            val observe = router.currentTrackObservation
            router.currentTrackObservation = {
                routeReads++
                observe()
            }
        }

        fun open(monitor: AudioTrackRouteMonitor? = null) =
            AndroidAutoDiagnosticsCapture(context, clock, log, background, dispatcher, monitor)

        fun key(code: Int) = log.write(
            LogLevel.Info,
            "AndroidAuto",
            "MediaSession hardware media button observed keyCode=$code caller=BluetoothService title=secret",
        )

        suspend fun report(source: AndroidAutoDiagnosticsCapture = capture) = JSONObject(source.report("build test"))
    }
}
