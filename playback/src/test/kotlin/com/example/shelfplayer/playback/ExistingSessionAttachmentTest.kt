package com.example.shelfplayer.playback

import android.content.Context
import android.os.Bundle
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionToken
import androidx.test.core.app.ApplicationProvider
import com.example.shelfplayer.core.common.log.LogEvent
import com.example.shelfplayer.core.common.log.Logger
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.FutureTask
import java.util.concurrent.locks.LockSupport
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Issue #75 — a fresh phone-side controller can recover the already-live session instead of waiting for
 * the UI to issue a new playback command.
 *
 * This is a real Media3 session/controller connection under Robolectric. It deliberately does not construct
 * [PlaybackService]: the only attachable thing is [MediaSession.token], which is exactly the distinction the
 * production idle-launch guard relies on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class ExistingSessionAttachmentTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val logger = object : Logger {
        override fun log(event: LogEvent) = Unit
    }
    private val listener = object : MediaController.Listener {}

    @Test
    fun `external display owner comes from the loaded Media3 queue`() {
        val player = ExoPlayer.Builder(context).build()
        try {
            val owned = book().buildUpon().setMediaMetadata(
                book().mediaMetadata.buildUpon().setExtras(
                    Bundle().apply {
                        putString(MediaItems.KEY_OWNER_PROFILE_ID, "owner-a")
                    },
                ).build(),
            ).build()
            player.setMediaItem(owned)
            assertEquals(ProfileId("owner-a"), player.playbackUiState().ownerProfileId)
            player.setMediaItem(book())
            assertNull(player.playbackUiState().ownerProfileId)
            player.clearMediaItems()
            assertNull(player.playbackUiState().ownerProfileId)
            assertFalse(player.playWhenReady)
        } finally {
            player.release()
        }
    }

    @Test
    fun `held resume metadata is distinguishable from a loaded book`() {
        val player = ExoPlayer.Builder(context).build()
        try {
            val metadata = book().mediaMetadata.buildUpon().setExtras(
                Bundle().apply {
                    putString(MediaItems.KEY_OWNER_PROFILE_ID, "owner-a")
                    putBoolean(MediaItems.KEY_RESUME_PLACEHOLDER, true)
                },
            ).build()
            player.setMediaItem(book().buildUpon().setMediaMetadata(metadata).build())
            assertTrue(player.playbackUiState().isResumePlaceholder)
            player.setMediaItem(book())
            assertFalse(player.playbackUiState().isResumePlaceholder)
        } finally {
            player.release()
        }
    }

    @Test
    fun `fresh controller recovers the loaded book without issuing Play`() {
        val live = LivePlaybackSession()
        val player = ExoPlayer.Builder(context).build()
        val session = MediaSession.Builder(context, player).build()
        var controller: MediaController? = null
        try {
            val item = book()
            player.setMediaItem(item)
            live.publish(session.token)

            assertNull(PlaybackUiState.Idle.bookId)
            assertFalse(player.playWhenReady)

            controller = assertNotNull(connectExisting(SessionConnector(context, logger, live)))
            val recovered = controller.playbackUiState()

            assertEquals(BOOK, recovered.bookId)
            assertEquals("The Tidewatch Cycle", recovered.title)
            assertFalse(recovered.isPlaying)
            assertEquals(item.mediaId, player.currentMediaItem?.mediaId)
            assertEquals(1, player.mediaItemCount)
            assertFalse(player.playWhenReady, "attaching must observe the session, not send Play")
        } finally {
            controller?.release()
            session.release()
            player.release()
        }
    }

    @Test
    fun `in-app state keeps the book title while the session projects a sleep countdown`() {
        val live = LivePlaybackSession()
        val player = ExoPlayer.Builder(context).build()
        val session = MediaSession.Builder(context, player).build()
        var controller: MediaController? = null
        try {
            player.setMediaItem(book())
            player.replaceMediaItem(0, assertNotNull(SleepTimerMediaMetadata.project(book(), "12:34")))
            live.publish(session.token)

            val attached = assertNotNull(connectExisting(SessionConnector(context, logger, live)))
            controller = attached
            awaitMainLooper(message = "the controller must observe the projected session title") {
                attached.currentMediaItem?.mediaMetadata?.title?.toString() == "12:34"
            }

            val state = attached.playbackUiState()
            assertEquals("The Tidewatch Cycle", state.title)
            assertEquals("Marisol Holt", state.author)
            assertEquals(BOOK, state.bookId)
            assertEquals("12:34", attached.currentMediaItem?.mediaMetadata?.title?.toString())
        } finally {
            controller?.release()
            session.release()
            player.release()
        }
    }

    @Test
    fun `attached Media3 controller keeps current profile and drops old sleep overlay on replacement`() {
        val live = LivePlaybackSession()
        val player = ExoPlayer.Builder(context).build()
        val session = MediaSession.Builder(context, player).build()
        var controller: MediaController? = null
        try {
            val original = book().buildUpon()
                .setMediaMetadata(
                    book().mediaMetadata.buildUpon()
                        .setExtras(Bundle().apply { putString(MediaItems.KEY_OWNER_PROFILE_ID, "profile-a") })
                        .build(),
                ).build()
            player.setMediaItem(original)
            live.publish(session.token)

            val attached = assertNotNull(connectExisting(SessionConnector(context, logger, live)))
            controller = attached
            assertEquals(ProfileId("profile-a"), attached.playbackUiState().ownerProfileId)

            player.replaceMediaItem(0, assertNotNull(SleepTimerMediaMetadata.project(original, "08:30")))
            awaitMainLooper("the old book should project its sleep countdown") {
                attached.currentMediaItem?.mediaMetadata?.title?.toString() == "08:30"
            }
            assertEquals(ProfileId("profile-a"), attached.playbackUiState().ownerProfileId)

            val incoming = MediaItem.Builder()
                .setMediaId("new-profile-book")
                .setUri("https://books.example/api/items/new-profile-book/file/1")
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle("Incoming profile book")
                        .setIsPlayable(true)
                        .setExtras(Bundle().apply { putString(MediaItems.KEY_OWNER_PROFILE_ID, "profile-b") })
                        .build(),
                ).build()
            player.setMediaItem(incoming)
            awaitMainLooper("the same MediaSession must display the incoming profile book") {
                attached.currentMediaItem?.mediaId == "new-profile-book"
            }

            assertEquals(ProfileId("profile-b"), attached.playbackUiState().ownerProfileId)
            assertEquals("Incoming profile book", attached.playbackUiState().title)
            assertEquals(1, player.mediaItemCount)
            assertEquals(session.token, live.currentToken())
            assertFalse(player.playWhenReady, "profile replacement and timer projection must not issue Play")
        } finally {
            controller?.release()
            session.release()
            player.release()
        }
    }

    @Test
    fun `a second UI controller recovers the same live session after recreation`() {
        val live = LivePlaybackSession()
        val player = ExoPlayer.Builder(context).build()
        val session = MediaSession.Builder(context, player).build()
        var first: MediaController? = null
        var recreated: MediaController? = null
        try {
            player.setMediaItem(book())
            live.publish(session.token)
            val connector = SessionConnector(context, logger, live)

            first = assertNotNull(connectExisting(connector))
            assertEquals(BOOK, first.playbackUiState().bookId)
            first.release()
            first = null

            recreated = assertNotNull(connectExisting(connector))

            assertEquals(BOOK, recreated.playbackUiState().bookId)
            assertEquals(1, player.mediaItemCount, "reattachment must not replace the loaded queue")
            assertFalse(player.playWhenReady)
        } finally {
            first?.release()
            recreated?.release()
            session.release()
            player.release()
        }
    }

    @Test
    fun `clearing the live session removes the recovered book from UI state`() {
        val live = LivePlaybackSession()
        val player = ExoPlayer.Builder(context).build()
        val session = MediaSession.Builder(context, player).build()
        var controller: MediaController? = null
        try {
            player.setMediaItem(book())
            live.publish(session.token)
            val attached = assertNotNull(connectExisting(SessionConnector(context, logger, live)))
            controller = attached
            assertEquals(BOOK, attached.playbackUiState().bookId)

            player.clearMediaItems()
            awaitMainLooper(
                message = "the attached controller must observe the cleared session timeline",
            ) {
                attached.currentMediaItem == null
            }

            assertNull(attached.playbackUiState().bookId)
        } finally {
            controller?.release()
            session.release()
            player.release()
        }
    }

    @Test
    fun `no live token means foreground observation does not build a controller`() {
        val live = LivePlaybackSession()
        val connector = SessionConnector(context, logger, live)

        assertNull(live.currentToken())
        assertNull(connectExisting(connector))
        assertNull(live.currentToken())
    }

    @Test
    fun `a stale observed token cannot attach after the service replaces its session`() {
        val live = LivePlaybackSession()
        val firstPlayer = ExoPlayer.Builder(context).build()
        val replacementPlayer = ExoPlayer.Builder(context).build()
        var firstSession: MediaSession? = null
        var replacementSession: MediaSession? = null
        try {
            val first = MediaSession.Builder(context, firstPlayer)
                .setId("issue-75-stale")
                .build()
                .also { firstSession = it }
            val replacement = MediaSession.Builder(context, replacementPlayer)
                .setId("issue-75-replacement")
                .build()
                .also { replacementSession = it }

            live.publish(first.token)
            val stale = first.token
            live.publish(replacement.token)

            val connector = SessionConnector(context, logger, live)

            assertNull(
                connectExisting(connector, stale),
                "an Activity callback for an older session must not reconnect after replacement",
            )
            assertEquals(replacement.token, live.currentToken())
        } finally {
            replacementSession?.release()
            firstSession?.release()
            replacementPlayer.release()
            firstPlayer.release()
        }
    }

    @After
    fun drainMainLooper() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun connectExisting(connector: SessionConnector): MediaController? =
        runMedia3Connection { connector.connectExisting(listener) }

    private fun connectExisting(connector: SessionConnector, token: SessionToken): MediaController? =
        runMedia3Connection { connector.connectExisting(token, listener) }

    /**
     * Media3 posts direct-session connection work to the controller/session application looper.
     *
     * Robolectric PAUSED mode deliberately does not run that looper for us, so execute the suspending client
     * call off the test thread while this thread pumps the main looper. The bounded wait turns a broken
     * connection into a normal test failure instead of wedging the entire Gradle test worker.
     */
    private fun awaitMainLooper(message: String, condition: () -> Boolean) {
        val mainLooper = shadowOf(Looper.getMainLooper())
        var pumpsRemaining = MAX_MAIN_LOOPER_PUMPS
        while (!condition() && pumpsRemaining-- > 0) {
            mainLooper.idle()
            Thread.yield()
        }
        if (!condition()) throw AssertionError(message)
    }

    private fun <T> runMedia3Connection(block: suspend () -> T): T {
        val task = FutureTask<T> {
            runBlocking { block() }
        }
        Thread(task, "issue-75-media3-connection").apply {
            isDaemon = true
            start()
        }

        val mainLooper = shadowOf(Looper.getMainLooper())
        var pollsRemaining = MEDIA3_CONNECTION_MAX_POLLS
        while (!task.isDone && pollsRemaining-- > 0) {
            mainLooper.idle()
            // Give the background connection thread a scheduling opportunity on constrained CI profiles.
            LockSupport.parkNanos(MEDIA3_CONNECTION_POLL_NANOS)
        }
        if (!task.isDone) {
            task.cancel(true)
            throw AssertionError("Timed out connecting the test MediaController")
        }
        return task.get()
    }

    private fun book() = MediaItem.Builder()
        .setMediaId(BOOK.value)
        .setUri("https://books.example/api/items/tidewatch/file/1")
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle("The Tidewatch Cycle")
                .setArtist("Marisol Holt")
                .setIsPlayable(true)
                .build(),
        )
        .build()

    private companion object {
        const val MAX_MAIN_LOOPER_PUMPS = 10_000
        const val MEDIA3_CONNECTION_MAX_POLLS = 5_000
        const val MEDIA3_CONNECTION_POLL_NANOS = 1_000_000L
        val BOOK = LibraryItemId("tidewatch")
    }
}
