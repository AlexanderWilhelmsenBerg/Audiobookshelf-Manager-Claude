package com.example.shelfplayer.systemactions

import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.library.Book
import com.example.shelfplayer.playback.PlaybackUiState
import kotlin.time.Duration

/** A held Android Auto resume card advertises a book but has no playable queue. */
internal fun PlaybackUiState.loadedBookFor(profile: ProfileId) =
    bookId.takeIf { ownerProfileId == profile && !isResumePlaceholder }

@ConsistentCopyVisibility
internal data class SystemBookProgress private constructor(val elapsed: Duration, val total: Duration) {
    val fraction: Float get() = (elapsed / total).toFloat()
    val percent: Int get() = (fraction * PERCENT_SCALE).toInt()
    val remaining: Duration get() = total - elapsed

    companion object {
        private const val PERCENT_SCALE = 100

        fun from(position: Duration, duration: Duration): SystemBookProgress? =
            if (duration.isFinite() && duration > Duration.ZERO && position.isFinite()) {
                SystemBookProgress(position.coerceIn(Duration.ZERO, duration), duration)
            } else {
                null
            }
    }
}

internal fun Book.storedSystemProgress(): SystemBookProgress? {
    val position = progress?.position ?: Duration.ZERO
    return SystemBookProgress.from(position, progress?.duration ?: duration)
        ?: SystemBookProgress.from(position, duration)
}
