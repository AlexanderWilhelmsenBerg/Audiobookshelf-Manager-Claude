package com.example.shelfplayer.tvpairing

import android.content.Context
import android.content.res.Configuration
import com.example.shelfplayer.BuildConfig
import com.example.shelfplayer.core.common.dispatcher.Dispatcher
import com.example.shelfplayer.core.common.dispatcher.ShelfDispatcher
import com.example.shelfplayer.core.datastore.security.TokenCipher
import com.example.shelfplayer.core.datastore.security.commitReplacing
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.domain.repository.PlaybackOpenOwner
import com.example.shelfplayer.domain.repository.ProfileRepository
import com.example.shelfplayer.feature.tvpairing.SavedTv
import com.example.shelfplayer.feature.tvpairing.SavedTvLinks
import com.example.shelfplayer.feature.tvpairing.TvLink
import com.example.shelfplayer.feature.tvpairing.readTvLink
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
internal interface SavedTvLinksModule {
    @Binds
    fun bindSavedTvLinks(impl: EncryptedSavedTvLinks): SavedTvLinks
}

/** AUTH-003. One revocable peer per profile. Only Keystore-wrapped bytes enter the no-backup directory. */
@Singleton
internal class EncryptedSavedTvLinks @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:Dispatcher(ShelfDispatcher.Io) private val io: CoroutineDispatcher,
    private val profiles: ProfileRepository,
    private val cipher: TokenCipher,
) : SavedTvLinks {
    private val receiver = context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK ==
        Configuration.UI_MODE_TYPE_TELEVISION
    private val revision = MutableStateFlow(0L)
    private val mutex = Mutex()
    private val directory = File(context.noBackupFilesDir, "tv-links-v1")

    private val eligible = profiles.observeActiveProfile().map {
        it?.takeUnless { profile -> profile.requiresReauthentication || BuildConfig.BOOKWAVE_COMPANION }?.id
    }

    override val active = combine(eligible, revision) { id, _ -> id?.let { load(it) } }
        .distinctUntilChangedBy { it?.link?.topic }.flowOn(io)

    override suspend fun isCurrent(saved: SavedTv) = active.first()?.link?.topic == saved.link.topic

    override suspend fun save(owner: PlaybackOpenOwner, link: TvLink): Boolean = withContext(io) {
        mutex.withLock {
            if (!owner.isCurrent(profiles) || eligible.first() != owner.profileId) return@withLock false
            val target = file(owner.profileId)
            val bytes = cipher.encrypt(link.encode(owner.profileId.value, receiver))
            directory.mkdirs()
            val pending = File(directory, "pending")
            try {
                pending.outputStream().use { stream ->
                    stream.write(bytes)
                    stream.fd.sync()
                }
                pending.commitReplacing(target)
            } finally {
                pending.delete()
            }
            revision.update { it + 1 }
            true
        }
    }

    override suspend fun forget(saved: SavedTv) = withContext(io) {
        mutex.withLock {
            if (read(saved.owner)?.link?.topic == saved.link.topic) {
                file(saved.owner).delete()
                revision.update { it + 1 }
            }
        }
    }

    override suspend fun pruneRemovedProfiles() {
        withContext(io) {
            profiles.observeProfiles().collect { profiles ->
                val keep = profiles.map { file(it.id).name }.toSet()
                mutex.withLock {
                    directory.listFiles()?.filter { it.name.endsWith(".link") && it.name !in keep }
                        ?.forEach { it.delete() }
                }
            }
        }
    }

    private suspend fun load(id: ProfileId) = mutex.withLock { read(id) }

    private fun read(id: ProfileId): SavedTv? = try {
        cipher.decrypt(file(id).readBytes())?.let { readTvLink(it, id.value, receiver) }?.let { SavedTv(id, it) }
    } catch (_: IOException) {
        null
    }

    private fun file(id: ProfileId): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(id.value.toByteArray())
        val name = Base64.getUrlEncoder().withoutPadding().encodeToString(hash)
        return File(directory, "$name.link")
    }
}
