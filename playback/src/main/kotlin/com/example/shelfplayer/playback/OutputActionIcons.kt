package com.example.shelfplayer.playback

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes

/** Hosts may cache glyphs by command. Keep each glyph, spoken label and command together. */
internal enum class CarOutputAction(
    val command: String,
    @param:DrawableRes val icon: Int,
    @param:StringRes val label: Int,
) {
    Available(
        NotificationButtons.ACTION_SELECT_CAR_OUTPUT,
        R.drawable.ic_car_output,
        R.string.player_car_action,
    ),
    Active(
        NotificationButtons.ACTION_SELECT_CAR_OUTPUT_ACTIVE,
        R.drawable.ic_car_output_active,
        R.string.player_car_action_active,
    ),
    CompanionPlaying(
        NotificationButtons.ACTION_SELECT_CAR_OUTPUT_COMPANION,
        R.drawable.ic_car_output_companion,
        R.string.player_car_action_companion,
    ),
    ActiveWithCompanion(
        NotificationButtons.ACTION_SELECT_CAR_OUTPUT_COMPANION_ACTIVE,
        R.drawable.ic_car_output_companion_active,
        R.string.player_car_action_companion_active,
    ),
}

/**
 * PRODUCT_SPEC PLAY-002 — which output glyphs to publish.
 *
 * ADR-0029 §8: the lit variant is the only way the car's player can say where the audio is going, because
 * the host draws the title, the byline and these two icons and nothing else the app supplies.
 *
 * ### Why this is a named function rather than two `if`s at the call site
 *
 * It was two `if`s at the call site, and they **vanished in a revert without anything failing**. The
 * drawables were still there, `OutputButtons.onCar`/`onHeadset` still computed the state, the build was
 * green, and the feature was dead — a review caught it by searching for callers of the resources. That is
 * `docs/risks.md` R-100's shape exactly: an edit that no longer applies looks identical to one that does.
 *
 * A function with a test is what makes the wiring assertable. `OutputActionIconsTest` fails if either
 * mapping is inverted or dropped, which is the failure the call site could not express.
 */
internal object OutputActionIcons {

    /** Bars above the car indicate Companion playback. The underline still belongs to BookWave. */
    fun car(state: OutputButtons): CarOutputAction = when {
        state.companionPlaying && state.onCar -> CarOutputAction.ActiveWithCompanion
        state.companionPlaying -> CarOutputAction.CompanionPlaying
        state.onCar -> CarOutputAction.Active
        else -> CarOutputAction.Available
    }

    /** Lit when the book is coming out of a headset, held or chosen. */
    fun headset(state: OutputButtons): Int = when {
        state.headsetPlayAvailable && state.onHeadset -> R.drawable.ic_headset_output_play_active
        state.headsetPlayAvailable -> R.drawable.ic_headset_output_play
        state.onHeadset -> R.drawable.ic_headset_output_active
        else -> R.drawable.ic_headset_output
    }
}
