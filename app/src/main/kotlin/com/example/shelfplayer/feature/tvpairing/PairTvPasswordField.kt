package com.example.shelfplayer.feature.tvpairing

import android.content.Context
import android.text.InputType
import android.view.View
import android.view.autofill.AutofillManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.widget.doAfterTextChanged
import com.example.shelfplayer.R

@Composable
internal fun SavePasswordForTvOption(checked: Boolean, enabled: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Checkbox,
            onValueChange = onCheckedChange,
        ),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Text(stringResource(R.string.pair_tv_save_password))
    }
}

/** A platform field allows the user to explicitly open Android's Autofill picker for this form. */
@Composable
internal fun PairTvPasswordField(
    label: String,
    value: String,
    enabled: Boolean,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onFieldReady: (EditText) -> Unit,
) {
    val currentValueChange by rememberUpdatedState(onValueChange)
    val currentSubmit by rememberUpdatedState(onSubmit)
    val contentColor = MaterialTheme.colorScheme.onSurface
    val outline = MaterialTheme.colorScheme.outline
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        AndroidView(
            factory = { context ->
                createPairTvPasswordInput(context, label) { currentValueChange(it) }.apply {
                    setOnEditorActionListener { _, action, _ ->
                        if (action == EditorInfo.IME_ACTION_GO) currentSubmit()
                        action == EditorInfo.IME_ACTION_GO
                    }
                    onFieldReady(this)
                }
            },
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                .border(1.dp, outline, MaterialTheme.shapes.extraSmall).padding(horizontal = 16.dp),
            update = { field ->
                field.isEnabled = enabled
                field.setTextColor(contentColor.toArgb())
                if (field.text.toString() != value) field.setText(value)
            },
        )
    }
}

internal fun createPairTvPasswordInput(context: Context, label: String, onValueChange: (String) -> Unit): EditText =
    EditText(context).apply {
        id = View.generateViewId()
        contentDescription = label
        setSingleLine()
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        background = null
        isSaveEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
        setAutofillHints(View.AUTOFILL_HINT_PASSWORD, "saveSuppressionCredential")
        doAfterTextChanged { onValueChange(it?.toString().orEmpty()) }
    }

internal fun EditText.requestPairTvPasswordAutofill() {
    if (isAttachedToWindow && isEnabled) {
        requestFocus()
        context.getSystemService(AutofillManager::class.java)?.requestAutofill(this)
    }
}
