package com.example.shelfplayer.companion

import android.app.Application
import com.example.shelfplayer.core.database.entity.ProfileEntity
import com.example.shelfplayer.core.database.entity.ServerEntity
import com.example.shelfplayer.core.model.auth.AuthToken
import com.example.shelfplayer.core.model.settings.ChildCardLabel
import com.example.shelfplayer.core.model.settings.ChildCoverSize
import com.example.shelfplayer.core.model.settings.ChildModeSettings
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CompanionLinkProtocolTest {
    @Test
    fun `import preserves the exact account library grant and cover settings`() {
        val childMode = ChildModeSettings(true, ChildCoverSize.ExtraLarge, setOf(ChildCardLabel.Author))
        val access = AuthToken("fixture-access")
        val encoded = CompanionSnapshot(child, server, childMode, access).encode()
        val snapshot = assertNotNull(CompanionSnapshot.decode(encoded))
        assertEquals(child, snapshot.profile)
        assertEquals(server, snapshot.server)
        assertEquals(childMode, snapshot.childMode)
        assertEquals(access, snapshot.access)
        assertFalse(encoded.keySet().any { "refresh" in it || "password" in it })
        encoded.putString("address", "http://example.invalid")
        assertNull(CompanionSnapshot.decode(encoded))
    }

    @Test
    fun `administrators and accounts with management privileges cannot be imported`() {
        assertTrue(isCompanionListener(child))
        assertFalse(isCompanionListener(child.copy(accountType = "admin", role = "Admin")))
        assertFalse(isCompanionListener(child.copy(canUpdate = true)))
        assertFalse(isCompanionListener(child.copy(requiresReauthentication = true)))
        assertFalse(isCompanionListener(child.copy(isFixture = true)))
    }

    @Test
    fun `link identity must be a full canonical installation identifier`() {
        val canonical = "54d60612-f416-4ce7-90fa-073faa15ddfa"
        assertEquals(canonical, CompanionLinkProtocol.installation(canonical))
        assertNull(CompanionLinkProtocol.installation(canonical.uppercase()))
        assertNull(CompanionLinkProtocol.installation("1-1-1-1-1"))
        assertNull(CompanionLinkProtocol.installation(null))
    }

    private val child = ProfileEntity(
        profileId = "child",
        serverId = "server",
        remoteUserId = "remote-child",
        username = "child",
        displayName = "Child",
        role = "Listener",
        requiresReauthentication = false,
        lastUsedAt = null,
        isFixture = false,
        accessibleLibrariesJson = "[\"kids\"]",
        hasAllLibraryAccess = false,
        hasAllTagAccess = true,
        canDownload = true,
        accountType = "user",
    )
    private val server = ServerEntity(
        serverId = "server",
        displayName = "Audiobookshelf",
        baseUrl = "https://example.invalid/books",
        detectedVersion = "2.36.0",
        isFixture = false,
        lastFetchedAt = 0,
        authMethodsJson = "[]",
        capabilitiesJson = "[]",
        capabilitiesDetectedAt = null,
    )
}
