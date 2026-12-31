package com.example.shelfplayer.playback

import android.os.Bundle
import android.os.Looper
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionToken
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.playback.PlaybackSettings
import com.example.shelfplayer.domain.repository.PlaybackHistoryRepository
import com.example.shelfplayer.domain.repository.PlaybackOpenOwner
import com.example.shelfplayer.domain.repository.PlaybackRepository
import com.example.shelfplayer.domain.repository.PlaybackSettingsRepository
import com.example.shelfplayer.domain.repository.ProfileRepository
import com.example.shelfplayer.domain.usecase.OpenPlaybackSessionUseCase
import com.example.shelfplayer.domain.usecase.RenewProfileSessionUseCase
import com.example.shelfplayer.domain.usecase.RequireProfileReauthenticationUseCase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** PLAY-002 / PD-011. Both QR and remembered-TV transfers retire the source through this controller. */
@OptIn(ExperimentalCoroutinesApi::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class TvTransferCheckpointTest {
    @Test
    fun `a late acknowledgement cannot clear a replacement session paused on the same book and position`() = runTest {
        Phone(this).use { phone ->
            val checkpoint = phone.release()
            phone.replaceSession()
            phone.assertPaused()
            phone.acknowledge(checkpoint)
            phone.assertPaused()
        }
    }

    @Test
    fun `confirmation retires its original paused source only once`() = runTest {
        Phone(this).use { phone ->
            val checkpoint = phone.release()
            phone.acknowledge(checkpoint)
            assertNull(phone.media.currentMediaItem)
            phone.reloadBook()
            phone.assertPaused()
            phone.acknowledge(checkpoint)
            phone.assertPaused()
        }
    }

    @Test
    fun `a newer transfer of the same paused book supersedes the old confirmation`() = runTest {
        Phone(this).use { phone ->
            val first = phone.release()
            val second = phone.release()
            phone.acknowledge(first)
            phone.assertPaused()
            phone.acknowledge(second)
            assertNull(phone.media.currentMediaItem)
        }
    }

    @Test
    fun `a playing source settles on the service and controller before returning a TV checkpoint`() = runTest {
        val fixture = PlaybackServiceCommandContinuityFixture(this)
        Phone(this, fixture).use { phone ->
            fixture.player.playWhenReady = true
            phone.flushSessionCommands()
            assertTrue(phone.media.playWhenReady)
            val release = async { phone.release() }
            runCurrent()
            assertFalse(fixture.player.playWhenReady)
            phone.flushSessionCommands()
            val checkpoint = release.await()
            phone.assertPaused()
            phone.acknowledge(checkpoint)
            assertNull(phone.media.currentMediaItem)
        }
    }

    @Test
    fun `a transfer from an already paused player cannot invalidate its own checkpoint`() = runTest {
        Phone(this).use { phone ->
            val checkpoint = phone.release()
            phone.flushSessionCommands()
            phone.acknowledge(checkpoint)
            assertNull(phone.media.currentMediaItem)
        }
    }

    @Test
    fun `a fresh pause on the same item supersedes an outstanding confirmation`() = runTest {
        Phone(this).use { phone ->
            val checkpoint = phone.release()
            phone.pauseAgain()
            phone.acknowledge(checkpoint)
            phone.assertPaused()
        }
    }

    @Test
    fun `a confirmation refused after a seek cannot be replayed when the listener returns to that position`() =
        runTest {
            Phone(this).use { phone ->
                val checkpoint = phone.release()
                phone.seek(25.seconds)
                phone.acknowledge(checkpoint)
                phone.assertPaused(25.seconds)
                phone.seek(POSITION)
                phone.acknowledge(checkpoint)
                phone.assertPaused()
            }
        }

    internal class Phone(
        private val scope: TestScope,
        private val fixture: PlaybackServiceCommandContinuityFixture = PlaybackServiceCommandContinuityFixture(scope),
    ) : AutoCloseable {
        private val service = fixture.service
        private val context = RuntimeEnvironment.getApplication()
        private val live = LivePlaybackSession()
        private val looper = shadowOf(Looper.getMainLooper())
        private val item = playbackFixtureItem(BOOK.value).buildUpon()
            .setMediaMetadata(
                MediaMetadata.Builder().setExtras(
                    Bundle().apply { putString(MediaItems.KEY_OWNER_PROFILE_ID, OWNER.profileId.value) },
                ).build(),
            ).build()
        private val sessionPlayer = fixture.forwarding
        private var session = MediaSession.Builder(context, sessionPlayer).setId("phone").build()
        private val writes = mutableListOf<Duration>()
        private val profiles = object : ProfileRepository by unusedPlaybackDependency<ProfileRepository>() {
            override suspend fun activeProfileId() = OWNER.profileId
            override fun stableActiveProfileGeneration() = OWNER.generation
        }
        private val repository = object : PlaybackRepository by unusedPlaybackDependency<PlaybackRepository>() {
            override suspend fun recordPosition(
                bookId: LibraryItemId,
                position: Duration,
                duration: Duration,
                owner: ProfileId?,
            ): AppResult<Unit> {
                assertEquals(BOOK, bookId)
                assertEquals(OWNER.profileId, owner)
                writes += position
                return AppResult.Success(Unit)
            }
        }
        private val unusedSettings = unusedPlaybackDependency<PlaybackSettingsRepository>()
        private val settings = object : PlaybackSettingsRepository by unusedSettings {
            override fun observeSettings() = flowOf(PlaybackSettings.Default)
        }
        private val history = unusedPlaybackDependency<PlaybackHistoryRepository>()
        private val controller = PlaybackController(
            SessionConnector(context, service.logger, live),
            live,
            repository,
            OpenPlaybackSessionUseCase(
                profiles,
                repository,
                unusedPlaybackDependency(),
                RenewProfileSessionUseCase(unusedPlaybackDependency()),
                RequireProfileReauthenticationUseCase(unusedPlaybackDependency()),
            ),
            profiles,
            BookChanges(
                service.sleepTimer,
                service.sessionSync,
                AutoRewindController(settings, service.clock, history, service.logger, scope.backgroundScope),
                service.resumeBaseline,
                service.resumeFreshness,
                ListeningHistoryRecorder(history),
            ),
            settings,
            history,
            service.audioOutputs,
            service.logger,
            scope.backgroundScope,
            service.mainDispatcher,
        )
        val media: MediaController get() = controller.playbackField("controller")

        init {
            fixture.player.setMediaItem(item, POSITION.inWholeMilliseconds)
            scope.backgroundScope.launch { controller.observeExistingSessions() }
            attach()
        }

        private fun attach() {
            live.publish(session)
            pump { controller.playbackField<SessionToken?>("controllerToken") == session.token }
            assertPaused()
        }

        private fun pump(until: () -> Boolean) {
            repeat(MAX_PUMPS) {
                scope.runCurrent()
                looper.idle()
                if (until()) return
                Thread.yield()
            }
            error("Media3 did not settle")
        }

        fun replaceSession() {
            val first = media
            session.release()
            session = MediaSession.Builder(context, sessionPlayer).setId("replacement").build()
            attach()
            assertNotSame(first, media)
        }

        fun reloadBook() {
            pump { fixture.player.currentMediaItem == null }
            fixture.player.setMediaItem(item, POSITION.inWholeMilliseconds)
            pump { media.currentMediaItem != null }
        }

        fun seek(position: Duration) {
            // The test timeline has no prepared seekable source. Move the service player directly,
            // then verify the very position the controller uses for transfer completion.
            fixture.player.seekTo(position.inWholeMilliseconds)
            pump { service.audioOutputs.positions.effectivePosition(media) == position }
        }

        fun pauseAgain() {
            assertNull(fixture.forwarding.handleSetPlayWhenReady(false).get())
        }

        suspend fun release(): TvTransferCheckpoint {
            val before = writes.size
            val checkpoint = assertNotNull(controller.system.releaseForTv(OWNER, BOOK) { true })
            assertEquals(listOf(POSITION), writes.drop(before))
            assertEquals(POSITION, checkpoint.position)
            assertPaused()
            return checkpoint
        }

        suspend fun acknowledge(checkpoint: TvTransferCheckpoint) {
            controller.system.finishTvTransfer(checkpoint)
            flushSessionCommands()
        }

        fun flushSessionCommands() {
            looper.idle()
            scope.runCurrent()
        }

        fun assertPaused(position: Duration = POSITION) {
            val current = assertNotNull(media.currentMediaItem)
            assertEquals(BOOK, MediaItems.bookIdOf(current))
            assertEquals(OWNER.profileId, MediaItems.ownerOf(current))
            assertFalse(media.playWhenReady)
            assertEquals(position, service.audioOutputs.positions.effectivePosition(media))
        }

        override fun close() {
            controller.playbackField<MediaController?>("controller")?.release()
            session.release()
            fixture.close()
            looper.idle()
        }
    }

    private companion object {
        const val MAX_PUMPS = 10_000
        val OWNER = PlaybackOpenOwner(ProfileId("listener"), 0L)
        val BOOK = LibraryItemId("book")
        val POSITION = 12.seconds
    }
}
