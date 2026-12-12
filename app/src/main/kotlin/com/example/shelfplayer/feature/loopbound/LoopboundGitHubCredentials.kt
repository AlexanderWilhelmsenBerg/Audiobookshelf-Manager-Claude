package com.example.shelfplayer.feature.loopbound

import android.content.Context
import android.util.AtomicFile
import com.example.shelfplayer.core.common.dispatcher.Dispatcher
import com.example.shelfplayer.core.common.dispatcher.ShelfDispatcher
import com.example.shelfplayer.core.common.time.AppClock
import com.example.shelfplayer.core.datastore.security.KeystoreTokenCipher
import com.example.shelfplayer.core.datastore.security.TokenCipher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
internal class LoopboundGitHubCredentials @Inject constructor(
    @ApplicationContext context: Context,
    @param:Dispatcher(ShelfDispatcher.Io) private val io: CoroutineDispatcher,
    private val clock: AppClock,
) {
    private val auth = LoopboundGitHubDeviceAuth(LOOPBOUND_GITHUB_APP_CLIENT_ID)
    private val store = LoopboundGitHubSessionStore(
        AtomicFile(File(context.noBackupFilesDir, "loopbound-github-session.bin")),
        KeystoreTokenCipher("bookwave.loopbound.github.v1"),
    )
    private val sessionLock = Mutex()

    val available: Boolean get() = LOOPBOUND_GITHUB_APP_CLIENT_ID.isNotBlank()

    suspend fun start(): LoopboundDeviceCode = runInterruptible(io) { auth.start() }

    suspend fun poll(code: LoopboundDeviceCode): LoopboundDevicePoll = runInterruptible(io) {
        auth.poll(code, clock.now())
    }

    suspend fun hasSession(): Boolean = sessionLock.withLock {
        withContext(io) { store.read()?.refreshExpiresAt?.isAfter(clock.now()) == true }
    }

    suspend fun save(session: LoopboundGitHubSession) = sessionLock.withLock {
        withContext(io) { store.write(session) }
    }

    suspend fun signOut() = sessionLock.withLock {
        withContext(io) { store.clear() }
    }

    suspend fun accessToken(): String = sessionLock.withLock {
        withContext(io) {
            val session = store.read() ?: throw LoopboundGitHubReauthorization()
            val now = clock.now()
            if (session.accessExpiresAt.isAfter(now.plusSeconds(RENEW_EARLY_SECONDS))) {
                session.access
            } else {
                renew(session, now)
            }
        }
    }

    private suspend fun renew(session: LoopboundGitHubSession, now: Instant): String {
        if (!session.refreshExpiresAt.isAfter(now)) throw LoopboundGitHubReauthorization()
        // GitHub invalidates the old refresh credential as soon as it rotates. Commit the new one
        // even when the listener leaves About during the bounded network request.
        return withContext(NonCancellable) {
            val updated = auth.refresh(session.refresh, now)
            store.write(updated)
            updated.access
        }
    }

    private companion object {
        const val RENEW_EARLY_SECONDS = 30L
    }
}

internal class LoopboundGitHubSessionStore(private val file: AtomicFile, private val cipher: TokenCipher) {
    fun read(): LoopboundGitHubSession? {
        val ciphertext = try {
            file.readFully()
        } catch (_: FileNotFoundException) {
            return null
        }
        val decoded = cipher.decrypt(ciphertext)
        if (decoded == null) {
            clear()
            return null
        }
        return try {
            val json = JSONObject(decoded)
            val access = json.getString("access")
            val refresh = json.getString("refresh")
            if (!validGitHubSessionTokens(access, refresh)) return null
            LoopboundGitHubSession(
                access,
                refresh,
                Instant.ofEpochMilli(json.getLong("accessExpiresAt")),
                Instant.ofEpochMilli(json.getLong("refreshExpiresAt")),
            )
        } catch (_: JSONException) {
            null
        }
    }

    fun write(session: LoopboundGitHubSession) {
        val value = JSONObject()
            .put("access", session.access)
            .put("refresh", session.refresh)
            .put("accessExpiresAt", session.accessExpiresAt.toEpochMilli())
            .put("refreshExpiresAt", session.refreshExpiresAt.toEpochMilli())
        val encrypted = cipher.encrypt(value.toString())
        val output = file.startWrite()
        try {
            output.write(encrypted)
            file.finishWrite(output)
        } catch (error: IOException) {
            file.failWrite(output)
            throw error
        }
    }

    fun clear() {
        file.delete()
        cipher.clear()
    }
}
