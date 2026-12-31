package com.example.shelfplayer.companion

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import androidx.core.net.toUri
import com.example.shelfplayer.core.database.entity.ProfileEntity
import com.example.shelfplayer.core.database.entity.ServerEntity
import com.example.shelfplayer.core.model.auth.AuthToken
import com.example.shelfplayer.core.model.settings.ChildCardLabel
import com.example.shelfplayer.core.model.settings.ChildCoverSize
import com.example.shelfplayer.core.model.settings.ChildModeSettings
import java.util.UUID

internal object CompanionLinkProtocol {
    const val COMPANION = "org.homebord.bookwave.companion"
    const val BOOKWAVE = "org.homebord.bookwave"
    const val BOOKWAVE_DEBUG = "org.homebord.bookwave.debug"
    val hosts = listOf(BOOKWAVE, BOOKWAVE_DEBUG)
    const val INSTALLATION = "installation"
    const val HOST = "bookwave_host"
    const val CAR_PLAYBACK = "car-playback-v1"
    const val SESSION = "session-v1"
    const val RENEW = "renew-v1"
    const val REJECTED_ACCESS = "rejected_access"
    const val RETRY = "retry"

    fun uri(host: String): Uri = "content://$host.companion-link".toUri()

    fun approval(host: String): ComponentName = ComponentName(host, CompanionApprovalActivity::class.java.name)

    fun sameSigner(context: Context, otherPackage: String): Boolean =
        context.packageManager.checkSignatures(context.packageName, otherPackage) == PackageManager.SIGNATURE_MATCH

    fun retry(): Bundle = Bundle().apply { putBoolean(RETRY, true) }

    fun installation(value: String?): String? = value?.takeIf {
        it.length == UUID_LENGTH && runCatching { UUID.fromString(it).toString() == it }.getOrDefault(false)
    }

    private const val UUID_LENGTH = 36
}

/** Credential bundles cross only the signature-protected endpoint. Only the profile and server rows are persisted. */
internal class CompanionSnapshot(
    val profile: ProfileEntity,
    val server: ServerEntity,
    val childMode: ChildModeSettings,
    val access: AuthToken,
) {
    fun withAccess(token: AuthToken) = CompanionSnapshot(profile, server, childMode, token)

    fun encode(): Bundle = Bundle().apply {
        putString("profile", profile.profileId)
        putString("server", server.serverId)
        putString("address", server.baseUrl)
        putString("server_name", server.displayName)
        putString("version", server.detectedVersion)
        putString("user", profile.remoteUserId)
        putString("username", profile.username)
        putString("name", profile.displayName)
        putString("role", profile.role)
        putString("type", profile.accountType)
        putString("libraries", profile.accessibleLibrariesJson)
        putBoolean("all_libraries", profile.hasAllLibraryAccess)
        putBoolean("all_tags", profile.hasAllTagAccess)
        putBoolean("download", profile.canDownload)
        putString("cover_size", childMode.coverSize.name)
        putStringArray("hidden", childMode.hiddenLabels.map { it.name }.toTypedArray())
        putString("access", access.value)
    }

    companion object {
        fun decode(bundle: Bundle): CompanionSnapshot? {
            val profileId = bundle.getString("profile").orEmpty()
            val serverId = bundle.getString("server").orEmpty()
            val address = bundle.getString("address").orEmpty()
            val username = bundle.getString("username").orEmpty()
            val access = bundle.getString("access").orEmpty()
            if (listOf(profileId, serverId, username, access).any(String::isBlank) || !address.startsWith("https://")) {
                return null
            }
            return CompanionSnapshot(
                profile = ProfileEntity(
                    profileId = profileId,
                    serverId = serverId,
                    remoteUserId = bundle.getString("user"),
                    username = username,
                    displayName = bundle.getString("name") ?: username,
                    role = bundle.getString("role").orEmpty(),
                    requiresReauthentication = false,
                    lastUsedAt = null,
                    isFixture = false,
                    accessibleLibrariesJson = bundle.getString("libraries") ?: "[]",
                    hasAllLibraryAccess = bundle.getBoolean("all_libraries"),
                    hasAllTagAccess = bundle.getBoolean("all_tags"),
                    canDownload = bundle.getBoolean("download"),
                    accountType = bundle.getString("type").orEmpty(),
                ),
                server = ServerEntity(
                    serverId = serverId,
                    displayName = bundle.getString("server_name").orEmpty(),
                    baseUrl = address,
                    detectedVersion = bundle.getString("version"),
                    isFixture = false,
                    lastFetchedAt = 0,
                    authMethodsJson = "[]",
                    capabilitiesJson = "[]",
                    capabilitiesDetectedAt = null,
                ),
                childMode = ChildModeSettings(
                    enabled = true,
                    coverSize = ChildCoverSize.entries.firstOrNull { it.name == bundle.getString("cover_size") }
                        ?: ChildCoverSize.Large,
                    hiddenLabels = ChildCardLabel.entries.filter {
                        it.name in bundle.getStringArray("hidden").orEmpty()
                    }
                        .toSet(),
                ),
                access = AuthToken(access),
            )
        }
    }
}
