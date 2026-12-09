package com.example.shelfplayer.widget

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.shelfplayer.R
import com.example.shelfplayer.core.designsystem.theme.ShelfPlayerTheme
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.model.playback.SleepTimerMode
import com.example.shelfplayer.core.model.playback.SleepTimerState
import com.example.shelfplayer.domain.repository.PlaybackOpenOwner
import com.example.shelfplayer.domain.repository.ProfileLockRepository
import com.example.shelfplayer.domain.repository.ProfileRepository
import com.example.shelfplayer.feature.player.SleepTimerOptions
import com.example.shelfplayer.feature.player.asShortLabel
import com.example.shelfplayer.playback.PlaybackController
import com.example.shelfplayer.playback.SleepTimerController
import com.example.shelfplayer.systemactions.BookWaveAction.Command
import com.example.shelfplayer.systemactions.SystemActionDispatcher
import com.example.shelfplayer.systemactions.SystemActionIntents
import com.example.shelfplayer.systemactions.SystemActionPolicy
import com.example.shelfplayer.systemactions.SystemActionResult
import com.example.shelfplayer.systemactions.loadedBookFor
import com.example.shelfplayer.systemactions.showActionMessage
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import javax.inject.Inject

/** BW-WIDGET-01 / PLAY-008. The translucent task leaves the launcher behind the timer dialog. */
@AndroidEntryPoint
internal class WidgetSleepTimerActivity : ComponentActivity() {
    @Inject lateinit var actions: SystemActionDispatcher

    @Inject lateinit var policy: SystemActionPolicy

    @Inject lateinit var playback: PlaybackController

    @Inject lateinit var timer: SleepTimerController

    @Inject lateinit var profiles: ProfileRepository

    @Inject lateinit var locks: ProfileLockRepository

    private var applying: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val profile = SystemActionIntents.expectedProfile(intent) ?: return finish()
        lifecycleScope.launch { openPopup(profile) }
    }

    private suspend fun openPopup(profile: ProfileId) {
        val request = actions.run(Command.OpenSleepTimer, expectedProfile = profile)
        if (request !is SystemActionResult.Navigate) {
            request.showActionMessage(this)
            finish()
            return
        }

        val owner = request.owner
        playback.system.existingPlayback()
        policy.denial(owner)?.let {
            it.showActionMessage(this)
            finish()
            return
        }
        setContent {
            val current by playback.state.collectAsStateWithLifecycle()
            val timerState by timer.state.collectAsStateWithLifecycle()
            val hasBook = current.loadedBookFor(owner.profileId) != null
            ShelfPlayerTheme {
                WidgetSleepTimerPopup(
                    state = if (hasBook) timerState else SleepTimerState.Idle,
                    canStart = hasBook && current.isPlaying,
                    onSelect = { setTimer(owner, it) },
                    onDismiss = ::finish,
                )
            }
        }

        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            launch { playback.observeExistingSessions() }
            combine(profiles.observeActiveProfile(), locks.observeLockState()) { _, _ -> Unit }.collect {
                if (policy.denial(owner) != null) finish()
            }
        }
    }

    private fun setTimer(owner: PlaybackOpenOwner, mode: SleepTimerMode?) {
        if (applying?.isActive == true) return
        applying = lifecycleScope.launch {
            val result = actions.setWidgetSleepTimer(owner, mode)
            result.showActionMessage(this@WidgetSleepTimerActivity)
            if (result == SystemActionResult.Completed || result == SystemActionResult.Locked) finish()
        }
    }

    companion object {
        fun intent(context: Context, profile: ProfileId): Intent =
            SystemActionIntents.trusted(context, Command.OpenSleepTimer, profile)
                .setClass(context, WidgetSleepTimerActivity::class.java)
    }
}

@Composable
private fun WidgetSleepTimerPopup(
    state: SleepTimerState,
    canStart: Boolean,
    onSelect: (SleepTimerMode?) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        modifier = Modifier.padding(horizontal = 12.dp),
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sleep_timer_title)) },
        text = {
            if (canStart) {
                SleepTimerOptions(state, canStart, onSelect, Modifier.verticalScroll(rememberScrollState()))
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (state.isActive) {
                        Text(stringResource(R.string.sleep_timer_active, state.remaining.asShortLabel()))
                    }
                    Text(stringResource(R.string.sleep_timer_requires_playing))
                }
            }
        },
        dismissButton = if (!canStart && state.isActive) {
            { TextButton(onClick = { onSelect(null) }) { Text(stringResource(R.string.sleep_timer_off)) } }
        } else {
            null
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.sleep_timer_close)) } },
    )
}
