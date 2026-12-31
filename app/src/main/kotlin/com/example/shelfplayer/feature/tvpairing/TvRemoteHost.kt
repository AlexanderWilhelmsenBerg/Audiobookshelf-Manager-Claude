package com.example.shelfplayer.feature.tvpairing

import com.example.shelfplayer.core.common.dispatcher.ApplicationScope
import com.example.shelfplayer.core.common.dispatcher.Dispatcher
import com.example.shelfplayer.core.common.dispatcher.ShelfDispatcher
import com.example.shelfplayer.lock.ProcessLockWatcher
import com.example.shelfplayer.playback.LivePlaybackSession
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** Never start a service to wait for commands. Availability follows the visible TV or a live Media3 session. */
@Singleton
internal class TvRemoteHost @Inject constructor(
    @param:ApplicationScope private val scope: CoroutineScope,
    @param:Dispatcher(ShelfDispatcher.Io) private val io: CoroutineDispatcher,
    private val foreground: ProcessLockWatcher,
    private val session: LivePlaybackSession,
    private val links: SavedTvLinks,
    private val remote: TvRemoteSession,
    private val local: TvRemoteNetwork,
    private val relay: TvAwayRelay,
) {
    fun start() {
        scope.launch(io) {
            combine(foreground.visible, session.available, links.active) { visible, available, saved ->
                saved?.takeIf { visible || available }
            }.distinctUntilChangedBy { it?.link?.topic }.collectLatest { saved ->
                if (saved != null) listen(saved)
            }
        }
    }

    private suspend fun listen(saved: SavedTv) = coroutineScope {
        val receive: suspend (TvPipe, TvPacket) -> Unit = { pipe, hello -> remote.handle(saved, pipe, hello) }
        launch { reconnect { local.serve(saved.link, receive) } }
        if (saved.link.away) launch { reconnect { relay.listen(saved.link, receive) } }
    }

    private suspend fun reconnect(listen: suspend () -> Unit) {
        var backoff = INITIAL_RETRY
        while (currentCoroutineContext().isActive) {
            remoteAttempt { listen() }
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(MAX_RETRY)
        }
    }

    private companion object {
        const val INITIAL_RETRY = 2_000L
        const val MAX_RETRY = 30_000L
    }
}
