package com.example.shelfplayer.playback

import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import com.example.shelfplayer.core.model.AppError
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.auth.SessionStatus
import com.example.shelfplayer.core.model.library.PlayableTrack
import com.example.shelfplayer.core.model.library.PlaybackSession
import com.example.shelfplayer.core.model.playback.PlaybackSettings
import com.example.shelfplayer.core.model.playback.PlaybackSpeed
import com.example.shelfplayer.domain.repository.AuthRepository
import com.example.shelfplayer.domain.repository.LibraryRepository
import com.example.shelfplayer.domain.repository.PlaybackHistoryRepository
import com.example.shelfplayer.domain.repository.PlaybackOpenOwner
import com.example.shelfplayer.domain.repository.PlaybackRepository
import com.example.shelfplayer.domain.repository.PlaybackSettingsRepository
import com.example.shelfplayer.domain.repository.ProfileRepository
import com.example.shelfplayer.domain.usecase.OpenPlaybackSessionUseCase
import com.example.shelfplayer.domain.usecase.RenewProfileSessionUseCase
import com.example.shelfplayer.domain.usecase.RequireProfileReauthenticationUseCase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

import android.os.Process
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import com.google.common.util.concurrent.ListenableFuture
import com.example.shelfplayer.core.model.playback.SessionProgress
import com.example.shelfplayer.core.model.playback.SyncOutcome
import com.example.shelfplayer.core.model.playback.SyncTrigger
import com.example.shelfplayer.domain.lock.ProfileLockGate
import com.example.shelfplayer.domain.lock.ProfileLockGuard
import org.robolectric.Robolectric

