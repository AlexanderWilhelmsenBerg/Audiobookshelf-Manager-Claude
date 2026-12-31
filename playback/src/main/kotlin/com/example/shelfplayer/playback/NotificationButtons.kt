package com.example.shelfplayer.playback

import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.SessionCommand
import com.example.shelfplayer.core.model.playback.SleepTimerState
import kotlin.time.Duration

/**
 * PRODUCT_SPEC PLAY-001 / PLAY-007 — what the media notification's two side buttons are.
 *
 * ### Why they are ours rather than Media3's
 *
 * Left to itself `DefaultMediaNotificationProvider` fills the slots either side of play/pause with **skip to
 * previous** and **skip to next**. On a playlist of songs that is right. On a book — which since ADR-0016 is
 * a *single* timeline window — "previous" has nowhere to go, so Media3 seeks to zero: a device run found
 * that pressing it **restarted a thirty-four-hour book**. That is a data-loss-shaped bug for a listener who
 * then lets it play (product priority 2), and there is no undo on a notification.
 *
 * So the app puts its own buttons in those slots. `CommandButton.SLOT_BACK` and `SLOT_FORWARD` are exactly
 * the supported mechanism: the provider takes the first enabled preference declaring each slot and uses it
 * *instead of* the default, so replacing them is a matter of publishing preferences rather than of
 * subclassing anything.
 *
 * They carry a **session** command rather than a player command deliberately — the provider filters its
 * incoming preferences down to enabled custom-session-command buttons, so a button wired to
 * `COMMAND_SEEK_BACK` would be dropped and the default restored.
 *
 * ### The icons
 *
 * Media3's numbered glyphs have the number drawn into them. Same rule as the in-app buttons (`SkipIcons`):
 * the numbered glyph when it tells the truth, a plain arrow when it would not. A button reading "30" that
 * jumps forty-five seconds is worse than one with no number, because nothing tells the user to distrust it.
 * The seconds are always in the display name, which is what a screen reader announces.
 */
internal object NotificationButtons {

    /** The notification's back button; jumps by the configured interval rather than to the previous item. */
    const val ACTION_SKIP_BACK = "com.example.shelfplayer.playback.SKIP_BACK"

    /** The notification's forward button. */
    const val ACTION_SKIP_FORWARD = "com.example.shelfplayer.playback.SKIP_FORWARD"

    /** PRODUCT_SPEC PLAY-008 — the notification action that extends a running sleep timer. */
    const val ACTION_EXTEND_SLEEP_TIMER = "com.example.shelfplayer.playback.EXTEND_SLEEP_TIMER"

    /**
     * PRODUCT_SPEC 11.1 — "expose custom commands for bookmark": marks the current position.
     *
     * A **session** command, like the three above, because that is the only kind a car or a headset can
     * send and the only kind the notification provider will render. It carries no arguments: the position
     * is whatever the player is at, which is the whole point — a listener reaching for a button while
     * driving is marking *now*, and a command that needed a position could only be sent by something with
     * a screen.
     */
    const val ACTION_ADD_BOOKMARK = "com.example.shelfplayer.playback.ADD_BOOKMARK"

    /**
     * PRODUCT_SPEC PLAY-002 — *put the book in the car*, for the Android Auto player screen.
     *
     * The two output actions live here with the notification's own because that is what they have to be.
     * Android Auto reads its player buttons from the legacy `PlaybackStateCompat`, which Media3 builds from
     * the session's **global** media button preferences: `setMediaButtonPreferences(ControllerInfo, …)` only
     * reaches the legacy state for the media-notification controller, so there is no per-controller set that
     * gives the car a button the notification does not also get. That is a consequence rather than a design —
     * see ADR-0027's second amendment — and both buttons are harmless in the notification, where they do the
     * same thing.
     *
     * They replace one button that stepped through every connected output, phone speaker included. See
     * `AudioOutputRoles` for why naming the two destinations a driver actually means is better than a cycle
     * whose next stop they cannot see, and ADR-0027's third amendment for what a device run found.
     */
    const val ACTION_SELECT_CAR_OUTPUT = "com.example.shelfplayer.playback.SELECT_CAR_OUTPUT"

