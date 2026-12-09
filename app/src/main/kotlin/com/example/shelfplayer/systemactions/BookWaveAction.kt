package com.example.shelfplayer.systemactions

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.service.quicksettings.TileService
import com.example.shelfplayer.core.model.LibraryItemId
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.domain.repository.PlaybackOpenOwner
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** PLAY-001 / PLAY-008 / AUTH-005. Only commands with a fixed destination or bounded timer cross Android IPC. */
internal sealed interface BookWaveAction {
    enum class Command(val path: String, val changesPlayback: Boolean = false) : BookWaveAction {
        ContinueListening("continue", true),
        Play("play", true),
        Pause("pause", true),
        TogglePlayback("toggle", true),
        SkipForward("skip-forward", true),
        SkipBack("skip-back", true),
        CancelSleepTimer("cancel-sleep-timer", true),
        OpenCurrentBook("open-current-book"),
        OpenPlayer("open-player"),
        OpenLibrary("open-library"),
        OpenSearch("open-search"),
        OpenDownloads("open-downloads"),
        OpenHistory("open-history"),
        OpenSleepSettings("open-sleep-settings"),
        OpenSleepTimer("open-sleep-timer"),
    }

    data class StartSleepTimer(val duration: Duration) : BookWaveAction
}

internal sealed interface SystemActionResult {
    data object Completed : SystemActionResult
    data object Unavailable : SystemActionResult
    data object Locked : SystemActionResult
    data object Disabled : SystemActionResult
    data object Failed : SystemActionResult
    data class Navigate(
        val command: BookWaveAction.Command,
        val owner: PlaybackOpenOwner,
        val bookId: LibraryItemId? = null,
    ) : SystemActionResult
}

/** One versioned URI allowlist. Navigation and playback never accept an item ID from an Intent. */
internal object SystemActionIntents {
    private const val AUTHORITY = "action"
    private const val VERSION = "v1"
    private const val ASSISTANT_FEATURE = "feature"
    private const val EXPECTED_PROFILE = "bookwave.action.expectedProfile"
    private const val MAX_TIMER_MINUTES = 120
    private val timerPath = Regex("/v1/start-sleep-timer/([1-9][0-9]{0,2})")

    fun trusted(context: Context, action: BookWaveAction.Command, profile: ProfileId? = null): Intent =
        Intent(Intent.ACTION_VIEW, uri(context.packageName, action), context, TrustedBookWaveActionActivity::class.java)
            .apply {
                if (profile != null) {
                    putExtra(EXPECTED_PROFILE, profile.value)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) identifier = profile.value
                }
            }

    fun expectedProfile(intent: Intent): ProfileId? =
        intent.getStringExtra(EXPECTED_PROFILE)?.takeIf(String::isNotBlank)?.let(::ProfileId)

    fun uri(packageName: String, action: BookWaveAction.Command): Uri = Uri.Builder()
        .scheme(packageName)
        .authority(AUTHORITY)
        .appendPath(VERSION)
        .appendPath(action.path)
        .build()

    fun decode(intent: Intent, packageName: String): BookWaveAction? {
        if (intent.action == TileService.ACTION_QS_TILE_PREFERENCES) {
            return BookWaveAction.Command.OpenSleepSettings
        }
        if (intent.action != Intent.ACTION_VIEW) return null
        intent.data?.let { return decodeUri(it, packageName) }
        return when (intent.getStringExtra(ASSISTANT_FEATURE)) {
            null -> BookWaveAction.Command.OpenLibrary
            "open-downloads" -> BookWaveAction.Command.OpenDownloads
            "open-search" -> BookWaveAction.Command.OpenSearch
            "open-library" -> BookWaveAction.Command.OpenLibrary
            else -> null
        }
    }

    private fun decodeUri(uri: Uri?, packageName: String): BookWaveAction? {
        if (uri == null || uri.scheme != packageName || uri.encodedAuthority != AUTHORITY) return null
        if (uri.encodedQuery != null || uri.encodedFragment != null) return null
        return uri.encodedPath?.let(::decodePath)
    }

    private fun decodePath(path: String): BookWaveAction? =
        BookWaveAction.Command.entries.firstOrNull { path == "/$VERSION/${it.path}" }
            ?: timerPath.matchEntire(path)?.groupValues?.get(1)?.toIntOrNull()
                ?.takeIf { it in 1..MAX_TIMER_MINUTES }?.let { BookWaveAction.StartSleepTimer(it.minutes) }
}
