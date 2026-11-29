package io.github.aedev.flow.ui.screens.player.content

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.aedev.flow.R
import io.github.aedev.flow.player.error.Safe403Diagnostic

/**
 * Presents the short-lived, allowlisted 403 diagnostic for an explicit user copy action.
 * Clipboard access deliberately belongs to the parent adapter so this UI never copies while
 * opening or rendering.
 */
@Composable
internal fun Safe403DiagnosticDialog(
    diagnostic: Safe403Diagnostic?,
    onDismissRequest: () -> Unit,
    onCopy: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(R.string.safe_403_diagnostic_title)) },
        text = {
            Text(
                if (diagnostic == null) {
                    stringResource(R.string.safe_403_diagnostic_unavailable)
                } else {
                    stringResource(R.string.safe_403_diagnostic_body) + "\n\n" + diagnostic.toClipboardText()
                },
            )
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(stringResource(R.string.cancel))
            }
        },
        confirmButton = {
            if (diagnostic != null) {
                TextButton(onClick = onCopy) {
                    Text(stringResource(R.string.safe_403_diagnostic_copy))
                }
            }
        },
    )
}
