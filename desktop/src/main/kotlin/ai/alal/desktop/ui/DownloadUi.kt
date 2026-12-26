package ai.alal.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import ai.alal.app.ui.theme.Space
import ai.alal.desktop.net.DownloadState
import androidx.compose.ui.Modifier

/** Said once on a screen that offers downloads while the network is off. */
const val DOWNLOADS_OFF = "Downloads are off. Turn on “Allow network” in Settings to use them."

/** The download button for one file, or its progress with Cancel, or why it failed. */
@Composable
fun DownloadControl(state: DownloadState?, allowed: Boolean, label: String, onStart: () -> Unit, onCancel: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        when {
            state == null -> OutlinedButton(onClick = onStart, enabled = allowed) { Text(label) }
            state.problem != null -> {
                Text(state.problem, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f, fill = false))
                TextButton(onClick = onCancel) { Text("Dismiss") }
            }
            else -> {
                Text(downloadProgress(state), style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = onCancel) { Text("Cancel download") }
            }
        }
    }
}

internal fun downloadProgress(state: DownloadState): String = when {
    state.total > 0 && state.read >= state.total -> "Checking the file"
    state.total > 0 -> "Downloading: ${formatSize(state.read)} of ${formatSize(state.total)}"
    state.read > 0 -> "Downloading: ${formatSize(state.read)}"
    else -> "Starting the download"
}
