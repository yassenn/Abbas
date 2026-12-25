package ai.alal.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import ai.alal.app.ui.theme.Space
import ai.alal.desktop.chat.LoadedModel
import ai.alal.desktop.chat.ModelState
import java.io.File

/** The model that is loaded, with where it is and how it runs. */
@Composable
fun ModelsScreen(model: ModelState, busy: Boolean, onPickModel: () -> Unit) {
    when (model) {
        ModelState.None -> ModelPrompt(
            AlalIcons.Models, "No model loaded",
            "Choose a GGUF model file that is already on this computer. Alal does not download anything.",
            "Choose a model file", onPickModel,
        )
        is ModelState.Loading -> LoadingModel(model.path)
        is ModelState.Failed -> ModelPrompt(
            AlalIcons.Error, "Couldn't load ${File(model.path).name}", model.reason,
            "Choose another file", onPickModel,
        )
        is ModelState.Ready -> LoadedModelCard(model.model, busy, onPickModel)
    }
}

@Composable
private fun LoadedModelCard(model: LoadedModel, busy: Boolean, onPickModel: () -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(Space.l),
        modifier = Modifier.fillMaxSize().padding(horizontal = Space.xl).widthIn(max = 720.dp),
    ) {
        SettingsGroup("Loaded model") {
            SelectionContainer {
                Column(verticalArrangement = Arrangement.spacedBy(Space.s), modifier = Modifier.padding(Space.l)) {
                    Text(model.name, style = MaterialTheme.typography.titleMedium)
                    Fact("File", model.path)
                    Fact("Size", formatSize(model.sizeBytes))
                    Fact("Runs on", "CPU, ${model.threads} threads")
                    Fact("Context", "${model.contextTokens} tokens")
                }
            }
        }
        OutlinedButton(onClick = onPickModel, enabled = !busy) { Text("Load another model") }
    }
}

@Composable
private fun Fact(label: String, value: String) {
    Row {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(88.dp),
        )
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

internal fun formatSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
    else -> "%.0f MB".format(bytes / (1L shl 20).toDouble())
}

/** A centred message with one action: used when there is no model, or one failed to load. */
@Composable
internal fun ModelPrompt(icon: ImageVector, title: String, body: String, action: String, onAction: () -> Unit) {
    Box(Modifier.fillMaxSize().padding(Space.xl), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Space.m),
            modifier = Modifier.widthIn(max = 440.dp),
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(40.dp))
            Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.size(Space.xs))
            Button(onClick = onAction) {
                Icon(AlalIcons.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(Space.s))
                Text(action)
            }
        }
    }
}

@Composable
internal fun LoadingModel(path: String) {
    Box(Modifier.fillMaxSize().padding(Space.xl), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.l)) {
            CircularProgressIndicator()
            Text("Loading ${File(path).name}", style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            Text(
                "Large models can take a minute.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
            )
        }
    }
}
