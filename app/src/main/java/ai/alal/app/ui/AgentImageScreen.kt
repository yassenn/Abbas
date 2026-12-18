package ai.alal.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import ai.alal.app.mcp.ImageLimits
import ai.alal.app.viewmodel.AgentTaskViewModel
import kotlin.math.roundToInt

/**
 * Image: make a picture from a prompt with a Stable Diffusion model the user supplied as a file
 * in a workspace folder. Everything runs on this phone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImagePane(vm: AgentTaskViewModel, modifier: Modifier = Modifier) {
    val ui by vm.image.collectAsState()
    val progress by vm.imageProgress.collectAsState()
    val folders by vm.folders.collectAsState()
    val usable = folders.filter { it.accessible }
    var prompt by rememberSaveable { mutableStateOf("") }
    var negative by rememberSaveable { mutableStateOf("") }
    var size by rememberSaveable { mutableStateOf(ImageLimits.DEFAULT_SIZE) }
    var steps by rememberSaveable { mutableStateOf(ImageLimits.DEFAULT_STEPS) }
    var guidance by rememberSaveable { mutableStateOf(ImageLimits.DEFAULT_GUIDANCE) }
    var seed by rememberSaveable { mutableStateOf("") }
    var folder by rememberSaveable { mutableStateOf("") }
    var picking by rememberSaveable { mutableStateOf(false) }
    val target = usable.firstOrNull { it.name == folder }?.name ?: usable.firstOrNull()?.name

    LaunchedEffect(Unit) { vm.loadImage() }

    if (picking) {
        AlertDialog(
            onDismissRequest = { picking = false },
            title = { Text("Choose a model file") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    when {
                        ui.searching -> Text("Looking in your workspace folders…")
                        ui.candidates.isEmpty() -> Text("No model files found. Put a Stable Diffusion 1.5 or SD-Turbo file (.gguf or .safetensors) in a workspace folder, then look again.")
                        else -> ui.candidates.forEach { c ->
                            TextButton(onClick = { picking = false; vm.importImageModel(c.path) }) {
                                Text("Use ${c.path} (${formatBytes(c.bytes)})")
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { vm.findImageModels() }) { Text("Look again") } },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("Close") } }
        )
    }

    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    when {
                        !ui.available -> "Image generation is not available in this build."
                        ui.modelName == null -> "No image model yet"
                        else -> "Model: ${ui.modelName} (${formatBytes(ui.modelBytes)})"
                    },
                    style = MaterialTheme.typography.bodyLarge
                )
                Text(
                    "Uses a Stable Diffusion model file you supply from a workspace folder. It is copied once into Alal; nothing is downloaded.",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                ui.importing?.let {
                    LinearProgressIndicator(progress = it, modifier = Modifier.fillMaxWidth())
                    Text("Copying the model: ${(it * 100).roundToInt()}%", style = MaterialTheme.typography.labelSmall)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { picking = true; vm.findImageModels() },
                        enabled = ui.available && ui.importing == null && !ui.running
                    ) { Text(if (ui.modelName == null) "Choose model file" else "Change model") }
                    if (ui.modelName != null) {
                        TextButton(onClick = { vm.removeImageModel() }, enabled = ui.importing == null && !ui.running) {
                            Text("Remove model", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }

        OutlinedTextField(
            value = prompt, onValueChange = { prompt = it.take(ImageLimits.MAX_PROMPT) }, label = { Text("Prompt") },
            supportingText = { Text("What the image should show. English works best.") },
            modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 5
        )
        OutlinedTextField(
            value = negative, onValueChange = { negative = it.take(ImageLimits.MAX_PROMPT) }, label = { Text("Leave out (optional)") },
            modifier = Modifier.fillMaxWidth(), maxLines = 2
        )
        Text("Size", style = MaterialTheme.typography.labelMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(256, 384, 512, 768).forEach { s ->
                FilterChip(selected = size == s, onClick = { size = s }, label = { Text("$s") })
            }
        }
        Text("Steps: $steps (1 to 4 for Turbo models, about 20 for others)", style = MaterialTheme.typography.labelMedium)
        Slider(value = steps.toFloat(), onValueChange = { steps = it.roundToInt() }, valueRange = 1f..40f)
        Text("Guidance: ${"%.1f".format(guidance)} (1 for Turbo models, about 7 for others)", style = MaterialTheme.typography.labelMedium)
        Slider(value = guidance, onValueChange = { guidance = (it * 2).roundToInt() / 2f }, valueRange = 1f..12f)
        OutlinedTextField(
            value = seed, onValueChange = { v -> seed = v.filter { it.isDigit() }.take(9) }, label = { Text("Seed (empty = random)") },
            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth()
        )
        if (usable.isEmpty()) {
            Text("Add a workspace folder first (More > Workspace); images are saved there.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        } else {
            Text("Save in", style = MaterialTheme.typography.labelMedium)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                usable.take(4).forEach { f ->
                    FilterChip(selected = target == f.name, onClick = { folder = f.name }, label = { Text(f.name, maxLines = 1) })
                }
            }
        }

        if (ui.running) {
            progress?.fraction?.let { LinearProgressIndicator(progress = it, modifier = Modifier.fillMaxWidth()) }
                ?: LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(progress?.label ?: "Starting", style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = { vm.cancelImage() }, modifier = Modifier.fillMaxWidth()) { Text("Cancel image") }
        } else {
            Button(
                onClick = { vm.generateImage(prompt, negative, size, steps, guidance, seed, target.orEmpty()) },
                enabled = ui.available && ui.modelName != null && ui.importing == null && prompt.isNotBlank() && target != null,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Generate image") }
            Text(
                "This pauses the chat model and can take several minutes. Keep Alal open.",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        ui.notice?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }

        ui.result?.let { bmp ->
            Image(
                bitmap = bmp.asImageBitmap(), contentDescription = "The generated image",
                contentScale = ContentScale.FillWidth, modifier = Modifier.fillMaxWidth()
            )
            ui.resultPath?.let { path ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Saved as $path (seed ${ui.resultSeed})", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = { vm.openArtifact(path) }) { Text("Open") }
                }
            }
        }
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> "${bytes shr 20} MB"
    else -> "${bytes shr 10} KB"
}
