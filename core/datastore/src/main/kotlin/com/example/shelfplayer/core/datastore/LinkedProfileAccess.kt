package com.example.shelfplayer.core.datastore

import com.example.shelfplayer.core.model.ProfileId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

/** A linked install starts unauthorized in each new process, even if it remembers a profile on disk. */
class LinkedProfileAccess {
    private val authorized = MutableStateFlow<ProfileId?>(null)
    private val authorizationGeneration = AtomicLong()
    val profile = authorized.asStateFlow()
    val generation: Long get() = authorizationGeneration.get()

    @Synchronized
    fun authorize(profileId: ProfileId?) {
        if (profileId == authorized.value) return
        authorizationGeneration.incrementAndGet()
        authorized.value = profileId
        authorizationGeneration.incrementAndGet()
    }
}