@OptIn(ExperimentalCoroutinesApi::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class PinRelockProbeTest {
    @Test fun unlockedControl() = runTest { Probe(this).use { it.exercise(false) } }

    @Test fun relockedDuringLookup() = runTest { Probe(this).use { it.exercise(true) } }

    private class Probe(private val scope: TestScope) : AutoCloseable {
        private val service = Robolectric.buildService(PlaybackService::class.java).get()
        private val fixture = PlaybackServiceCommandContinuityFixture(scope, service = service).apply {
            configurePostConnectRace()
        }
        private val profiles = service.auto.playbackField<ProfileRepository>("profiles")
        private val context = RuntimeEnvironment.getApplication()
        private val gate = ProfileLockGate(service.clock)
        private val checks = mutableListOf<Boolean>()
        private var callbackAnswer: ListenableFuture<MediaSession.MediaItemsWithStartPosition>? = null
        private var incoming: String? = null
        init {
            service.lock = ProfileLockGuard { (!gate.isUnlocked(PROFILE)).also { checks += it } }
        }
        private val delegate = fixture.libraryCallback()
        private val mediaSession = MediaLibrarySession.Builder(
            context,
            fixture.forwarding,
            object : MediaLibrarySession.Callback by delegate {
                override fun onSetMediaItems(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>,
                    startIndex: Int,
                    startPositionMs: Long,
                ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    val item = mediaItems.single()
                    incoming = "uidMatches=${controller.uid == Process.myUid()}, ready=${MediaItems.isReadyToPlay(item)}, " +
                        "profile=${MediaItems.ownerOf(item)}, generation=${item.requestMetadata.extras?.getLong(MediaItems.KEY_OPEN_PROFILE_GENERATION)}, book=${item.mediaId}"
                    return delegate.onSetMediaItems(session, controller, mediaItems, startIndex, startPositionMs)
                        .also { callbackAnswer = it }
                }
            },
        ).build()
        private val live = LivePlaybackSession().apply { publish(mediaSession) }
        private val request = CompletableDeferred<AppResult<PlaybackSession>>()
        private var opened = false
        private val sent = mutableListOf<String>()
        private val closed = mutableListOf<String>()
        private val published = mutableListOf<Pair<String, Boolean>>()
        private val repository = object : PlaybackRepository by unusedPlaybackDependency<PlaybackRepository>() {
            override suspend fun openSession(owner: PlaybackOpenOwner, bookId: LibraryItemId): AppResult<PlaybackSession> {
                assertEquals(OWNER, owner)
                assertEquals(FIRST, bookId)
                opened = true
                return request.await()
            }
        }
        private val sessions = object : TestSessionSyncRepository() {
            override suspend fun openSession(session: PlaybackSession, startedAt: Instant) = AppResult.Success(session.id)
            override suspend fun resolvePreparation(sessionId: String, installed: Boolean) {
                published += sessionId to installed
            }
            override suspend fun closeSession(sessionId: String, progress: SessionProgress, updatedAt: Instant, trigger: SyncTrigger): AppResult<SyncOutcome> {
                closed += sessionId
                return AppResult.Success(SyncOutcome.Accepted)
            }
            override suspend fun syncOpenSession(sessionId: String, progress: SessionProgress, updatedAt: Instant, trigger: SyncTrigger): AppResult<SyncOutcome> {
                sent += sessionId
                return AppResult.Success(SyncOutcome.Accepted)
            }
        }
        private val unusedSettings = unusedPlaybackDependency<PlaybackSettingsRepository>()
        private val settings = object : PlaybackSettingsRepository by unusedSettings {
            override fun observeSettings() = flowOf(PlaybackSettings.Default)
            override suspend fun speedFor(bookId: LibraryItemId) = PlaybackSpeed.Normal
        }
        private val history = playbackDependencyProxy<PlaybackHistoryRepository> { method ->
            check(method.substringBefore('-') == "record")
            Unit
        }
        private val opener = OpenPlaybackSessionUseCase(
            profiles,
            repository,
            playbackDependencyProxy<LibraryRepository> { flowOf(null) },
            RenewProfileSessionUseCase(unusedPlaybackDependency()),
            RequireProfileReauthenticationUseCase(unusedPlaybackDependency()),
        )
        private val sync = SessionSyncCoordinator(
            sessions,
            service.resumeBaseline,
            service.clock,
            service.logger,
            volumeEffects = service.volumeEffects,
            applicationScope = scope.backgroundScope,
            mainDispatcher = service.mainDispatcher,
        )
        private val changes = BookChanges(
            service.sleepTimer,
            sync,
            AutoRewindController(settings, service.clock, history, service.logger, scope.backgroundScope),
            service.resumeBaseline,
            service.resumeFreshness,
            ListeningHistoryRecorder(history),
        )
        val controller = PlaybackController(
            SessionConnector(context, service.logger, live),
            live,
            repository,
            opener,
            profiles,
            changes,
            settings,
            history,
            service.audioOutputs,
            service.logger,
            scope.backgroundScope,
            service.mainDispatcher,
        )

        val media: MediaController get() = controller.playbackField("controller")


        suspend fun exercise(relock: Boolean) {
            gate.grant(PROFILE, Duration.ZERO)
            service.setPlaybackField("session", mediaSession)
            service.sessionSync = sync
            service.bookChanges = changes
            service.playbackRepository = repository
            service.openPlaybackSession = opener
            service.playbackSettings = settings
            service.history = history
            service.resumeFreshness.attach(fixture.player)
            fixture.player.setMediaItem(MediaItems.queueFor(session(ORIGINAL), OWNER.generation).item, 12_000L)
            sync.attach(fixture.player, fixture::commandGeneration) { it.bookPosition() }
            sync.onSessionOpened(session(ORIGINAL))
            assertTrue(sync.sync(SyncTrigger.Interval))
            assertEquals(listOf(session(ORIGINAL).id), sent)
            sent.clear()
            assertEquals(PROFILE, service.auto.activeProfileId())
            assertEquals(0L, service.auto.stableActiveProfileGeneration())
            attach()
            assertTrue(media.isCommandAvailable(Player.COMMAND_SET_MEDIA_ITEM))
            assertTrue(gate.isUnlocked(PROFILE))
            val before = fixture.commandGeneration()
            val result = scope.backgroundScope.async { controller.play(FIRST) }
            scope.runCurrent()
            assertTrue(opened)
            if (relock) gate.onBackgrounded()
            assertEquals(!relock, gate.isUnlocked(PROFILE))
            request.complete(AppResult.Success(session(FIRST)))
            scope.runCurrent()
            val dispatch = result.await()
            val atDispatch = "result=$dispatch, published=$published, closed=$closed, checks=$checks"
            val looper = shadowOf(Looper.getMainLooper())
            var count = 0
            while (count++ < MAX_PUMPS && callbackAnswer?.isDone != true) {
                looper.idle()
                scope.runCurrent()
                Thread.yield()
            }
            repeat(12) {
                looper.idle()
                scope.runCurrent()
            }
            val raw = fixture.player.currentMediaItem?.mediaId
            val actualOwner = sync.playbackField<Any?>("current")?.playbackField<String>("sessionId")
            val accepted = sync.sync(SyncTrigger.Interval)
            val message = "relock=$relock, atDispatch=[$atDispatch], incoming=[$incoming], generation=${fixture.commandGeneration()} from $before, " +
                "callbackDone=${callbackAnswer?.isDone}, cancelled=${callbackAnswer?.isCancelled}, lockChecks=$checks, " +
                "raw=$raw at ${fixture.player.currentPosition}, controller=${media.currentMediaItem?.mediaId}, owner=$actualOwner, " +
                "prepared=$published, closed=$closed, sent=$sent, sync=$accepted"
            println(message)
            assertEquals(0L, service.auto.stableActiveProfileGeneration(), message)
            assertEquals(PROFILE, service.auto.activeProfileId(), message)
            assertEquals(true, callbackAnswer?.isDone, message)
            assertTrue(checks.contains(relock), message)
            assertTrue(fixture.commandGeneration() > before, message)
            assertEquals(relock, callbackAnswer?.isCancelled, message)
            if (!relock) callbackAnswer!!.get()
            val expected = if (relock) ORIGINAL else FIRST
            assertEquals(expected.value, raw, message)
            assertEquals(session(expected).id, actualOwner, message)
            assertTrue(accepted, message)
            assertEquals(listOf(session(expected).id), sent, message)
        }

        fun attach() {
            scope.backgroundScope.launch { controller.observeExistingSessions() }
            val looper = shadowOf(Looper.getMainLooper())
            var attempts = MAX_PUMPS
            while (controller.state.value.bookId == null && attempts-- > 0) {
                scope.runCurrent()
                looper.idle()
                Thread.yield()
            }
            assertEquals(ORIGINAL, controller.state.value.bookId)
        }

        override fun close() {
            controller.playbackField<MediaController?>("controller")?.release()
            mediaSession.release()
            fixture.close()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private companion object {
        const val MAX_PUMPS = 10_000
        val PROFILE = ProfileId("post-connect-profile")
        val OWNER = PlaybackOpenOwner(PROFILE, 0L)
        val ORIGINAL = LibraryItemId("original")
        val FIRST = LibraryItemId("first")
        val SECOND = LibraryItemId("second")

        fun session(book: LibraryItemId) = PlaybackSession(
            id = "session-${book.value}",
            profileId = PROFILE,
            bookId = book,
            title = "Fixture",
            author = null,
            coverUrl = null,
            startAt = 30.seconds,
            duration = 1.hours,
            tracks = listOf(PlayableTrack(0, "file:///fixture", Duration.ZERO, 1.hours, "audio/mp4", false)),
            chapters = emptyList(),
        )
    }
}
