package com.example.shelfplayer.companion

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.Bundle
import android.os.RemoteException
import com.example.shelfplayer.core.common.dispatcher.ApplicationScope
import com.example.shelfplayer.core.common.dispatcher.Dispatcher
import com.example.shelfplayer.core.common.dispatcher.ShelfDispatcher
import com.example.shelfplayer.core.database.DatabaseTransactionRunner
import com.example.shelfplayer.core.database.dao.ProfileDao
import com.example.shelfplayer.core.datastore.AppSettingsDataSource
import com.example.shelfplayer.core.datastore.LinkedProfileAccess
import com.example.shelfplayer.core.model.AppError
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.auth.AuthToken
import com.example.shelfplayer.core.model.auth.SessionStatus
import com.example.shelfplayer.data.auth.LinkedAccountCredentials
import com.example.shelfplayer.data.auth.SessionTokenProvider
import com.example.shelfplayer.domain.playback.PlaybackHandover
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Optional
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
internal class CompanionLinkClient @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val profiles: ProfileDao,
    private val transaction: DatabaseTransactionRunner,
    private val settings: AppSettingsDataSource,
    private val sessionTokens: Lazy<SessionTokenProvider>,
    private val handover: Lazy<PlaybackHandover>,
    private val access: Optional<LinkedProfileAccess>,
    @param:Dispatcher(ShelfDispatcher.Io) private val io: CoroutineDispatcher,
    @param:ApplicationScope private val scope: CoroutineScope,
) : LinkedAccountCredentials {
    private val storage = context.getSharedPreferences("companion-client", Context.MODE_PRIVATE)
    private val lock = Mutex()
    private val _phase = MutableStateFlow(CompanionLinkPhase.Checking)
    val phase = _phase.asStateFlow()

    private val carToken = Binder()
    private val carPlaying = MutableStateFlow(false)

    fun reportCarPlaying(playing: Boolean) {
        carPlaying.value = playing
    }

    @Volatile private var approved: CompanionSnapshot? = null

    override fun accessFor(profileId: ProfileId): AuthToken? =
        approved?.takeIf { it.profile.profileId == profileId.value }?.access

    override suspend fun renew(profileId: ProfileId): AppResult<SessionStatus> = withContext(io) {
        lock.withLock {
            val rejected =
                accessFor(profileId) ?: return@withLock AppResult.Success(SessionStatus.ReauthenticationRequired)
            val host = savedHost() ?: return@withLock AppResult.Success(SessionStatus.ReauthenticationRequired)
            when (val result = request(host, rejected)) {
                is LinkReply.Approved -> {
                    val current = approved
                    if (current != null && result.snapshot.profile.profileId == current.profile.profileId &&
                        result.snapshot.server.baseUrl == current.server.baseUrl
                    ) {
                        approved = current.withAccess(result.snapshot.access)
                        AppResult.Success(SessionStatus.Active)
                    } else {
                        AppResult.Success(SessionStatus.ReauthenticationRequired)
                    }
                }

                LinkReply.Denied -> AppResult.Success(SessionStatus.ReauthenticationRequired)

                LinkReply.Retry -> AppResult.Failure(AppError.Network(summary = "BookWave is temporarily unavailable."))
            }
        }
    }

    /** Runs before the normal startup restore. The authorization check also covers an Auto-only cold start. */
    suspend fun start() {
        if (!access.isPresent) return
        refresh()
        // Serialize edges with the existing grant check. Its periodic snapshot also repairs a restarted host.
        scope.launch(io) {
            carPlaying.collect {
                lock.withLock {
                    playbackLink()?.let { (host, id) -> publishPlayback(host, id, carPlaying.value) }
                }
            }
        }
        scope.launch {
            while (isActive) {
                delay(RECHECK_MS)
                if (savedHost() != null) refresh()
            }
        }
    }

    private suspend fun refresh() = withContext(io) {
        lock.withLock {
            try {
                val host = savedHost()
                when (val result = host?.let { request(it) }) {
                    is LinkReply.Approved -> accept(result.snapshot)
                    LinkReply.Retry -> if (approved == null) _phase.value = CompanionLinkPhase.ImportRequired
                    LinkReply.Denied, null -> dropAuthorization()
                }
            } catch (_: IOException) {
                dropAuthorization()
            }
        }
    }

    fun hosts(): List<String> = CompanionLinkProtocol.hosts.filter { host ->
        CompanionLinkProtocol.sameSigner(context, host) && runCatching {
            context.packageManager.getActivityInfo(CompanionLinkProtocol.approval(host), 0).enabled
        }.getOrDefault(false)
    }

    suspend fun approvalIntent(host: String): Intent? = withContext(io) {
        installation()?.let {
            Intent().setComponent(CompanionLinkProtocol.approval(host)).putExtra(CompanionLinkProtocol.INSTALLATION, it)
        }
    }

    suspend fun importFrom(host: String): Boolean = withContext(io) {
        lock.withLock {
            if (host !in hosts()) return@withLock false
            val result = request(host) as? LinkReply.Approved ?: return@withLock false
            try {
                playbackLink()?.takeIf { it.first != host }?.let { (previous, id) ->
                    publishPlayback(previous, id, false)
                }
                if (!save(HOST, host)) return@withLock false
                accept(result.snapshot)
                true
            } catch (_: IOException) {
                dropAuthorization()
                false
            }
        }
    }

    private suspend fun accept(snapshot: CompanionSnapshot) {
        val profileId = ProfileId(snapshot.profile.profileId)
        val previous = approved
        if (previous != null &&
            (previous.profile.profileId != profileId.value || previous.server.baseUrl != snapshot.server.baseUrl)
        ) {
            dropAuthorization()
        }
        if (previous?.profile != snapshot.profile || previous.server != snapshot.server ||
            previous.childMode != snapshot.childMode
        ) {
            transaction {
                if (profiles.findServer(snapshot.server.serverId)?.baseUrl != snapshot.server.baseUrl) {
                    profiles.upsertServer(snapshot.server)
                }
                val existing = profiles.findProfile(profileId.value)
                profiles.upsertProfile(snapshot.profile.copy(lastUsedAt = existing?.lastUsedAt))
            }
            settings.updateChildMode(profileId) { snapshot.childMode }
            settings.setActiveProfile(profileId)
        }
        approved = snapshot
        if (access.get().profile.value != profileId) {
            check(sessionTokens.get().activate(profileId, snapshot.server.baseUrl))
            access.get().authorize(profileId)
        }
        _phase.value = CompanionLinkPhase.Linked
    }

    private suspend fun dropAuthorization() {
        val old = approved
        playbackLink()?.let { (host, id) -> publishPlayback(host, id, false) }
        carPlaying.value = false
        approved = null
        access.get().authorize(null)
        _phase.value = CompanionLinkPhase.ImportRequired
        if (old != null) handover.get().handOver(ProfileId(old.profile.profileId))
    }

    private fun playbackExtras(playing: Boolean) = Bundle().apply {
        if (playing) putBinder(CompanionLinkProtocol.CAR_PLAYBACK, carToken)
    }

    private fun publishPlayback(host: String, installation: String, playing: Boolean) {
        if (!CompanionLinkProtocol.sameSigner(context, host)) return
        callHost(host, installation, CompanionLinkProtocol.CAR_PLAYBACK, playbackExtras(playing)) { Unit }
    }

    private fun request(host: String, rejected: AuthToken? = null): LinkReply {
        if (!CompanionLinkProtocol.sameSigner(context, host)) return LinkReply.Denied
        val installation = installation() ?: return LinkReply.Retry
        val method = if (rejected == null) CompanionLinkProtocol.SESSION else CompanionLinkProtocol.RENEW
        val extras = rejected?.let { Bundle().apply { putString(CompanionLinkProtocol.REJECTED_ACCESS, it.value) } }
            ?: playbackExtras(carPlaying.value && host == savedHost() && approved != null)
        return callHost(host, installation, method, extras, ::readReply) ?: LinkReply.Retry
    }

    private fun <T> callHost(
        host: String,
        installation: String,
        method: String,
        extras: Bundle,
        decode: (Bundle?) -> T,
    ): T? {
        return try {
            val provider = context.contentResolver.acquireUnstableContentProviderClient(CompanionLinkProtocol.uri(host))
                ?: return decode(null)
            provider.use { decode(it.call(method, installation, extras)) }
        } catch (_: RemoteException) {
            null
        } catch (_: SecurityException) {
            decode(null)
        } catch (_: IllegalArgumentException) {
            decode(null)
        }
    }

    private fun readReply(response: Bundle?): LinkReply = when {
        response == null -> LinkReply.Denied
        response.getBoolean(CompanionLinkProtocol.RETRY) -> LinkReply.Retry
        else -> CompanionSnapshot.decode(response)?.let(LinkReply::Approved) ?: LinkReply.Denied
    }

    @Synchronized
    private fun installation(): String? {
        val existing = CompanionLinkProtocol.installation(storage.getString(CompanionLinkProtocol.INSTALLATION, null))
        return existing ?: UUID.randomUUID().toString().takeIf { save(CompanionLinkProtocol.INSTALLATION, it) }
    }

    // The handshake must report a failed write. The KTX edit extension discards commit's result.
    @SuppressLint("UseKtx")
    private fun save(key: String, value: String): Boolean = storage.edit().putString(key, value).commit()

    private fun savedHost(): String? = storage.getString(HOST, null)?.takeIf { it in CompanionLinkProtocol.hosts }

    fun playbackLink(): Pair<String, String>? {
        if (approved == null) return null
        val host = savedHost() ?: return null
        val id = CompanionLinkProtocol.installation(storage.getString(CompanionLinkProtocol.INSTALLATION, null))
        return id?.let { host to it }
    }

    private sealed interface LinkReply {
        class Approved(val snapshot: CompanionSnapshot) : LinkReply
        data object Denied : LinkReply
        data object Retry : LinkReply
    }

    private companion object {
        const val HOST = "host-v1"
        const val RECHECK_MS = 5_000L
    }
}

internal enum class CompanionLinkPhase { Checking, ImportRequired, Linked }
