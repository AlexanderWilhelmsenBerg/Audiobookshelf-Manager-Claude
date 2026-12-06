package com.example.shelfplayer.playback

import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.time.Duration.Companion.milliseconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HeadsetSafetyPositionTest {
    @Test
    fun `software and track speed count each presented frame once and a stalled frame stays put`() {
        val start = HeadsetFrameTime(1, 10_000, 48_000, 100.milliseconds)
        val seed = assertNotNull(start.map(100.milliseconds, 12_000.milliseconds, 2f, null))
        for (frame in listOf(14_800L, 19_600L)) {
            val next = start.copy(frame = frame, at = 200.milliseconds)
            val heard = assertNotNull(next.map(200.milliseconds, 12_200.milliseconds, 2f, seed))
            assertEquals(true, heard.advancing)
            assertEquals(12_200.milliseconds, heard.position)
            assertEquals(heard, next.map(250.milliseconds, 12_300.milliseconds, 2f, heard))
        }
    }

    @Test
    fun `a stalled book clock resumes at the last advancing headset timestamp`() = runTest {
        val f = MutedPositionEffectsTest.Fixture(this)
        f.nativeTime = HeadsetFrameTime(1, 10_000, 48_000, 100.milliseconds)
        f.effects.observeGuardedHeadset(100.milliseconds)
        f.nativeTime = HeadsetFrameTime(1, 14_800, 48_000, 200.milliseconds)
        f.effects.observeGuardedHeadset(210.milliseconds)
        f.observation = AudioTrackObservation(1, AudioTrackPath.RemoteSubmix)
        f.rawPosition += 900
        f.effects.observeGuardedHeadset(230.milliseconds)
        f.router.onBeforeRouteSafetyPause = { f.effects.freezeGuardedHeadset(240.milliseconds) }
        f.router.positions.guard.pauseForSafety(f.media)
        assertEquals(12_100L, f.effects.positionMs())
        f.start()
        assertEquals(12_100.milliseconds, f.activeProbe()?.positionCheckpoint?.position)
    }

    @Test
    fun `stale or replacement track timestamps fall back to the verified book cursor`() = runTest {
        for (bad in listOf(
            HeadsetFrameTime(2, 14_800, 48_000, 300.milliseconds),
            HeadsetFrameTime(1, 14_800, 48_000, 1.milliseconds),
        )) {
            val f = MutedPositionEffectsTest.Fixture(this)
            f.nativeTime = HeadsetFrameTime(1, 10_000, 48_000, 100.milliseconds)
            f.effects.observeGuardedHeadset(100.milliseconds)
            f.rawPosition = 12_160
            f.nativeTime = bad
            f.effects.observeGuardedHeadset(310.milliseconds)
            f.router.onBeforeRouteSafetyPause = { f.effects.freezeGuardedHeadset(340.milliseconds) }
            f.rawPosition += 800
            f.router.positions.guard.pauseForSafety(f.media)
            assertEquals(12_160L, f.effects.positionMs())
        }
    }

    @Test
    fun `safety pause holds the verified position for progress and the exact headset probe`() = runTest {
        val f = MutedPositionEffectsTest.Fixture(this)
        f.effects.observeGuardedHeadset(100.milliseconds)
        f.rawPosition += 200
        f.router.onBeforeRouteSafetyPause = { f.effects.freezeGuardedHeadset(300.milliseconds) }
        f.router.positions.guard.pauseForSafety(f.media)
        f.rawPosition += 1_049

        assertEquals(12_000L, f.effects.positionMs())
        f.start()
        assertEquals(12_000.milliseconds, f.activeProbe()?.positionCheckpoint?.position)
        assertEquals(0, f.plays)
    }

    @Test
    fun `stale observations other outputs and newer commands cannot move progress`() = runTest {
        val f = MutedPositionEffectsTest.Fixture(this)
        f.effects.observeGuardedHeadset(100.milliseconds)
        f.rawPosition = 18_000
        f.effects.freezeGuardedHeadset(2_000.milliseconds)
        assertEquals(18_000L, f.effects.positionMs())
        f.effects.observeGuardedHeadset(2_100.milliseconds)
        f.command++
        f.rawPosition = 22_000
        f.effects.freezeGuardedHeadset(2_200.milliseconds)
        assertEquals(22_000L, f.effects.positionMs())
        f.observation = AudioTrackObservation(1, AudioTrackPath.RemoteSubmix)
        f.effects.observeGuardedHeadset(2_300.milliseconds)
        f.rawPosition = 24_000
        f.effects.freezeGuardedHeadset(2_400.milliseconds)
        assertEquals(24_000L, f.effects.positionMs())
    }

    @Test
    fun `manual transport preserves the paused cursor once but a listener seek wins`() = runTest {
        for (movement in listOf(PlaybackMovement.Pause, PlaybackMovement.Play, PlaybackMovement.Seek)) {
            val f = MutedPositionEffectsTest.Fixture(this)
            f.effects.observeGuardedHeadset(100.milliseconds)
            f.router.onBeforeRouteSafetyPause = { f.effects.freezeGuardedHeadset(300.milliseconds) }
            f.router.positions.guard.pauseForSafety(f.media)
            f.rawPosition += 1_049
            assertNotNull(f.effects.before(movement)).invoke()
            assertNotNull(f.effects.before(movement)).invoke()
            assertEquals(if (movement == PlaybackMovement.Seek) 13_049L else 12_000L, f.rawPosition)
            assertEquals(if (movement == PlaybackMovement.Seek) emptyList() else listOf(true), f.compensationOrigins)
            assertEquals(false, f.playWhenReady)
        }
    }

    @Test
    fun `a healthy connection makes no position correction and another profile cannot inherit the pause`() = runTest {
        val f = MutedPositionEffectsTest.Fixture(this)
        f.effects.observeGuardedHeadset(100.milliseconds)
        f.rawPosition += 200
        assertEquals(12_200L, f.effects.positionMs())
        f.router.onBeforeRouteSafetyPause = { f.effects.freezeGuardedHeadset(300.milliseconds) }
        f.router.positions.guard.pauseForSafety(f.media)
        f.profileGeneration++
        assertEquals(12_200L, f.effects.positionMs())
        assertEquals(emptyList(), f.compensationOrigins)
    }
}
