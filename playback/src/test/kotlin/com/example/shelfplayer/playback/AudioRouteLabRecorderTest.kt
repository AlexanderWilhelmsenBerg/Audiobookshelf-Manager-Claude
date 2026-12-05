package com.example.shelfplayer.playback

import android.content.Context
import android.os.Bundle
import android.util.AtomicFile
import androidx.core.content.edit
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import com.example.shelfplayer.core.common.log.EventLog
import com.example.shelfplayer.core.common.log.LogEvent
import com.example.shelfplayer.core.common.log.LogLevel
import com.example.shelfplayer.core.common.log.Logger
import com.example.shelfplayer.core.common.time.AppClock
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.testing.TestAppClock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [AudioRouteLabRecorderTest.AtomicFileRenameShadow::class])
class AudioRouteLabRecorderTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun resetCapture() {
        File(context.noBackupFilesDir, "audio-route-lab.txt").delete()
        File(context.noBackupFilesDir, "audio-route-lab.txt.bak").delete()
    }

    @Test
    fun `service transport markers require capture and retain a system pause for later review`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = TestAppClock()
        val logger = object : Logger {
            override fun log(event: LogEvent) = Unit
        }
        val router =
            AudioOutputRouter(
                context,
                logger,
                backgroundScope,
                dispatcher,
                volumeEffects = volumeEffectsForTest(dispatcher),
            )
        val recorder = AudioRouteLab(context, EventLog(clock), clock, router, backgroundScope, dispatcher)
        val owner = ProfileId("listener")
        val extras = Bundle().apply { putString(MediaItems.KEY_OWNER_PROFILE_ID, owner.value) }
        val item = MediaItem.Builder().setMediaId("private-book")
            .setMediaMetadata(MediaMetadata.Builder().setExtras(extras).build()).build()
        val pause = PlaybackTransportInput.interpret(false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS)
        val play = PlaybackTransportInput.interpret(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        recorder.reviewTransport(pause) { error("Inactive diagnostics read the player") }
        recorder.start()
        recorder.reviewTransport(pause) { item }
        recorder.reviewTransport(play) { item }
        val pair = recorder.pauseReviews.rows.value.single()
        recorder.pauseReviews.answer(owner, pair.id, PauseSymptom.Pause, true)
        val report = recorder.pauseReviews.report(owner).getJSONObject(0)
        assertEquals("audioFocusLoss", report.getString("pauseReason"))
        assertFalse(report.toString().contains("private-book"))
        recorder.clearAndAwait()
        assertTrue(recorder.pauseReviews.rows.value.isEmpty())
        recorder.stop()
    }

    @Test
    fun `input bursts keep every retained event without queuing one disk writer per callback`() = runTest {
        val clock = TestAppClock()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val logger = object : Logger {
            override fun log(event: LogEvent) = Unit
        }
        val router = AudioOutputRouter(
            context,
            logger,
            backgroundScope,
            dispatcher,
            volumeEffects = volumeEffectsForTest(dispatcher),
        )
        val recorder = AudioRouteLab(context, EventLog(clock), clock, router, backgroundScope, dispatcher)
        recorder.start()
        val parent = requireNotNull(backgroundScope.coroutineContext[Job])
        val before = parent.children.count()
        repeat(200) {
            recorder.mediaButtonInput(null, MediaInputController(), MediaInputEntry.SessionCallback)
        }
        assertEquals(before, parent.children.count(), "disk work must remain bounded while IO is suspended")
        assertEquals(200, recorder.state.value.entries.count { "input-key" in it })
        recorder.stop()
        runCurrent()
        val persisted = File(context.noBackupFilesDir, "audio-route-lab.txt").readText()
        assertEquals(200, persisted.lineSequence().count { "input-key" in it })
        assertTrue("diagnostic-stop" in persisted)
    }

    @Test
    fun `captures every rapid media command and recovers it after a new recorder instance`() = runTest {
        val clock = object : AppClock {
            override fun now(): Instant = Instant.now()

            override fun elapsed(): Duration = Duration.ZERO
        }
        val logger = object : Logger {
            override fun log(event: LogEvent) = Unit
        }
        val log = EventLog(clock)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val router =
            AudioOutputRouter(
                context,
                logger,
                backgroundScope,
                dispatcher,
                volumeEffects = volumeEffectsForTest(dispatcher),
            )
        val recorder = AudioRouteLab(context, log, clock, router, backgroundScope, dispatcher)
        recorder.start()
        runCurrent()

        repeat(28) { index ->
            log.write(
                LogLevel.Info,
                "AndroidAuto",
                "MediaSession transport request observed requested=Play controllerKind=external " +
                    "keyCode=$index privateDeviceName=SecretDevice mediaTitle=SecretBook",
            )
        }
        runCurrent()
        assertEquals(28, recorder.state.value.entries.count { it.contains("transport-intent") })
        val export = recorder.report("test-build")
        assertTrue(export.contains("keyCode=27"))
        assertFalse(export.contains("SecretDevice"))
        assertFalse(export.contains("SecretBook"))

        recorder.stop()
        runCurrent()
        log.write(LogLevel.Info, "AndroidAuto", "MediaSession transport request observed requested=Pause")
        runCurrent()
        assertEquals(28, recorder.state.value.entries.count { it.contains("transport-intent") })
        assertEquals(
            28,
            File(context.noBackupFilesDir, "audio-route-lab.txt").readLines().count { it.contains("transport-intent") },
            "the committed incident file must contain every accepted command before restoration",
        )
        val restored = AudioRouteLab(context, log, clock, router, backgroundScope, dispatcher)
        assertFalse(restored.state.value.recording)
        assertEquals(28, restored.state.value.entries.count { it.contains("transport-intent") })
        assertTrue(restored.report("same-build").contains("diagnostic-stop"))

        restored.clearAndAwait()
        assertFalse(File(context.noBackupFilesDir, "audio-route-lab.txt").exists())
        assertTrue(restored.state.value.entries.isEmpty())
        val afterClear = AudioRouteLab(context, log, clock, router, backgroundScope, dispatcher)
        assertTrue(afterClear.state.value.entries.isEmpty(), "a process restart must not restore cleared evidence")
    }

    @Test
    fun `clear reservation rejects duplicate clears and starts until reset finishes`() = runTest {
        context.getSharedPreferences("unified-diagnostics", Context.MODE_PRIVATE).edit { clear() }
        val clock = TestAppClock()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val logger = object : Logger {
            override fun log(event: LogEvent) = Unit
        }
        val log = EventLog(clock)
        val router = AudioOutputRouter(
            context,
            logger,
            backgroundScope,
            dispatcher,
            volumeEffects = volumeEffectsForTest(dispatcher),
        )
        val lab = AudioRouteLab(context, log, clock, router, backgroundScope, dispatcher)
        val classifier = OutputClassifier(context, lab, SystemAudioProbe(context, LiveOutputEndpointRegistry(), clock))
        val capture = UnifiedDiagnosticsCapture(context, lab, classifier, log, PlaybackMetricsRecorder(clock))

        assertTrue(capture.beginClear())
        assertFalse(capture.beginClear(), "only one clear may own the persisted diagnostics")
        capture.start()
        assertFalse(capture.active.value, "capture must not restart before clear releases its reservation")
        assertFalse(
            context.getSharedPreferences("unified-diagnostics", Context.MODE_PRIVATE).getBoolean("active", false),
        )

        capture.finishClear()
        capture.start()
        assertTrue(capture.active.value, "capture can start again after clear completion")
        assertTrue(classifier.state.value.entries.any { "system-audio" in it }, "Unified capture must reach the probe")
        assertTrue(
            lab.systemIncidentContext(clock.now()).any {
                "system-audio" in it
            },
            "Pinned stalls need the real probe context",
        )
        log.write(LogLevel.Info, "AndroidAuto", "MediaSession transport request observed requested=Pause")
        assertTrue(capture.beginClear())
        capture.clearAndAwait()
        capture.finishClear()
        assertTrue(capture.active.value, "Clear must preserve the active recording")
        assertTrue(lab.state.value.recording)
        assertTrue(classifier.state.value.recording)
        assertTrue(classifier.state.value.entries.isEmpty())
        log.write(LogLevel.Info, "AndroidAuto", "MediaSession transport request observed requested=Play")
        runCurrent()
        val commands = lab.state.value.entries.filter { "transport-intent" in it }
        assertEquals(1, commands.size)
        assertTrue("requested=Play" in commands.single())

        capture.stop()
        assertTrue(
            lab.systemIncidentContext(clock.now()).isEmpty(),
            "Stopping capture releases the probe context supplier",
        )
        runCurrent()
        capture.clearAndAwait()
        assertTrue(classifier.state.value.entries.isEmpty(), "Clear all must remove system probe evidence too")
    }

    @Test
    fun `track safety observer is present without recording diagnostic events`() = runTest {
        val clock = object : AppClock {
            override fun now(): Instant = Instant.now()
            override fun elapsed(): Duration = Duration.ZERO
        }
        val log = EventLog(clock)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val logger = object : Logger {
            override fun log(event: LogEvent) = Unit
        }
        val router =
            AudioOutputRouter(
                context,
                logger,
                backgroundScope,
                dispatcher,
                volumeEffects = volumeEffectsForTest(dispatcher),
            )
        val lab = AudioRouteLab(context, log, clock, router, backgroundScope, dispatcher)
        val monitor = AudioTrackRouteMonitor(context, lab, clock)

        // Passive route verification is always installed, but recording is opt-in.
        val provider = requireNotNull(monitor.providerForPlayer(monitor.driveFlush.Player()))
        assertFalse(lab.state.value.recording)
        assertTrue(lab.state.value.entries.isEmpty())

        lab.start()
        // The existing provider remains installed when recording changes.
        assertTrue(lab.state.value.reportStatus.contains("Installed"))
        provider.release()
        lab.stop()
        runCurrent()
    }

    @Test
    fun `recording and clear retain an already installed track observer`() = runTest {
        val clock = object : AppClock {
            override fun now(): Instant = Instant.now()
            override fun elapsed(): Duration = Duration.ZERO
        }
        val log = EventLog(clock)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val logger = object : Logger {
            override fun log(event: LogEvent) = Unit
        }
        val router =
            AudioOutputRouter(
                context,
                logger,
                backgroundScope,
                dispatcher,
                volumeEffects = volumeEffectsForTest(dispatcher),
            )
        val lab = AudioRouteLab(context, log, clock, router, backgroundScope, dispatcher)
        val monitor = AudioTrackRouteMonitor(context, lab, clock)

        // The in-memory safety observer is present, even though diagnostic capture is off.
        val firstProvider = requireNotNull(monitor.providerForPlayer(monitor.driveFlush.Player()))
        lab.start()
        assertTrue(lab.state.value.reportStatus.contains("Installed"))
        lab.clearAndAwait()
        assertTrue(lab.state.value.recording)
        assertTrue(lab.state.value.reportStatus.contains("Installed"))
        firstProvider.release()
        assertTrue(lab.report("test").contains("observer-provider-released"))
        lab.stop()
        runCurrent()
    }

    @Test
    fun `track events reject arbitrary device metadata and recording off is inert`() = runTest {
        val clock = object : AppClock {
            override fun now(): Instant = Instant.now()
            override fun elapsed(): Duration = Duration.ZERO
        }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val logger = object : Logger {
            override fun log(event: LogEvent) = Unit
        }
        val log = EventLog(clock)
        val router =
            AudioOutputRouter(
                context,
                logger,
                backgroundScope,
                dispatcher,
                volumeEffects = volumeEffectsForTest(dispatcher),
            )
        val lab = AudioRouteLab(context, log, clock, router, backgroundScope, dispatcher)

        lab.trackLifecycle("provider-installed")
        lab.actualTrackEvidence("playing-route-unknown")
        assertTrue(lab.state.value.entries.isEmpty())
        lab.start()
        lab.trackLifecycle("provider-installed")
        lab.trackLifecycle("device-name=HeadsetABC")
        lab.actualTrackEvidence("playing-to=privateDeviceName:Car measured=AudioTrack")
        lab.actualTrackEvidence("playing-route-unknown password=token")
        lab.actualTrackEvidence("paused-no-route-measurement")
        lab.actualTrackEvidence("playing-to=d7:Ambiguous measured=AudioTrack")
        lab.actualTrackEvidence("playing-to=d3:Ambiguous+d4:Ambiguous measured=AudioTrack")
        val report = lab.report("test")
        assertTrue(report.contains("observer-provider-installed"))
        assertTrue(report.contains("actual-track paused-no-route-measurement"))
        assertTrue(report.contains("actual-track playing-to=d7:Ambiguous measured=AudioTrack"))
        assertTrue(report.contains("actual-track playing-to=d3:Ambiguous+d4:Ambiguous measured=AudioTrack"))
        assertFalse(report.contains("HeadsetABC"))
        assertFalse(report.contains("privateDeviceName"))
        assertFalse(report.contains("password=token"))
        lab.stop()
        runCurrent()
    }

    @Test
    fun `capture is strictly opt in and manual observations use fixed safe labels`() = runTest {
        val clock = object : AppClock {
            override fun now(): Instant = Instant.now()

            override fun elapsed(): Duration = Duration.ZERO
        }
        val log = EventLog(clock)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val logger = object : Logger {
            override fun log(event: LogEvent) = Unit
        }
        val router =
            AudioOutputRouter(
                context,
                logger,
                backgroundScope,
                dispatcher,
                volumeEffects = volumeEffectsForTest(dispatcher),
            )
        val lab = AudioRouteLab(context, log, clock, router, backgroundScope, dispatcher)
        lab.heardAt("Car")
        lab.mark("AndroidAuto")
        assertTrue(lab.state.value.entries.isEmpty())
        lab.start()
        lab.heardAt("private-headset-name")
        lab.mark("private-test-step")
        lab.heardAt("HeadsetA")
        lab.mark("ButtonA")
        lab.stop()
        runCurrent()
        val report = lab.report("test")
        assertTrue(report.contains("user-heard=HeadsetA"))
        assertTrue(report.contains("test-armed step=ButtonA"))
        assertFalse(report.contains("private-headset-name"))
        assertFalse(report.contains("private-test-step"))
    }

    /**
     * Android/Linux rename replaces an existing file; host Java File.renameTo does not on Windows.
     * Only that private platform primitive is adapted for this test class. AtomicFile's real
     * startWrite/finishWrite/openRead transactions and every recorder assertion remain in use.
     */
    @Implements(AtomicFile::class)
    // Robolectric requires a public empty constructor even for a shadow of static methods only.
    @Suppress("UtilityClassWithPublicConstructor")
    class AtomicFileRenameShadow {
        companion object {
            @JvmStatic
            @Implementation
            fun rename(source: File, destination: File) {
                Files.move(
                    source.toPath(),
                    destination.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
        }
    }
}
