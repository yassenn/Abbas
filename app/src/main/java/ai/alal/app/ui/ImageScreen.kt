package ai.alal.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import ai.alal.app.agent.ImageModelStore
import ai.alal.app.mcp.ImageLimits
import ai.alal.app.viewmodel.ImageViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Images tab: tap Download once, then type what you want and tap Generate. Alal fetches the model,
 * unloads the chat model while pictures are made and loads it again when you leave the tab.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun ImageScreen(vm: ImageViewModel, modifier: Modifier = Modifier) {
    val ui by vm.state.collectAsState()
    val download by vm.download.collectAsState()
    val progress by vm.progress.collectAsState()
    var prompt by rememberSaveable { mutableStateOf("") }
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current

    DisposableEffect(Unit) {
        vm.refresh()
        onDispose { vm.leave() }
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove the image model?") },
            text = { Text("This frees ${formatSize(ui.modelBytes)}. Your pictures stay. You can download the model again any time.") },
            confirmButton = { TextButton(onClick = { confirmRemove = false; vm.removeModel() }) { Text("Remove model") } },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Keep it") } }
        )
    }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        when {
            !ui.available -> Text("Image generation is not available in this build of Alal.", style = MaterialTheme.typography.bodyLarge)
            ui.modelName == null -> DownloadCard(
                running = download.running, fraction = download.fraction, bytes = download.bytes, total = download.total,
                error = download.error, onDownload = vm::startDownload, onCancel = vm::cancelDownload
            )
            else -> {
                OutlinedTextField(
                    value = prompt,
                    onValueChange = { prompt = it.take(ImageLimits.MAX_PROMPT) },
                    label = { Text("Describe the picture") },
                    placeholder = { Text("A red fox in a snowy forest, golden hour") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2, maxLines = 5,
                    enabled = !ui.running,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { keyboard?.hide(); vm.generate(prompt) })
                )
                if (ui.running) {
                    val fraction = progress?.fraction
                    if (fraction != null) LinearProgressIndicator(progress = fraction, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(progress?.label ?: "Starting", style = MaterialTheme.typography.bodyMedium)
                    OutlinedButton(onClick = vm::cancel, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
                } else {
                    Button(
                        onClick = { keyboard?.hide(); vm.generate(prompt) },
                        enabled = prompt.isNotBlank(),
                        modifier = Modifier.fillMaxWidth().height(52.dp)
                    ) {
                        Icon(Icons.Outlined.Brush, contentDescription = null)
                        Spacer(Modifier.size(8.dp))
                        Text("Generate")
                    }
                }
            }
        }

        ui.notice?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }

        ui.result?.let { bmp ->
            Image(
                bitmap = bmp.asImageBitmap(), contentDescription = "Generated picture",
                contentScale = ContentScale.FillWidth,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            )
            val id = ui.resultId
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    ui.seconds?.let { "Made on this phone in ${"%.1f".format(it)} s" } ?: "",
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                if (id != null) {
                    TextButton(onClick = { vm.saveToPhotos(id) }) {
                        Icon(Icons.Outlined.SaveAlt, contentDescription = null); Spacer(Modifier.size(4.dp)); Text("Save to Photos")
                    }
                    TextButton(onClick = { vm.delete(id) }) {
                        Icon(Icons.Outlined.Delete, contentDescription = "Delete picture")
                    }
                }
            }
        }

        if (ui.gallery.isNotEmpty()) {
            Text("Your pictures", style = MaterialTheme.typography.titleSmall)
            Text(
                "Kept encrypted inside Alal. They leave the app only if you tap Save to Photos.",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            ui.gallery.chunked(3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { img ->
                        val thumb by produceState<android.graphics.Bitmap?>(null, img.id) {
                            value = withContext(Dispatchers.IO) { vm.thumbnail(img.id) }
                        }
                        Box(
                            Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(8.dp)).clickable { vm.show(img.id) }
                        ) {
                            thumb?.let {
                                Image(it.asImageBitmap(), contentDescription = "Earlier picture", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                            }
                        }
                    }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }

        if (ui.modelName != null && !ui.running) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Model: ${ui.modelName} (${formatSize(ui.modelBytes)}). Runs offline on this phone.",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { confirmRemove = true }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}

@Composable
private fun DownloadCard(
    running: Boolean, fraction: Float, bytes: Long, total: Long, error: String?,
    onDownload: () -> Unit, onCancel: () -> Unit
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Make pictures on your phone", style = MaterialTheme.typography.titleMedium)
            Text(
                "Alal needs a small picture model (${formatSize(ImageModelStore.BUILTIN_BYTES)}, ${ImageModelStore.BUILTIN_NAME}, " +
                    "${ImageModelStore.BUILTIN_LICENSE} licence). It downloads once. After that, prompts and pictures never leave this phone.",
                style = MaterialTheme.typography.bodyMedium
            )
            if (running) {
                LinearProgressIndicator(progress = fraction, modifier = Modifier.fillMaxWidth())
                Text("Downloading: ${formatSize(bytes)} of ${formatSize(total)} (${(fraction * 100).roundToInt()}%)", style = MaterialTheme.typography.labelMedium)
                OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text("Cancel download") }
            } else {
                error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
                Button(onClick = onDownload, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                    Icon(Icons.Outlined.Download, contentDescription = null)
                    Spacer(Modifier.size(8.dp))
                    Text(if (error != null) "Try again" else "Download")
                }
            }
        }
    }
}

private fun formatSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> "${bytes shr 20} MB"
    else -> "${bytes shr 10} KB"
}
