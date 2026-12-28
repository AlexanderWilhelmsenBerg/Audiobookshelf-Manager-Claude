package com.example.shelfplayer.feature.player

import androidx.compose.runtime.Immutable
import com.example.shelfplayer.core.model.playback.AudioOutput
import com.example.shelfplayer.core.model.playback.AudioOutputLockStatus
import com.example.shelfplayer.core.model.playback.AudioOutputPresentation
import com.example.shelfplayer.core.model.playback.BluetoothIdentityCapability
import com.example.shelfplayer.core.model.playback.SkipIntervals
import kotlin.time.Duration

/**
 * PRODUCT_SPEC PLAY-007 — the skip buttons: how far they go, and what they call.
 *
 * The interval travels with the callbacks because the two must not disagree. A button labelled from one
 * value and wired to another is the bug this bundle makes unrepresentable — and it is the bug a configurable
 * interval invites, because the label and the action are read from different places in the tree.
 */
@Immutable
data class SkipControls(val intervals: SkipIntervals, val onBack: () -> Unit, val onForward: () -> Unit) {
    companion object {
        /** For a preview or a test that is not exercising the skips. */
        val Inert = SkipControls(SkipIntervals.Default, onBack = {}, onForward = {})
    }
}

/**
 * PRODUCT_SPEC PLAY-002 — the outputs this book can be sent to, and the callback that sends it.
 *
 * The same bundling as [SkipControls] and for the same reason: the list and the action that acts on it must
 * not be able to disagree, and a screen or a preview names one object rather than two.
 */
@Immutable
data class OutputControls(
    val outputs: List<AudioOutput>,
    /**
     * PRODUCT_SPEC PLAY-002 — the chosen endpoint id. Car and Automatic both have `null` ids.
     *
     * [presentation] distinguishes Car from Automatic and supplies the measured route. This legacy id
     * remains for older consumers and previews.
     */
    val selectedId: String?,
    val onSelect: (String?) -> Unit,
    val lockStatus: AudioOutputLockStatus? = null,
    val canKeepAudioHere: Boolean = false,
    val onKeepAudioHere: () -> Boolean = { false },
    val onReleaseLock: () -> Unit = {},
    val presentation: AudioOutputPresentation? = null,
    val onSelectCar: () -> Unit = {},
    val identityCapability: BluetoothIdentityCapability = BluetoothIdentityCapability.Unsupported,
    val onRefreshIdentityAccess: () -> Unit = {},
    val headsetPlayAvailable: Boolean = false,
    val onPlayInHeadset: () -> Unit = {},
) {
    companion object {
        /** For a preview, or a test not exercising the chooser. */
        val Inert = OutputControls(outputs = emptyList(), selectedId = null, onSelect = {})
    }
}

/**
 * What the full player can do, as one parameter.
 *
 * The same shape `HomeActions` uses, and for the same reason: the screen had grown past the parameter
 * limit one callback at a time, and every new control would push it further. Bundling them also means a
 * preview or a test names one object rather than seven no-op lambdas.
 *
 * `@Immutable` so Compose can skip the player when only the playback state changed — the callbacks are
 * method references on a view model that outlives every recomposition.
 */
@Immutable
data class PlayerActions(
    val onTogglePlayPause: () -> Unit,
    val onSeekTo: (Duration) -> Unit,
    /** PRODUCT_SPEC PLAY-007 — opens the speed chooser. */
    val onOpenSpeed: () -> Unit,
    val onOpenSleepTimer: () -> Unit,
    val onOpenChapters: () -> Unit,
    /** PRODUCT_SPEC PLAY-003 — opens the history pane. */
    val onOpenHistory: () -> Unit = {},
    /** PRODUCT_SPEC 11.1 — opens the bookmark list. */
    val onOpenBookmarks: () -> Unit = {},
    /** PRODUCT_SPEC 11.1 — keeps the current position from the player's lower-priority bookmark actions. */
    val onAddBookmark: () -> Unit = {},
    val onCollapse: () -> Unit,
    /** PRODUCT_SPEC PLAY-001 — what the listener presses when playback stopped on an error. */
    val onRetry: () -> Unit = {},
)
