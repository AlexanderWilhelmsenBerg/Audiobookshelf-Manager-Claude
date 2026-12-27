package com.example.shelfplayer.companion

import android.content.Context
import com.example.shelfplayer.BuildConfig
import com.example.shelfplayer.playback.PairedPlaybackIdentity
import com.example.shelfplayer.playback.PairedPlaybackPeer
import dagger.Binds
import dagger.Lazy
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject

internal class CompanionPlaybackIdentity @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val host: Lazy<CompanionLinkHost>,
    private val client: Lazy<CompanionLinkClient>,
) : PairedPlaybackIdentity {
    override val isCompanion: Boolean get() = BuildConfig.BOOKWAVE_COMPANION

    override val companionPlaying get() = if (isCompanion) null else host.get().companionPlaying

    override fun reportCarPlaying(playing: Boolean) {
        if (isCompanion) client.get().reportCarPlaying(playing)
    }

    override fun peer(): PairedPlaybackPeer? {
        val link = if (isCompanion) {
            client.get().playbackLink()
        } else {
            host.get().playbackInstallation()?.let { CompanionLinkProtocol.COMPANION to it }
        } ?: return null
        if (!CompanionLinkProtocol.sameSigner(context, link.first)) return null
        return PairedPlaybackPeer(link.first, link.second)
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal interface CompanionPlaybackBindings {
    @Binds
    fun identity(implementation: CompanionPlaybackIdentity): PairedPlaybackIdentity
}