    /**
     * The same Car command while the route is positively known to be the car.
     *
     * Issue #34: some Android Auto hosts appear to cache a custom action's icon under its action id. The
     * inactive id above remains the long-lived compatibility id; the active id gives the host a new identity
     * to render when the selected-state glyph changes. All Car ids are granted and handled together so a cached
     * host can safely send either one.
     */
    const val ACTION_SELECT_CAR_OUTPUT_ACTIVE = "com.example.shelfplayer.playback.SELECT_CAR_OUTPUT_ACTIVE"

    const val ACTION_SELECT_CAR_OUTPUT_COMPANION = "bookwave.playback.select_car.companion.v1"
    const val ACTION_SELECT_CAR_OUTPUT_COMPANION_ACTIVE = "bookwave.playback.select_car.companion.active.v1"

    /** Every Car identity a host may legitimately send, including a cached inactive layout. */
    val carOutputActions: Set<String> = CarOutputAction.entries.map { it.command }.toSet()

    /**
     * PRODUCT_SPEC PLAY-002 — *put the book back in my ears*, and step between headsets if there are two.
     *
     * A cycle rather than a list for the reason a custom action always is: it sends a session command and
     * cannot open one. The ambiguity a cycle costs is bounded here in a way the old whole-list cycle's was
     * not — every stop is something the listener is wearing, and the button's own name says which.
     */
    const val ACTION_PLAY_IN_HEADSET = "bookwave.playback.play_in_headset.v1"
    const val ACTION_CYCLE_HEADSET_OUTPUT = "com.example.shelfplayer.playback.CYCLE_HEADSET_OUTPUT"

    /**
     * The active sleep timer's media action, or no action while the timer is idle.
     *
     * Media3 1.11 requires a [CommandButton] to carry exactly one session or player command. Keeping the
     * binding next to the active-state guard makes it impossible to publish a visible timer button that has
     * no command behind it. [displayName] is evaluated only for an active timer so callers do not have to
     * manufacture a countdown label for [SleepTimerState.Idle].
     */
    @OptIn(UnstableApi::class)
    fun sleepTimerButton(timer: SleepTimerState, displayName: (Duration) -> CharSequence): CommandButton? {
        if (!timer.isActive) return null
        return CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setCustomIconResId(R.drawable.ic_sleep_timer)
            .setDisplayName(displayName(timer.remaining))
            .setSessionCommand(SessionCommand(ACTION_EXTEND_SLEEP_TIMER, Bundle.EMPTY))
            .setSlots(CommandButton.SLOT_FORWARD, CommandButton.SLOT_OVERFLOW)
            .setEnabled(true)
            .build()
    }

    fun backIcon(interval: Duration): Int = when (interval.inWholeSeconds) {
        FIVE -> CommandButton.ICON_SKIP_BACK_5
        TEN -> CommandButton.ICON_SKIP_BACK_10
        FIFTEEN -> CommandButton.ICON_SKIP_BACK_15
        THIRTY -> CommandButton.ICON_SKIP_BACK_30
        else -> CommandButton.ICON_SKIP_BACK
    }

    fun forwardIcon(interval: Duration): Int = when (interval.inWholeSeconds) {
        FIVE -> CommandButton.ICON_SKIP_FORWARD_5
        TEN -> CommandButton.ICON_SKIP_FORWARD_10
        FIFTEEN -> CommandButton.ICON_SKIP_FORWARD_15
        THIRTY -> CommandButton.ICON_SKIP_FORWARD_30
        else -> CommandButton.ICON_SKIP_FORWARD
    }

    private const val FIVE = 5L
    private const val TEN = 10L
    private const val FIFTEEN = 15L
    private const val THIRTY = 30L
}
