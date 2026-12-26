package ai.alal.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ai.alal.app.ui.theme.Space
import ai.alal.desktop.net.DownloadState

/** Said on a screen that offers downloads while the network is off. */
const val DOWNLOADS_OFF = "The network is off, so Alal downloads nothing until you allow it."

/** What a download can be asked to do right now. The buttons shown are exactly these. */
enum class DownloadAction(val label: String) {
    Download("Download"), Pause("Pause"), Resume("Resume"), Retry("Try again"), Cancel("Cancel download")
}

internal fun downloadActions(state: DownloadState?): List<DownloadAction> = when {
    state == null -> listOf(DownloadAction.Download)
    state.problem != null -> listOf(DownloadAction.Retry, DownloadAction.Cancel)
    state.paused -> listOf(DownloadAction.Resume, DownloadAction.Cancel)
    state.finishing -> emptyList()
    else -> listOf(DownloadAction.Pause, DownloadAction.Cancel)
}

/** Everything has arrived; it is being checked or installed. */
private val DownloadState.finishing: Boolean get() = total > 0 && read >= total

internal fun downloadProgress(state: DownloadState): String = when {
    state.paused -> "Paused at " + amount(state)
    state.finishing -> "Checking the file"
    state.read > 0 -> "Downloading: " + amount(state)
    else -> "Starting the download"
}

private fun amount(state: DownloadState) = formatSize(state.read) + if (state.total > 0) " of ${formatSize(state.total)}" else ""

/** "2.7 GB · Apache-2.0", with what else is known. */
internal fun offerDetail(offer: Offer, more: String? = null): String =
    listOfNotNull(offer.sizeBytes.takeIf { it > 0 }?.let(::formatSize), offer.licence.ifEmpty { null }, more).joinToString(" · ")

/** One thing to download: what it is, how large, under which licence, where from, and its buttons. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OfferRow(
    offer: Offer, session: Session, downloads: Map<String, DownloadState>, networkAllowed: Boolean, detail: String? = null,
    /** Set when it is on this computer already: the buttons to use or delete it, instead of the download's. */
    here: (@Composable () -> Unit)? = null,
) {
    val state = downloads[offer.id]
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs), modifier = Modifier.fillMaxWidth()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            Text(offer.name, style = MaterialTheme.typography.titleSmall)
            if (offer.recommended) Text("Recommended", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        if (offer.note.isNotEmpty()) Text(offer.note, style = MaterialTheme.typography.bodyMedium)
        Text(offerDetail(offer, detail), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (here == null && state != null) {
            if (state.problem != null) {
                Text(state.problem, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            } else {
                Text(downloadProgress(state), style = MaterialTheme.typography.bodyMedium)
                val bar = Modifier.fillMaxWidth().widthIn(max = 420.dp)
                if (state.total > 0) LinearProgressIndicator(progress = { (state.read.toFloat() / state.total).coerceIn(0f, 1f) }, modifier = bar)
                else if (!state.paused) LinearProgressIndicator(bar)
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), itemVerticalAlignment = Alignment.CenterVertically) {
            if (here != null) here()
            else downloadActions(state).forEach { action ->
                when (action) {
                    DownloadAction.Download, DownloadAction.Resume, DownloadAction.Retry ->
                        OutlinedButton(onClick = { session.ask(offer, networkAllowed) }) { Text(action.label) }
                    DownloadAction.Pause -> TextButton(onClick = { session.downloads.pause(offer.id) }) { Text(action.label) }
                    DownloadAction.Cancel -> TextButton(onClick = { session.downloads.cancel(offer.id) }) { Text(action.label) }
                }
            }
            Tip("Opens ${offer.page.removePrefix("https://")} in your browser") {
                TextButton(onClick = { session.openPage(offer.page) }) { Text("Source page") }
            }
        }
    }
}

/** The network is off and a download was asked for: says so and offers the switch. Nothing turns it on but the person. */
@Composable
fun NetworkOffDialog(session: Session, networkAllowed: Boolean) {
    val offer = session.asked ?: return
    AlertDialog(
        onDismissRequest = { session.asked = null },
        title = { Text("Download ${offer.name}?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.m)) {
                Text(
                    "Alal connects to nothing while “Allow network” is off. With it on, this download asks " +
                        "${offer.items.map { hostOf(it.url) }.distinct().joinToString(" and ")} for the file, through the proxy or Tor if you chose one in Settings.",
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                    Switch(checked = networkAllowed, onCheckedChange = session::allowNetwork)
                    Text("Allow network", style = MaterialTheme.typography.bodyLarge)
                }
            }
        },
        confirmButton = {
            Button(onClick = { session.asked = null; session.get(offer) }, enabled = networkAllowed) { Text("Download") }
        },
        dismissButton = { TextButton(onClick = { session.asked = null }) { Text("Not now") } },
    )
}

private fun hostOf(url: String) = url.removePrefix("https://").substringBefore('/')

/** Asks before a downloaded file is deleted. */
@Composable
fun DeleteDialog(session: Session) {
    val target = session.deleting ?: return
    AlertDialog(
        onDismissRequest = { session.deleting = null },
        title = { Text("Delete ${target.name}?") },
        text = { Text("This frees ${formatSize(target.sizeBytes)}. You can download it again later.") },
        confirmButton = { TextButton(onClick = { session.deleting = null; target.delete() }) { Text("Delete model") } },
        dismissButton = { TextButton(onClick = { session.deleting = null }) { Text("Keep model") } },
    )
}

/** What a voice feature of the chat screen still needs. */
enum class VoiceNeed(val title: String, val voice: Boolean, val recognition: Boolean) {
    ReadAloud("Get a voice to read replies aloud", true, false),
    Microphone("Get speech recognition to speak your messages", false, true),
    Conversation("Get what conversation mode needs", true, true),
}

/** Opened from the button of a voice feature that is missing a pack: the packs to get, right there. */
@Composable
fun VoiceNeedDialog(need: VoiceNeed, session: Session, downloads: Map<String, DownloadState>, networkAllowed: Boolean, hasVoice: Boolean, hasRecognition: Boolean, onClose: () -> Unit) {
    val offers = session.packOffers(voice = need.voice && !hasVoice, recognition = need.recognition && !hasRecognition)
    val ready = (!need.voice || hasVoice) && (!need.recognition || hasRecognition)
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(if (ready) "Ready to use" else need.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.l), modifier = Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                if (ready) Text("Everything this needs is on this computer.")
                else offers.forEach { OfferRow(it, session, downloads, networkAllowed) }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(if (ready) "Done" else "Close") } },
    )
}
