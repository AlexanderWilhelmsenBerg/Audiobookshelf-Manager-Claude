package com.example.shelfplayer.companion

import com.example.shelfplayer.core.datastore.LinkedProfileAccess
import com.example.shelfplayer.data.auth.LinkedAccountCredentials
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
internal interface CompanionBindings {
    @Binds
    fun credentials(client: CompanionLinkClient): LinkedAccountCredentials

    companion object {
        @Provides
        @Singleton
        fun access(): LinkedProfileAccess = LinkedProfileAccess()
    }
}
