package com.keel.auto

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import com.keel.auto.feature.browser.BrowserInputRequest

@Composable
internal fun BrowserRemoteInputCard(
    request: BrowserInputRequest,
    onSubmitText: (text: String, submit: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var inputText by remember(request.requestId) {
        mutableStateOf(if (request.isPassword) "" else request.initialText)
    }
    val labelText = request.hint.ifBlank { stringResource(R.string.browser_remote_input_hint) }
    val keyboardType = if (request.isPassword) KeyboardType.Password else KeyboardType.Text
    val visualTransformation =
        if (request.isPassword) PasswordVisualTransformation() else VisualTransformation.None

    KeelSectionCard(
        tone = KeelSurfaceTone.Elevated,
        highlighted = true
    ) {
        RemoteInputHeader()
        Text(
            text = stringResource(R.string.browser_remote_input_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedTextField(
            value = inputText,
            onValueChange = { inputText = it },
            label = { Text(text = labelText) },
            singleLine = true,
            shape = MaterialTheme.shapes.medium,
            visualTransformation = visualTransformation,
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { onSubmitText(inputText, request.submitOnDone) }),
            modifier = Modifier.fillMaxWidth()
        )
        Button(
            onClick = { onSubmitText(inputText, true) },
            shape = CircleShape,
            modifier = Modifier.fillMaxWidth().heightIn(min = KeelSpacing.minTouch)
        ) {
            Text(text = stringResource(R.string.browser_remote_input_submit))
        }
        RemoteInputSecondaryRow(
            onApply = { onSubmitText(inputText, false) },
            onDismiss = onDismiss
        )
    }
}

@Composable
private fun RemoteInputHeader() {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(KeelSpacing.md)
    ) {
        KeelRowIconBadge(iconRes = R.drawable.ic_ui_edit, highlighted = true)
        Text(
            text = stringResource(R.string.browser_remote_input_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        KeelStatusPill(
            label = stringResource(R.string.source_cursor_enabled),
            tone = KeelTone.Accent
        )
    }
}

@Composable
private fun RemoteInputSecondaryRow(onApply: () -> Unit, onDismiss: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(KeelSpacing.sm)
    ) {
        FilledTonalButton(
            onClick = onApply,
            modifier = Modifier.weight(1f).heightIn(min = KeelSpacing.minTouch)
        ) {
            Text(text = stringResource(R.string.browser_remote_input_apply))
        }
        OutlinedButton(
            onClick = onDismiss,
            modifier = Modifier.weight(1f).heightIn(min = KeelSpacing.minTouch)
        ) {
            Text(text = stringResource(R.string.browser_remote_input_cancel))
        }
    }
}
