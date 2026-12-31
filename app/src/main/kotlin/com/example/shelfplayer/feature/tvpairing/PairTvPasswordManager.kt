package com.example.shelfplayer.feature.tvpairing

import android.app.Activity
import androidx.credentials.CreatePasswordRequest
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetPasswordOption
import androidx.credentials.PasswordCredential
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import java.net.URLEncoder

/** Android owns saved passwords. BookWave requests them only for a specifically selected server and account. */
internal class PairTvPasswordManager(private val activity: Activity) {
    private val manager by lazy { CredentialManager.create(activity.applicationContext) }

    suspend fun lookup(server: String, username: String): String? {
        val id = pairTvCredentialId(server, username)
        val request = GetCredentialRequest(
            credentialOptions = listOf(GetPasswordOption(allowedUserIds = setOf(id), isAutoSelectAllowed = true)),
        )
        return try {
            val credential = manager.getCredential(activity, request).credential as? PasswordCredential
            credential?.takeIf { it.id == id }?.password
        } catch (_: NoCredentialException) {
            null
        } catch (_: GetCredentialException) {
            null
        }
    }

    suspend fun save(server: String, username: String, password: String) {
        try {
            manager.createCredential(activity, CreatePasswordRequest(pairTvCredentialId(server, username), password))
        } catch (_: CreateCredentialException) {
            // A declined or unavailable password manager does not affect successful TV pairing.
        }
    }
}

internal fun pairTvCredentialId(server: String, username: String): String =
    "$server as ${URLEncoder.encode(username, Charsets.UTF_8.name())}"
