package com.example.shelfplayer.feature.loopbound

import android.util.AtomicFile
import com.example.shelfplayer.core.datastore.security.TokenCipher
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LoopboundGitHubSessionStoreTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun restoresTheEncryptedSessionAndClearsItOnSignOut() {
        val path = temporary.newFolder().resolve("session")
        val cipher = TestCipher()
        val now = Instant.parse("2026-12-12T20:00:00Z")
        val session = LoopboundGitHubSession("ghu_fixture", "ghr_fixture", now, now.plusSeconds(600))
        LoopboundGitHubSessionStore(AtomicFile(path), cipher).write(session)

        assertFalse(path.readText().contains(session.refresh))
        val reloaded = LoopboundGitHubSessionStore(AtomicFile(path), cipher)
        val restored = assertNotNull(reloaded.read())
        assertEquals(session.access, restored.access)
        assertEquals(session.refresh, restored.refresh)
        assertEquals(session.accessExpiresAt, restored.accessExpiresAt)
        assertEquals(session.refreshExpiresAt, restored.refreshExpiresAt)

        reloaded.clear()
        assertNull(reloaded.read())
        assertTrue(cipher.cleared)
    }

    @Test
    fun anUndecryptableCredentialRequiresSignIn() {
        val path = temporary.newFile()
        val cipher = TestCipher().apply { clear() }
        assertNull(LoopboundGitHubSessionStore(AtomicFile(path), cipher).read())
        assertFalse(path.exists())
    }

    private class TestCipher : TokenCipher {
        var cleared = false
            private set

        override fun encrypt(plaintext: String): ByteArray = plaintext.reversed().toByteArray()

        override fun decrypt(encrypted: ByteArray): String? =
            encrypted.decodeToString().reversed().takeUnless { cleared }

        override fun clear() {
            cleared = true
        }
    }
}
