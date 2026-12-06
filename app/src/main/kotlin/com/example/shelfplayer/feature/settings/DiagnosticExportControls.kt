package com.example.shelfplayer.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.shelfplayer.R

@Composable
internal fun DiagnosticExportControls(enabled: Boolean, actions: @Composable (DiagnosticExportScope?) -> Unit) {
    var edge by rememberSaveable { mutableStateOf<DiagnosticExportEdge?>(null) }
    var minutes by rememberSaveable { mutableStateOf("5") }
    val duration = minutes.toIntOrNull()?.takeIf { it > 0 }
    val selection = when (val selected = edge) {
        null -> DiagnosticExportScope.All
        else -> duration?.let { DiagnosticExportScope.Timed(selected, it) }
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.diag_export_time_range), style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (option in listOf(null, DiagnosticExportEdge.First, DiagnosticExportEdge.Last)) {
                val label = when (option) {
                    null -> R.string.diag_export_all
                    DiagnosticExportEdge.First -> R.string.diag_export_first
                    DiagnosticExportEdge.Last -> R.string.diag_export_last
                }
                FilterChip(
                    selected = edge == option,
                    onClick = { edge = option },
                    label = { Text(stringResource(label)) },
                    enabled = enabled,
                )
            }
        }
        if (edge != null) {
            OutlinedTextField(
                modifier = Modifier.fillMaxWidth(),
                value = minutes,
                onValueChange = { if (it.all(Char::isDigit)) minutes = it },
                label = { Text(stringResource(R.string.diag_export_minutes)) },
                singleLine = true,
                enabled = enabled,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                isError = duration == null,
                supportingText = {
                    val hint = if (duration ==
                        null
                    ) {
                        R.string.diag_export_invalid_minutes
                    } else {
                        R.string.diag_export_window_hint
                    }
                    Text(stringResource(hint))
                },
            )
        }
        actions(selection)
    }
}
