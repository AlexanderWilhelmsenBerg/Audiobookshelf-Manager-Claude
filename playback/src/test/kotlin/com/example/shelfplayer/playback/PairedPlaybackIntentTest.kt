package com.example.shelfplayer.playback

import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Bundle
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import com.example.shelfplayer.core.model.playback.PlaybackSettings
import com.example.shelfplayer.domain.lock.ProfileLockGuard
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.AudioDeviceInfoBuilder
import org.robolectric.util.ReflectionHelpers
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** PLAY-002 / ROUTE-001. Drive the service callback with the current player and a measured AudioTrack. */
@OptIn(ExperimentalCoroutinesApi::class)
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [AudioTrackRouteQueryTest.QueryAudioTrack::class])
class PairedPlaybackIntentTest {
    @Test
    fun `a local speaker cannot unmute Automatic car playback after a call`() = runTest {
        val speaker = AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER).build()
        checkCallReturn(speaker)
    }

    @Test
    fun `a missing route times out paused after a call`() = runTest {
        checkCallReturn(null)
    }

    @Test
    fun `only a newly playing projected track restores Automatic after a call`() = runTest {
        checkCallReturn(remoteSubmix(), resumes = true)
    }

    @Test
    fun `an unselected projected route can also return after a call without changing the output`() = runTest {
        checkCallReturn(remoteSubmix(), automatic = false, resumes = true)
    }

    @Test
    fun `revoking the car lease during the muted return prevents unmute even on a projected track`() = runTest {
        checkCallReturn(remoteSubmix(), revoke = true)
    }

    @Test
    fun `Automatic publishes the green headset signal only during actual projected playback`() = runTest {
        withPlayer(companion = true) { fixture, identity ->
            val service = fixture.service
            service.audioOutputs.select(null)
            runCurrent()
            val choice = service.audioOutputs.explicitSelection.value
            assertEquals(OutputIntentOwner.Destination.Automatic, choice?.destination)
            fixture.project()
            fixture.startAudible()
            val track = fixture.observeTrack(null)
            service.playbackCall("reportCarPlayback")
            assertFalse(identity.carPlaying.value, "projection alone is insufficient")

            track.route = remoteSubmix()
            service.playbackCall("reportCarPlayback")
            assertTrue(identity.carPlaying.value, "the playing track verifies the projected route")
            assertEquals(choice, service.audioOutputs.explicitSelection.value)

            track.route = null
            service.playbackCall("reportCarPlayback")
            assertFalse(identity.carPlaying.value, "past proof cannot keep the green action live")
            assertEquals(choice, service.audioOutputs.explicitSelection.value)
        }
    }

    @Test
    fun `Automatic with verified projected playback keeps headset Pause away from the car`() = runTest {
        withPlayer(companion = true) { fixture, _ ->
            fixture.service.audioOutputs.select(null)
            runCurrent()
            val choice = fixture.service.audioOutputs.explicitSelection.value
            fixture.project()
            fixture.startAudible()
            fixture.observeTrack(remoteSubmix())
            assertTrue(fixture.dispatch(this, BLUETOOTH, KeyEvent.KEYCODE_MEDIA_PAUSE))
            assertTrue(fixture.player.playWhenReady)
            assertEquals(choice, fixture.service.audioOutputs.explicitSelection.value)
        }
    }

    @Test
    fun `verified Bluetooth toggles cannot pause a paired car without a unique headset or lease`() = runTest {
        withPlayer(companion = true) { fixture, _ ->
            val service = fixture.service
            service.audioOutputs.select(null)
            runCurrent()
            fixture.project()
            fixture.removeHeadsetFromInventory()
            fixture.startAudible()
            fixture.observeTrack(remoteSubmix())
            val pairing = service.playbackCall("getPairedPlayback") as PairedPlayback
            val toggle = KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            assertFalse(pairing.carYielded)
            assertFalse(fixture.dispatch(this, DASHBOARD, toggle))
            assertTrue(fixture.dispatch(this, BLUETOOTH, toggle), "missing headset")

            fixture.returnHeadset()
            service.audioOutputs.localOutputs.setPlaybackField("collidingOutputIds", setOf(fixture.endpointId))
            assertEquals(null, service.audioOutputs.headsetTarget(acceptSelection = false))
            assertTrue(fixture.dispatch(this, BLUETOOTH, toggle), "ambiguous headset")
            assertTrue(fixture.player.playWhenReady)
            assertFalse(pairing.carYielded)
            assertEquals(0, fixture.rawPlayCalls)
            val selection = service.audioOutputs.explicitSelection.value
            assertEquals(OutputIntentOwner.Destination.Automatic, selection?.destination)
        }
    }

    @Test
    fun `an unattributed virtual toggle is consumed before Media3 can pause a warm paired car`() = runTest {
        withPlayer(companion = true) { fixture, _ ->
            fixture.project()
            fixture.selectCar()
            runCurrent()
            fixture.startAudible()
            fixture.observeTrack(remoteSubmix())
            val toggle = KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            assertFalse(fixture.dispatch(this, DASHBOARD, toggle), "dashboard controls belong to Companion")
            assertTrue(fixture.dispatch(this, "unknown", toggle), "do not delegate an anonymous toggle to Media3")
            assertTrue(fixture.dispatch(this, BLUETOOTH, toggle, verified = false))
            assertTrue(fixture.player.playWhenReady)
            assertEquals(0, fixture.rawPlayCalls)

            val disabled = PlaybackSettings(headsetButtonRouting = false)
            fixture.service.setPlaybackField("currentPlayerSettings", disabled)
            (fixture.service.playbackCall("getButtonRouting") as ServiceButtonRouting).settings(disabled)
            assertFalse(fixture.dispatch(this, BLUETOOTH, toggle))
            assertFalse(fixture.dispatch(this, "unknown", toggle))
        }
    }

    @Test
    fun `a verified headset can pause the loaded main book after the profile relocks`() = runTest {
        withPlayer(companion = false) { fixture, _ ->
            fixture.loadBook()
            fixture.startAudible()
            fixture.observeTrack(fixture.device)
            assertEquals(fixture.endpointId, fixture.service.audioTrackRouteMonitor.currentFocusOutput()?.endpointId)
            fixture.service.lock = ProfileLockGuard { true }
            val book = fixture.player.currentMediaItem
            val position = fixture.player.currentPosition
            assertTrue(fixture.dispatch(this, BLUETOOTH, KeyEvent.KEYCODE_MEDIA_PAUSE))
            assertFalse(fixture.player.playWhenReady)
            assertEquals(book, fixture.player.currentMediaItem)
            assertEquals(position, fixture.player.currentPosition)
            assertEquals(0, fixture.rawPlayCalls)
        }
    }

    @Test
    fun `after PIN relock verified Play can request the headset for the same loaded book only`() = runTest {
        withPlayer(companion = false) { fixture, _ ->
            fixture.loadBook()
            fixture.service.lock = ProfileLockGuard { true }
            val book = fixture.player.currentMediaItem
            val position = fixture.player.currentPosition
            assertTrue(fixture.dispatch(this, BLUETOOTH, KeyEvent.KEYCODE_MEDIA_PLAY))
            // This fixture has no remote focus provider. Reach the authorized route request, then fail silent.
            assertEquals(fixture.endpointId, fixture.service.audioOutputs.explicitSelection.value?.outputId)
            assertEquals(book, fixture.player.currentMediaItem)
            assertEquals(position, fixture.player.currentPosition)
            assertEquals(0, fixture.postConnectSessionOpens)
            assertEquals(0, fixture.rawPlayCalls)
        }
    }

    @Test
    fun `a locked headset Play cannot use an empty queue a resume holder or a different profile`() = runTest {
        withPlayer(companion = false) { fixture, _ ->
            fixture.service.lock = ProfileLockGuard { true }
            fixture.player.clearMediaItems()
            fixture.assertPlayRefused(this)
            fixture.loadBook(placeholder = true)
            fixture.assertPlayRefused(this)
            fixture.loadBook(owner = "another-profile")
            fixture.assertPlayRefused(this)
        }
    }

    @Test
    fun `a different book arriving during the PIN check cannot inherit headset Play`() = runTest {
        withPlayer(companion = false) { fixture, _ ->
            fixture.loadBook()
            val checking = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            fixture.service.lock = ProfileLockGuard {
                checking.complete(Unit)
                release.await()
                true
            }
            assertTrue(fixture.dispatch(this, BLUETOOTH, KeyEvent.KEYCODE_MEDIA_PLAY))
            assertTrue(checking.isCompleted)
            fixture.loadBook(id = "successor")
            release.complete(Unit)
            runCurrent()
            assertEquals("successor", fixture.player.currentMediaItem?.mediaId)
            assertEquals(0L, fixture.explicitSelectionSequence())
            assertEquals(0, fixture.rawPlayCalls)
        }
    }

    @Test
    fun `Automatic needs a live measured projection before it can redirect a headset key`() = runTest {
        withPlayer(companion = true) { fixture, _ ->
            fixture.service.audioOutputs.select(null)
            runCurrent()
            fixture.project()
            fixture.startAudible()
            val track = fixture.observeTrack(fixture.device)
            assertFalse(fixture.dispatch(this, BLUETOOTH, KeyEvent.KEYCODE_MEDIA_PAUSE))
            assertFalse(fixture.dispatch(this, "unknown", KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
            track.route = remoteSubmix()
            fixture.reportedIsPlaying = false
            assertFalse(fixture.dispatch(this, BLUETOOTH, KeyEvent.KEYCODE_MEDIA_PLAY))
        }
    }

    @Test
    fun `a call can resume the verified Automatic car lease while its track is paused`() = runTest {
        withPlayer(companion = true) { fixture, identity ->
            val service = fixture.service
            service.audioOutputs.select(null)
            runCurrent()
            fixture.project()
            fixture.startAudible()
            val track = fixture.observeTrack(remoteSubmix())
            val unlink = service.authorizeCar(identity)
            service.playbackCall("syncExplicitOutputIntent")
            val resume = ReflectionHelpers.callInstanceMethod<() -> Boolean>(service, "pausePairedCarForCall")
            assertFalse(fixture.player.playWhenReady)
            fixture.reportedIsPlaying = false
            track.route = null
            assertTrue(resume())
            unlink()
            assertFalse(resume())
        }
    }

    @Test
    fun `a locked profile rejects a headset pause after the car stops during verification`() = runTest {
        withPlayer(companion = false) { fixture, identity ->
            fixture.loadBook()
            fixture.startAudible()
            fixture.observeTrack(fixture.device)
            fixture.service.lock = ProfileLockGuard {
                identity.carPlaying.value = false
                true
            }
            assertTrue(fixture.dispatch(this, BLUETOOTH, KeyEvent.KEYCODE_MEDIA_PAUSE))
            assertTrue(fixture.player.playWhenReady)
            assertEquals(0L, fixture.explicitSelectionSequence())
        }
    }

    private fun TestScope.checkCallReturn(
        route: AudioDeviceInfo?,
        automatic: Boolean = true,
        revoke: Boolean = false,
        resumes: Boolean = false,
    ) {
        val service = Robolectric.buildService(PlaybackService::class.java).get()
        withPlayer(companion = true, service = service) { fixture, identity ->
            if (automatic) service.audioOutputs.select(null)
            runCurrent()
            val choice = service.audioOutputs.explicitSelection.value
            fixture.project()
            fixture.startAudible()
            val track = fixture.observeTrack(remoteSubmix())
            val unlink = service.authorizeCar(identity)
            service.playbackCall("syncExplicitOutputIntent")
            val held = fixture.player.currentPosition
            interruptCar(fixture, track, route)
            assertEquals(1, fixture.rawPlayCalls)
            assertTrue(fixture.isRouteMuted(), "The first Play after the call must be silent")
            assertEquals(0f, fixture.player.volume)
            assertTrue(fixture.hasPositionCheckpoint())
            if (revoke) unlink()
            if (!resumes) fixture.reportPositionWithoutSeek(held + 600L)
            fixture.reportedIsPlaying = true
            track.trackPlayState = AudioTrack.PLAYSTATE_PLAYING
            service.audioOutputs.onActualTrackRouteChanged()
            runCurrent()
            if (route == null) assertTrue(fixture.isRouteMuted())
            advanceTimeBy(1_100)
            runCurrent()
            assertEquals(resumes, fixture.player.playWhenReady)
            assertEquals(held, fixture.player.currentPosition)
            assertFalse(fixture.isRouteMuted())
            assertFalse(fixture.hasPositionCheckpoint())
            assertEquals(1f, fixture.player.volume)
            assertEquals(choice, service.audioOutputs.explicitSelection.value)
            assertEquals(1, fixture.rawPlayCalls)
        }
    }

    private fun TestScope.interruptCar(
        fixture: PlaybackServiceCommandContinuityFixture,
        track: AudioTrackRouteQueryTest.QueryAudioTrack,
        route: AudioDeviceInfo?,
    ) {
        val manager = fixture.service.getSystemService(AudioManager::class.java)
        val focus = fixture.service.playbackField<PairedCarFocus>("pairedCarFocus")
        assertTrue(focus.begin({ _ -> {} }) {})
        manager.mode = AudioManager.MODE_IN_CALL
        focus.checkCall()
        assertFalse(fixture.player.playWhenReady)
        fixture.reportedIsPlaying = false
        track.trackPlayState = AudioTrack.PLAYSTATE_PAUSED
        track.route = route
        manager.mode = AudioManager.MODE_NORMAL
        focus.checkCall()
        runCurrent()
    }

    private fun PlaybackService.authorizeCar(identity: PairIdentity): () -> Unit {
        val pairing = playbackCall("getPairedPlayback") as PairedPlayback
        val peer = identity.peer()
        val hints = Bundle().apply { putString(PairedPlayback.INSTALLATION, peer.installation) }
        val controller = MediaSession.ControllerInfo.createTestOnlyControllerInfo(
            peer.packageName,
            0,
            0,
            1,
            1,
            false,
            hints,
            true,
        )
        pairing.authorizeCarLease(controller)
        return { pairing.retireCarLease(controller) }
    }

    private fun TestScope.withPlayer(
        companion: Boolean,
        service: PlaybackService = PlaybackService(),
        check: (PlaybackServiceCommandContinuityFixture, PairIdentity) -> Unit,
    ) {
        val type = AudioDeviceInfo.TYPE_WIRED_HEADSET
        PlaybackServiceCommandContinuityFixture(this, type, service = service).use { fixture ->
            fixture.configurePostConnectRace()
            fixture.configureNoManualGuard()
            fixture.returnHeadset()
            val identity = PairIdentity(companion)
            service.pairedPlaybackIdentity = identity
            service.peerSessionConnector = SessionConnector(
                RuntimeEnvironment.getApplication(),
                service.logger,
                LivePlaybackSession(),
            )
            runCurrent()
            try {
                check(fixture, identity)
            } finally {
                service.audioTrackRouteMonitor.playbackCall("forget")
            }
        }
    }

    private class PairIdentity(override val isCompanion: Boolean) : PairedPlaybackIdentity {
        val carPlaying = MutableStateFlow(!isCompanion)
        override val companionPlaying = carPlaying.takeUnless { isCompanion }
        override fun peer() = PairedPlaybackPeer("test.bookwave.peer", "fixture")
        override fun reportCarPlaying(playing: Boolean) {
            carPlaying.value = playing
        }
    }

    private fun PlaybackServiceCommandContinuityFixture.project() {
        val state = AndroidAutoProjectionMonitor.State.Projection
        service.carConnections.onConnected()
        service.audioOutputs.currentProjection = { service.carLifecycle.projectionState.carConnected }
        service.carLifecycle.onProjectionReported(state)
        service.carLifecycle.onProjectionBoundary(AndroidAutoProjectionMonitor.Update(null, state))
    }

    private fun PlaybackServiceCommandContinuityFixture.startAudible() {
        player.playWhenReady = true
        reportedIsPlaying = true
    }

    private fun remoteSubmix(): AudioDeviceInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_REMOTE_SUBMIX).build()
    } else {
        error("The remote-mix fixture requires Android 12 or later")
    }

    private fun PlaybackServiceCommandContinuityFixture.observeTrack(
        route: AudioDeviceInfo?,
    ): AudioTrackRouteQueryTest.QueryAudioTrack {
        val track = Shadow.newInstanceOf(AudioTrack::class.java)
        val shadow = Shadow.extract<AudioTrackRouteQueryTest.QueryAudioTrack>(track)
        shadow.route = route
        service.audioTrackRouteMonitor.playbackCall("observe", AudioTrack::class.java, track)
        service.audioOutputs.currentTrackObservation = service.audioTrackRouteMonitor::currentRouteObservation
        return shadow
    }

    private fun PlaybackServiceCommandContinuityFixture.loadBook(
        id: String = "original",
        owner: String = "post-connect-profile",
        placeholder: Boolean = false,
    ) {
        val extras = Bundle().apply {
            putString(MediaItems.KEY_OWNER_PROFILE_ID, owner)
            putBoolean(MediaItems.KEY_RESUME_PLACEHOLDER, placeholder)
        }
        val metadata = MediaMetadata.Builder().setExtras(extras).build()
        player.setMediaItem(playbackFixtureItem(id).buildUpon().setMediaMetadata(metadata).build(), 12_000L)
    }

    private fun PlaybackServiceCommandContinuityFixture.assertPlayRefused(scope: TestScope) {
        val before = player.currentMediaItem
        assertTrue(dispatch(scope, BLUETOOTH, KeyEvent.KEYCODE_MEDIA_PLAY))
        assertEquals(before, player.currentMediaItem)
        assertEquals(0L, explicitSelectionSequence())
        assertEquals(0, postConnectSessionOpens)
        assertEquals(0, rawPlayCalls)
    }

    private fun PlaybackServiceCommandContinuityFixture.dispatch(
        scope: TestScope,
        pkg: String,
        code: Int,
        verified: Boolean = true,
    ): Boolean = fromController(pkg, verified) { session, caller ->
        val key = KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0)
        val intent = Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, key)
        libraryCallback().onMediaButtonEvent(session, caller, intent).also { scope.runCurrent() }
    }

    private companion object {
        const val BLUETOOTH = "com.android.bluetooth"
        const val DASHBOARD = "com.google.android.projection.gearhead"
    }
}
