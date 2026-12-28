package com.example.shelfplayer.companion

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import com.example.shelfplayer.core.common.dispatcher.Dispatcher
import com.example.shelfplayer.core.common.dispatcher.ShelfDispatcher
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/** Platform permissions protect the component. Each call also verifies the exact caller and approved install. */
class CompanionLinkProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val app = context?.applicationContext ?: return null
        requireCompanionCaller(app)
        val installation = CompanionLinkProtocol.installation(arg) ?: return null
        val rejected = if (method == CompanionLinkProtocol.RENEW) {
            extras?.getString(CompanionLinkProtocol.REJECTED_ACCESS)
        } else {
            null
        }
        val entry = EntryPointAccessors.fromApplication(app, CompanionLinkEntryPoint::class.java)
        if (method == CompanionLinkProtocol.SESSION) {
            entry.host().reportPlayback(installation, extras?.getBinder(CompanionLinkProtocol.CAR_PLAYBACK))
        } else if (rejected == null) {
            return if (method == CompanionLinkProtocol.CAR_PLAYBACK) {
                entry.host().reportPlayback(installation, extras?.getBinder(CompanionLinkProtocol.CAR_PLAYBACK))
                Bundle.EMPTY
            } else {
                null
            }
        }
        return try {
            val result = runBlocking(entry.io()) {
                withTimeoutOrNull(CALL_TIMEOUT_MS) {
                    // Wrap a legitimate null so it stays distinguishable from a transport timeout.
                    Bundle().apply { putBundle("session", entry.host().respond(installation, rejected)) }
                }
            }
            if (result == null) CompanionLinkProtocol.retry() else result.getBundle("session")
        } catch (_: IOException) {
            CompanionLinkProtocol.retry()
        }
    }

    private fun requireCompanionCaller(app: Context) {
        val caller = CompanionLinkProtocol.COMPANION
        val expectedUid = caller in app.packageManager.getPackagesForUid(Binder.getCallingUid()).orEmpty()
        val expectedPackage = callingPackage == caller && app.packageName in CompanionLinkProtocol.hosts
        val permission = "${app.packageName}.permission.COMPANION_LINK"
        val signatureAllowed = app.checkCallingPermission(permission) == PackageManager.PERMISSION_GRANTED &&
            CompanionLinkProtocol.sameSigner(app, caller)
        if (!(expectedUid && expectedPackage && signatureAllowed)) {
            throw SecurityException("BookWave Companion caller required")
        }
    }

    override fun getType(uri: Uri): String? = null
    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    private companion object {
        const val CALL_TIMEOUT_MS = 15_000L
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface CompanionLinkEntryPoint {
    fun host(): CompanionLinkHost

    @Dispatcher(ShelfDispatcher.Io)
    fun io(): CoroutineDispatcher
}
