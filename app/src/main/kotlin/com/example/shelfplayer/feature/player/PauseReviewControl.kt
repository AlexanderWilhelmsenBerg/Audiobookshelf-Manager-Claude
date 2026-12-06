package com.example.shelfplayer.feature.player

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.shelfplayer.R
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.feature.settings.UnifiedDiagnosticsViewModel
import com.example.shelfplayer.playback.PauseSymptom
import com.example.shelfplayer.playback.PlaybackPauseReview
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun PauseReviewControl(owner: ProfileId, diagnostics: UnifiedDiagnosticsViewModel = hiltViewModel()) {
    val active by diagnostics.reviewOwner.collectAsStateWithLifecycle()
    if (active != owner) return
    val reviews = diagnostics.pauseReviews
    key(owner) {
        val rows by remember(owner, reviews) { reviews.forProfile(owner) }.collectAsStateWithLifecycle(emptyList())
        PauseReviewList(
            rows,
            onAnswer = { id, symptom, unexpected -> reviews.answer(owner, id, symptom, unexpected) },
            onRemove = { reviews.remove(owner, it) },
        )
    }
}

@Composable
internal fun PauseReviewList(
    rows: List<PlaybackPauseReview>,
    onAnswer: (String, PauseSymptom?, Boolean) -> Unit,
    onRemove: (String) -> Unit,
) {
    val latest = rows.firstOrNull() ?: return
    var open by rememberSaveable { mutableStateOf(false) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = rows.find { it.id == selectedId }
    TextButton(onClick = {
        selectedId = null
        open = true
    }) {
        Text(stringResource(R.string.pause_review_latest, latest.localTime()))
    }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(selected?.localTime() ?: stringResource(R.string.pause_review_title)) },
            text = {
                if (selected == null) {
                    LazyColumn {
                        items(rows, key = { it.id }) { row ->
                            TextButton(onClick = { selectedId = row.id }) {
                                Column {
                                    Text(row.localTime())
                                    Text(
                                        stringResource(row.symptom.label()),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    if (row.wasntMe) Text(stringResource(R.string.pause_review_wasnt_me))
                                }
                            }
                        }
                    }
                } else {
                    PauseAnswer(
                        row = selected,
                        onAnswer = { symptom, wasntMe -> onAnswer(selected.id, symptom, wasntMe) },
                        onRemove = {
                            onRemove(selected.id)
                            selectedId = null
                        },
                    )
                }
            },
            dismissButton = if (selected != null) {
                { TextButton(onClick = { selectedId = null }) { Text(stringResource(R.string.pause_review_title)) } }
            } else {
                null
            },
            confirmButton = {
                TextButton(onClick = { open = false }) { Text(stringResource(android.R.string.ok)) }
            },
        )
    }
}

@Composable
private fun PauseAnswer(row: PlaybackPauseReview, onAnswer: (PauseSymptom?, Boolean) -> Unit, onRemove: () -> Unit) {
    var choosing by rememberSaveable(row.id) { mutableStateOf(false) }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Text(stringResource(R.string.pause_review_question))
        TextButton(onClick = { choosing = true }) {
            Text(stringResource(row.symptom.label()))
            DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
                PauseSymptom.entries.forEach { symptom ->
                    DropdownMenuItem(
                        text = { Text(stringResource(symptom.label())) },
                        onClick = {
                            onAnswer(symptom, row.wasntMe)
                            choosing = false
                        },
                    )
                }
            }
        }
        if (row.symptom == PauseSymptom.NewProblem) Text(stringResource(R.string.pause_review_describe))
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .toggleable(row.wasntMe, role = Role.Checkbox) { onAnswer(row.symptom, it) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = row.wasntMe, onCheckedChange = null)
            Text(stringResource(R.string.pause_review_wasnt_me), Modifier.padding(start = 8.dp))
        }
        TextButton(onClick = onRemove) { Text(stringResource(R.string.pause_review_remove)) }
    }
}

private fun PlaybackPauseReview.localTime(): String = DateTimeFormatter.ofLocalizedDateTime(
    FormatStyle.SHORT,
    FormatStyle.MEDIUM,
).format(pausedAt.atZone(ZoneId.systemDefault()))

@StringRes private fun PauseSymptom?.label(): Int = when (this) {
    null -> R.string.pause_review_unanswered
    PauseSymptom.NoProblem -> R.string.pause_review_no_problem
    PauseSymptom.Skip -> R.string.pause_review_skip
    PauseSymptom.Pause -> R.string.pause_review_pause
    PauseSymptom.FocusLoss -> R.string.pause_review_focus
    PauseSymptom.RepeatedAudio -> R.string.pause_review_repeat
    PauseSymptom.SpeedChange -> R.string.pause_review_speed
    PauseSymptom.Silence -> R.string.pause_review_silence
    PauseSymptom.WrongOutput -> R.string.pause_review_output
    PauseSymptom.DidNotResume -> R.string.pause_review_no_resume
    PauseSymptom.NewProblem -> R.string.pause_review_new
}
