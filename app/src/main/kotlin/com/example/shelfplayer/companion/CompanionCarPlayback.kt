package com.example.shelfplayer.companion

import android.os.IBinder
import android.os.RemoteException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Volatile evidence from the approved Companion. Never persist a playing state across process death. */
internal class CompanionCarPlayback {
    private val audible = MutableStateFlow(false)
    val playing = audible.asStateFlow()
    private var reporter: IBinder? = null
    private var recipient: IBinder.DeathRecipient? = null

    @Synchronized
    fun update(installation: String, grant: String?, token: IBinder?) {
        if (installation != grant || reporter == token) return
        clear()
        if (token != null) {
            val death = IBinder.DeathRecipient { disconnected(token) }
            try {
                token.linkToDeath(death, 0)
                reporter = token
                recipient = death
                audible.value = true
            } catch (_: RemoteException) {
                // Companion exited before observation began.
            }
        }
    }

    @Synchronized
    private fun disconnected(token: IBinder) {
        if (reporter == token) {
            reporter = null
            recipient = null
            audible.value = false
        }
    }

    @Synchronized
    fun clear() {
        recipient?.let { reporter?.unlinkToDeath(it, 0) }
        reporter = null
        recipient = null
        audible.value = false
    }
}
