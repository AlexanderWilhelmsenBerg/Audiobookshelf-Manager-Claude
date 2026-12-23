package com.example.shelfplayer.feature.tvpairing

import com.example.shelfplayer.BuildConfig
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.domain.lock.ProfileLockGuard
import com.example.shelfplayer.domain.repository.LibraryRepository
import com.example.shelfplayer.domain.repository.PlaybackOpenOwner
import com.example.shelfplayer.domain.repository.ProfileRepository
import com.example.shelfplayer.domain.repository.capturePlaybackOpenOwner
import com.example.shelfplayer.domain.repository.playbackProfileChanged
import com.example.shelfplayer.playback.PlaybackController
import kotlinx.coroutines.flow.first
import java.security.MessageDigest
import javax.inject.Inject
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** PLAY-002. One book, one signed-in TV. No route or media command is addressed to another app. */
internal class TvBookHandoff @Inject constructor(
    private val profiles: ProfileRepository,
    private val library: LibraryRepository,
    private val lock: ProfileLockGuard,
    private val playback: PlaybackController,
    private val transport: TvPairingTransport,
    private val links: SavedTvLinks,
) {
    class Source(val owner: PlaybackOpenOwner, val book: LibraryItemId)

    fun currentSource(): Source? {
        val current = playback.state.value
        val generation = profiles.stableActiveProfileGeneration() ?: return null
        val profile = current.ownerProfileId ?: return null
        return current.bookId?.takeUnless { current.isResumePlaceholder || current.hasFailed }?.let {
            Source(PlaybackOpenOwner(profile, generation), it)
        }
    }

    suspend fun send(source: Source, target: TvPairingTarget): AppResult<Unit> {
        val account = account(source.owner) ?: return playbackProfileChanged()
        if (!allowed(source)) return playbackProfileChanged()
        val reference = account.reference(target.nonce, source.book)
        var releasedAt: Duration? = null
        val result = transport.sendBook(target, reference) {
            val position = playback.system.releaseForTv(source.owner, source.book) { allowed(source) }
            releasedAt = position
            position?.inWholeMilliseconds
        }
        if (result is AppResult.Success) {
            releasedAt?.let { playback.system.finishTvTransfer(source.owner, source.book, it) }
        }
        return result
    }

    suspend fun remember(target: TvPairingTarget, away: Boolean): Boolean {
        val owner = (profiles.capturePlaybackOpenOwner() as? AppResult.Success)?.value ?: return false
        val account = account(owner) ?: return false
        return transport.rememberTv(target, account.binding(target.nonce), away) { link ->
            !lock.isActiveProfileLocked() && links.save(owner, link)
        } is AppResult.Success
    }

    suspend fun listen(
        onReady: suspend (TvPairingOffer) -> Unit,
        approve: suspend (Boolean) -> Boolean,
    ): AppResult<Unit> {
        val owner =
            (profiles.capturePlaybackOpenOwner() as? AppResult.Success)?.value ?: return playbackProfileChanged()
        val account = account(owner) ?: return playbackProfileChanged()
        val pair: PairPhone = { nonce, binding, away ->
            if (MessageDigest.isEqual(account.binding(nonce), binding) && approve(away)) {
                val name = android.os.Build.MODEL.filterNot(Char::isISOControl).ifBlank { "BookWave TV" }
                TvLink.create("", name, away).takeIf { !lock.isActiveProfileLocked() && links.save(owner, it) }
            } else {
                null
            }
        }
        return transport.listenForBook(onReady, pair) { nonce, reference, checkpoint ->
            val books = library.observeAccessibleBooks(owner.profileId).first()
            val matching = books.singleOrNull { MessageDigest.isEqual(account.reference(nonce, it.id), reference) }
                ?: return@listenForBook playbackProfileChanged()
            val source = Source(owner, matching.id)
            playback.system.receiveFromPhone(owner, matching.id, { allowed(source) }) { checkpoint().milliseconds }
        }
    }

    suspend fun allowed(source: Source): Boolean =
        !BuildConfig.BOOKWAVE_COMPANION && !lock.isActiveProfileLocked() && source.owner.isCurrent(profiles) &&
            library.observeBook(source.owner.profileId, source.book).first() != null

    private suspend fun account(owner: PlaybackOpenOwner): Account? {
        if (BuildConfig.BOOKWAVE_COMPANION || lock.isActiveProfileLocked() || !owner.isCurrent(profiles)) return null
        val profile = profiles.observeActiveProfile().first()
            ?.takeIf { it.id == owner.profileId && !it.requiresReauthentication } ?: return null
        return profiles.observeServers().first().singleOrNull { it.id == profile.serverId }
            ?.let { Account(it.baseUrl, profile.username) }
    }

    private class Account(private val server: String, private val username: String) {
        fun binding(nonce: ByteArray) = tvBookReference(nonce, server, username, "")

        fun reference(nonce: ByteArray, book: LibraryItemId) = tvBookReference(nonce, server, username, book.value)
    }
}
