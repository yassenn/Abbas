package ai.alal.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import ai.alal.app.mcp.ImageLimits
import ai.alal.app.ui.theme.Space
import ai.alal.desktop.data.StoredImage
import ai.alal.desktop.images.ImageController
import ai.alal.desktop.images.ImageModels
import ai.alal.desktop.net.DownloadState
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/** What is typed and chosen on the Images screen. Kept outside it so the screen check can set it. */
class ImagesUi {
    var prompt by mutableStateOf("")
    var negative by mutableStateOf("")
    var size by mutableStateOf(ImageLimits.DEFAULT_SIZE)
    var steps by mutableStateOf(ImageLimits.DEFAULT_STEPS)
    var randomSeed by mutableStateOf(true)
    var seed by mutableStateOf("")
    var deleting by mutableStateOf<StoredImage?>(null)

    /** The model the size and steps above were last set for. */
    var presetFor by mutableStateOf<String?>(null)
}

private val MADE = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm")

/** A gallery picture, decoded from the encrypted database off the UI thread. */
@Composable
private fun picture(controller: ImageController, id: String): ImageBitmap? =
    produceState<ImageBitmap?>(null, id) {
        value = controller.png(id)?.let { bytes ->
            runCatching { org.jetbrains.skia.Image.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()
        }
    }.value

/** Prompt and settings on the left; the picture and the gallery on the right. */
@Composable
fun ImagesScreen(controller: ImageController, ui: ImagesUi, onOpenModels: () -> Unit, session: Session, downloads: Map<String, DownloadState>, networkAllowed: Boolean, pickExport: (String) -> File?) {
    val state by controller.state.collectAsState()
    // Leaving the screen frees the image model and brings back a chat model that made room for it.
    DisposableEffect(controller) { onDispose { controller.leave() } }
    val model = state.model
    LaunchedEffect(model?.path) {
        if (model != null && ui.presetFor != model.path) {
            ui.size = model.preset.size
            ui.steps = model.preset.steps
            ui.presetFor = model.path
        }
    }

    Row(Modifier.fillMaxSize().padding(horizontal = Space.xl).padding(bottom = Space.xl), horizontalArrangement = Arrangement.spacedBy(Space.xl)) {
        Column(
            verticalArrangement = Arrangement.spacedBy(Space.m),
            modifier = Modifier.width(360.dp).fillMaxHeight().verticalScroll(rememberScrollState()),
        ) {
            when {
                state.unavailable != null -> Text(state.unavailable!!, style = MaterialTheme.typography.bodyLarge)
                model == null -> {
                    Text("No image model yet", style = MaterialTheme.typography.titleMedium)
                    session.imageOffers().zip(ImageModels.choices).forEach { (offer, choice) ->
                        val file = session.offers.imageFile(choice)
                        val here = remember(downloads[offer.id] == null, session.filesVersion) { file.isFile }
                        OfferRow(
                            offer, session, downloads, networkAllowed,
                            here = if (!here) null else ({ OutlinedButton(onClick = { controller.setModel(file) }, enabled = !state.checking) { Text("Use this model") } }),
                        )
                    }
                    TextButton(onClick = onOpenModels) { Text("Import a file on the Models screen") }
                }
                else -> {
                    val fixedSteps = model.preset.steps == 1
                    OutlinedTextField(
                        value = ui.prompt, onValueChange = { ui.prompt = it.take(ImageLimits.MAX_PROMPT) },
                        label = { Text("Prompt") }, minLines = 3, maxLines = 6, enabled = !state.running,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = ui.negative, onValueChange = { ui.negative = it.take(ImageLimits.MAX_PROMPT) },
                        label = { Text("Leave out (optional)") }, maxLines = 3, enabled = !state.running && !fixedSteps,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text("Size", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        ImageModels.SIZES.forEach { size ->
                            FilterChip(
                                selected = ui.size == size, onClick = { ui.size = size }, enabled = !state.running,
                                label = { Text("$size") },
                            )
                        }
                    }
                    Text(if (fixedSteps) "Steps: 1 (this model draws in one step)" else "Steps: ${ui.steps}", style = MaterialTheme.typography.labelLarge)
                    if (!fixedSteps) {
                        Slider(
                            value = ui.steps.toFloat(), onValueChange = { ui.steps = it.roundToInt() },
                            valueRange = ImageLimits.MIN_STEPS.toFloat()..ImageLimits.MAX_STEPS.toFloat(), enabled = !state.running,
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = ui.randomSeed, onCheckedChange = { ui.randomSeed = it }, enabled = !state.running)
                        Text("Random seed", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.clickable(enabled = !state.running) { ui.randomSeed = !ui.randomSeed })
                    }
                    if (!ui.randomSeed) {
                        OutlinedTextField(
                            value = ui.seed, onValueChange = { text -> ui.seed = text.filter { it.isDigit() }.take(10) },
                            label = { Text("Seed") }, singleLine = true, enabled = !state.running,
                            supportingText = { Text("The same seed, prompt and settings give the same image.") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (state.running) {
                        val progress = state.progress
                        Text(progress?.label ?: "Working", style = MaterialTheme.typography.bodyMedium)
                        val fraction = progress?.fraction
                        if (fraction != null) LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                        else LinearProgressIndicator(Modifier.fillMaxWidth())
                        OutlinedButton(onClick = controller::cancel) { Text("Cancel image") }
                    } else {
                        Button(
                            onClick = {
                                controller.generate(
                                    ui.prompt, ui.negative, ui.size, ui.steps,
                                    if (ui.randomSeed) null else ui.seed.toLongOrNull()?.coerceAtMost(Int.MAX_VALUE.toLong()) ?: 0L,
                                )
                            },
                            enabled = state.canGenerate && ui.prompt.isNotBlank(),
                        ) { Text("Generate image") }
                    }
                    Text(
                        "Model: ${model.name}. Runs on this computer's processor, so an image can take minutes.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            state.notice?.let { notice ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(notice, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = controller::dismissNotice) { Text("Dismiss") }
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(Space.m), modifier = Modifier.weight(1f).fillMaxHeight()) {
            val shown = state.shown
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.weight(1f).fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surface),
            ) {
                if (shown == null) {
                    Text(
                        "Images you generate appear here. They are kept encrypted on this computer.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.widthIn(max = 360.dp).padding(Space.l),
                    )
                } else {
                    picture(controller, shown.id)?.let {
                        Image(it, contentDescription = "Generated image", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(Space.s))
                    }
                }
            }
            if (shown != null) {
                Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                    SelectionContainer(Modifier.weight(1f)) {
                        Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                            Text(shown.prompt, style = MaterialTheme.typography.bodyMedium, maxLines = 3)
                            Text(
                                listOf(
                                    "${shown.width} × ${shown.height}", if (shown.steps == 1) "1 step" else "${shown.steps} steps", "seed ${shown.seed}",
                                    "%.0f s".format(shown.seconds), MADE.format(Instant.ofEpochMilli(shown.createdAt).atZone(ZoneId.systemDefault())),
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    OutlinedButton(onClick = { pickExport("alal-image-${shown.seed}.png")?.let { controller.export(shown.id, it) } }) { Text("Export PNG") }
                    TextButton(onClick = { ui.deleting = shown }) { Text("Delete") }
                }
            }
            if (state.gallery.size > 1) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(Space.s), modifier = Modifier.height(88.dp)) {
                    items(state.gallery, key = { it.id }) { image ->
                        val selected = image.id == state.shownId
                        Box(
                            Modifier.size(88.dp).clip(MaterialTheme.shapes.small)
                                .background(MaterialTheme.colorScheme.surface)
                                .border(
                                    if (selected) 2.dp else 1.dp,
                                    if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                    MaterialTheme.shapes.small,
                                )
                                .clickable(onClickLabel = "Show this image") { controller.show(image.id) },
                        ) {
                            picture(controller, image.id)?.let {
                                Image(it, contentDescription = "Image made ${MADE.format(Instant.ofEpochMilli(image.createdAt).atZone(ZoneId.systemDefault()))}", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                            }
                        }
                    }
                }
            }
        }
    }

    ui.deleting?.let { image ->
        AlertDialog(
            onDismissRequest = { ui.deleting = null },
            title = { Text("Delete this image?") },
            text = { Text("The image and its prompt are removed from Alal. A copy you exported stays where you put it.") },
            confirmButton = { TextButton(onClick = { controller.delete(image.id); ui.deleting = null }) { Text("Delete image") } },
            dismissButton = { TextButton(onClick = { ui.deleting = null }) { Text("Keep image") } },
        )
    }
}
