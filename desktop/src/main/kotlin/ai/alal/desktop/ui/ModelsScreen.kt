package ai.alal.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ai.alal.app.data.ModelConfig
import ai.alal.app.inference.ModelCatalog
import ai.alal.app.ui.theme.Space
import ai.alal.app.ui.theme.hairline
import ai.alal.app.ui.theme.success
import ai.alal.app.ui.theme.warning
import ai.alal.desktop.chat.ModelState
import ai.alal.desktop.images.ImageModels
import ai.alal.desktop.images.ImagesState
import ai.alal.desktop.images.MemoryPolicy
import ai.alal.desktop.models.Memory
import java.io.File

/** The loaded model, importing a local file, and the signed model list with what fits this computer. */
@Composable
fun ModelsScreen(
    model: ModelState,
    busy: Boolean,
    defaultModelPath: String,
    onImport: () -> Unit,
    onMakeDefault: (String) -> Unit,
    images: ImagesState,
    onImportImage: () -> Unit,
    onRemoveImage: () -> Unit,
) {
    val totalRam = remember { Memory.totalBytes() }
    Column(
        verticalArrangement = Arrangement.spacedBy(Space.xl),
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Space.xl)
            .padding(bottom = Space.xl)
            .widthIn(max = 760.dp),
    ) {
        SettingsGroup("On this computer") {
            Column(verticalArrangement = Arrangement.spacedBy(Space.m), modifier = Modifier.padding(Space.l)) {
                when (model) {
                    ModelState.None -> Text("No model is loaded.", style = MaterialTheme.typography.bodyLarge)
                    is ModelState.Loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(Space.m))
                        Text(loadingText(model), style = MaterialTheme.typography.bodyLarge)
                    }
                    is ModelState.Failed -> {
                        Text("Couldn't load ${File(model.path).name}", style = MaterialTheme.typography.titleMedium)
                        Text(model.reason, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    }
                    is ModelState.Ready -> SelectionContainer {
                        Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                            Text(model.model.name, style = MaterialTheme.typography.titleMedium)
                            Fact("File", model.model.path)
                            Fact("Size", formatSize(model.model.sizeBytes))
                            Fact("Runs on", model.model.runsOn)
                            model.model.gpuNote?.let { Fact("Graphics card", it) }
                            Fact("Context", "%,d tokens".format(model.model.contextTokens))
                            Fact(
                                "Checked",
                                if (model.listed != null) "Checksum matches ${model.listed.name} in the model list"
                                else "Not in the model list, so its checksum was not checked",
                            )
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = onImport, enabled = !busy && model !is ModelState.Loading) {
                        Icon(AlalIcons.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(Space.s))
                        Text("Import local file")
                    }
                    if (model is ModelState.Ready) {
                        val isDefault = model.model.path == defaultModelPath
                        OutlinedButton(onClick = { onMakeDefault(model.model.path) }, enabled = !isDefault) {
                            Text(if (isDefault) "Loads when Alal starts" else "Load when Alal starts")
                        }
                    }
                }
                Text(
                    "Alal does not download anything. Get a GGUF file yourself, then import it: a file from the list below is checked against the list's checksum before it is loaded.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        SettingsGroup("Image model") {
            Column(verticalArrangement = Arrangement.spacedBy(Space.m), modifier = Modifier.padding(Space.l)) {
                val image = images.model
                when {
                    images.unavailable != null -> Text(images.unavailable, style = MaterialTheme.typography.bodyLarge)
                    images.checking -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(Space.m))
                        Text("Checking the file", style = MaterialTheme.typography.bodyLarge)
                    }
                    image == null -> Text("No image model is set up.", style = MaterialTheme.typography.bodyLarge)
                    else -> SelectionContainer {
                        Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                            Text(image.name, style = MaterialTheme.typography.titleMedium)
                            Fact("File", image.path)
                            Fact("Size", formatSize(image.sizeBytes))
                            Fact("Runs on", "CPU. It is loaded when you generate an image, not before.")
                            Fact(
                                "Checked",
                                if (image.checked) "Checksum matches ${ImageModels.BUILTIN_NAME}, the image model Alal knows"
                                else "Not a model Alal has a checksum for, so its checksum was not checked",
                            )
                        }
                    }
                }
                if (images.unavailable == null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = onImportImage, enabled = !images.running && !images.checking) {
                            Icon(AlalIcons.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(Space.s))
                            Text("Import image model file")
                        }
                        if (image != null) OutlinedButton(onClick = onRemoveImage, enabled = !images.running) { Text("Stop using this model") }
                    }
                    images.notice?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
                    val need = MemoryPolicy.imageNeed(ImageModels.BUILTIN_BYTES)
                    Text(
                        "Alal knows one image model by checksum: ${ImageModels.BUILTIN_NAME} (${ImageModels.BUILTIN_FILE}, ${formatSize(ImageModels.BUILTIN_BYTES)}). " +
                            "It needs about ${formatSize(need)} of memory" +
                            (if (totalRam > 0) (if (need + 2_000_000_000L <= totalRam) ", which fits this computer. " else ", which is too much for this computer (${formatSize(totalRam)}). ") else ". ") +
                            "Other Stable Diffusion files (.gguf, .safetensors, .ckpt) can be imported too. " +
                            "The chat model makes room for the image model when memory is short, and comes back when you leave Images.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        SettingsGroup("Model list") {
            Column {
                ModelCatalog.models.forEachIndexed { index, entry ->
                    if (index > 0) Box(Modifier.fillMaxWidth().padding(horizontal = Space.l).height(1.dp).background(MaterialTheme.colorScheme.hairline))
                    CatalogueRow(entry, totalRam)
                }
            }
        }
        Text(
            if (ModelCatalog.verified) "Signed model list, version ${ModelCatalog.version}. Its signature was verified on this computer."
            else "The signed model list could not be verified, so the list built into this version is shown.",
            style = MaterialTheme.typography.bodyMedium,
            color = if (ModelCatalog.verified) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.warning,
        )
    }
}

@Composable
private fun CatalogueRow(entry: ModelConfig, totalRam: Long) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(Space.l)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            Text(entry.name, style = MaterialTheme.typography.titleSmall)
            Text(
                "${entry.ggufFile} · needs about ${formatSize(entry.estimatedRamBytes)} of memory",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(Space.l))
        when (Memory.fits(entry, totalRam)) {
            true -> Text("Fits this computer", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.success)
            false -> Text("Too large (${formatSize(totalRam)} here)", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.warning)
            null -> Text("Memory unknown", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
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

internal fun loadingText(model: ModelState.Loading): String =
    (if (model.checking) "Checking " else "Loading ") + File(model.path).name

internal fun formatSize(bytes: Long): String = when {
    bytes >= 1_000_000_000L -> "%.1f GB".format(bytes / 1e9)
    else -> "%.0f MB".format(bytes / 1e6)
}
