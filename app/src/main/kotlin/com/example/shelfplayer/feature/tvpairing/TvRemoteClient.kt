package com.example.shelfplayer.feature.tvpairing

import com.example.shelfplayer.BuildConfig
import com.example.shelfplayer.core.common.dispatcher.Dispatcher
import com.example.shelfplayer.core.common.dispatcher.ShelfDispatcher
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.domain.lock.ProfileLockGuard
import com.example.shelfplayer.domain.repository.LibraryRepository
import com.example.shelfplayer.domain.repository.PlaybackOpenOwner
import com.example.shelfplayer.domain.repository.ProfileRepository
import com.example.shelfplayer.domain.repository.capturePlaybackOpenOwner
import com.example.shelfplayer.playback.PlaybackController
import com.example.shelfplayer.playback.TvTransferCheckpoint
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal class TvReport(
    val away: Boolean,
    val state: TvOp,
    val book: String,
    val title: String?,
    val position: Duration,
    val length: Duration,
)

internal class TvRemoteClient @Inject constructor(
    private val local: TvRemoteNetwork,
    private val relay: TvAwayRelay,
    private val profiles: ProfileRepository,
    private val library: LibraryRepository,
    private val links: SavedTvLinks,
    private val lock: ProfileLockGuard,
    private val handoff: TvBookHandoff,
    private val playback: PlaybackController,
    @param:Dispatcher(ShelfDispatcher.Io) private val io: CoroutineDispatcher,
) {
    suspend fun request(saved: SavedTv, op: TvOp, previous: TvReport?, source: TvBookHandoff.Source?): TvReport? =
        withContext(io) {
            remoteAttempt { perform(saved, op, previous, source) }
        }

    private suspend fun perform(
        saved: SavedTv,
        op: TvOp,
        previous: TvReport?,
        source: TvBookHandoff.Source?,
    ): TvReport? {
        val owner = (profiles.capturePlaybackOpenOwner() as? AppResult.Success)?.value ?: return null
        if (!authorized(saved, owner)) return null
        val transfer = source?.takeIf { op == TvOp.Handoff && it.owner == owner && handoff.allowed(it) }
        if (op == TvOp.Handoff && transfer == null) return null
        val book = transfer?.book?.value ?: previous?.book.orEmpty()
        return execute(saved, op, book, transfer) { authorized(saved, owner) }
    }

    private suspend fun authorized(saved: SavedTv, owner: PlaybackOpenOwner) =
        !BuildConfig.BOOKWAVE_COMPANION && owner.profileId == saved.owner &&
            links.isCurrent(saved) && !lock.isActiveProfileLocked() && owner.isCurrent(profiles)

    private suspend fun execute(
        saved: SavedTv,
        op: TvOp,
        book: String,
        transfer: TvBookHandoff.Source?,
        authorized: suspend () -> Boolean,
    ): TvReport? {
        var checkpoint: TvTransferCheckpoint? = null
        val route = TvCommandRoute(authorized)
        val exchange: suspend (TvPipe) -> TvPacket? = { pipe ->
            route.guarded(pipe).request(op, book) {
                val from = transfer ?: return@request null
                checkpoint = playback.system.releaseForTv(from.owner, from.book) {
                    authorized() && handoff.allowed(from)
                }
                checkpoint?.position?.inWholeMilliseconds
            }
        }
        val direct = remoteAttempt { local.local(saved.link, route, exchange) }
        val result = direct ?: if (saved.link.away) {
            route.attempt { relay.send(saved.link, exchange) }
        } else {
            null
        }
        if (result == null || !authorized()) return null
        checkpoint?.let { playback.system.finishTvTransfer(it) }
        return report(saved, result, away = direct == null)
    }

    private suspend fun report(saved: SavedTv, result: TvPacket, away: Boolean): TvReport {
        val title = result.book.takeIf { it.isNotBlank() }?.let {
            library.observeBook(saved.owner, LibraryItemId(it)).first()?.title
        }
        return TvReport(
            away,
            result.op,
            result.book,
            title,
            result.position.milliseconds,
            result.length.milliseconds,
        )
    }
}

/** Connection attempts may fail over only before the first operation leaves the phone. */
internal class TvCommandRoute(private val authorized: suspend () -> Boolean) {
    private var submitted = false

    suspend fun attempt(use: suspend () -> TvPacket?): TvPacket? =
        if (submitted || !authorized()) null else remoteAttempt(use)

    fun guarded(pipe: TvPipe) = TvPipe({ packet ->
        if (packet.op != TvOp.Check && packet.op != TvOp.Begin) {
            submitted = true
            if (!authorized()) throw java.io.IOException("Pairing changed")
        }
        pipe.send(packet)
    }, pipe.receive)
}
