@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package ai.alal.app.ui.settings

import ai.alal.app.voice.VoiceController
import ai.alal.app.voice.neural.ClipAnalysis
import ai.alal.app.voice.neural.ClipSource
import ai.alal.app.voice.neural.CustomVoices
import ai.alal.app.voice.neural.NeuTtsPack
import ai.alal.app.voice.neural.VoiceCheck
import ai.alal.app.voice.neural.VoiceClip
import ai.alal.app.voice.neural.VoiceMaker
import ai.alal.app.voice.neural.VoiceVerdict
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/** Makes a Darija voice out of a recording. The recording is only held in memory while this is open. */
@Composable
internal fun AddVoiceScreen(voice: VoiceController, onSaved: (Int) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val maker = remember { VoiceMaker(context) }
    val store = remember { CustomVoices(context) }
    val stopRecording = remember { AtomicBoolean(false) }

    var job by remember { mutableStateOf<Job?>(null) }
    var recording by remember { mutableStateOf(false) }
    var level by remember { mutableStateOf(0f) }
    var seconds by remember { mutableStateOf(0f) }
    var working by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var analysis by remember { mutableStateOf<ClipAnalysis?>(null) }
    var text by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var allowed by remember { mutableStateOf(false) }
    // The text the draft was made with: editing the text afterwards needs a new one.
    var draftText by remember { mutableStateOf<String?>(null) }
    var verdict by remember { mutableStateOf<VoiceVerdict?>(null) }

    // Making and testing takes longer than the screen stays on by itself.
    val view = LocalView.current
    DisposableEffect(working != null) {
        view.keepScreenOn = working != null
        onDispose { view.keepScreenOn = false }
    }

    DisposableEffect(Unit) {
        onDispose {
            stopRecording.set(true)
            job?.cancel()
            voice.stopSpeaking()
            voice.output.stopSilently()
            CustomVoices.draft = null
        }
    }

    fun work(label: String, block: suspend () -> Unit) {
        error = null
        working = label
        job = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Something went wrong"
            } catch (e: OutOfMemoryError) {
                error = "Not enough free memory. Close other apps, or unload the chat model, and try again."
            } finally {
                working = null
                recording = false
            }
        }
    }

    suspend fun look(sound: FloatArray) {
        working = "Checking the recording…"
        val found = withContext(Dispatchers.Default) { VoiceClip.analyze(sound) }
        analysis = found
        text = ""
        draftText = null
        verdict = null
        CustomVoices.draft = null
        if (found.usable && maker.canTranscribe) {
            working = "Writing down what is said…"
            text = maker.transcribe(found.clip)
        }
    }

    /** The new voice says a few sentences to the recognizer. A failure here never loses the voice. */
    suspend fun test() {
        if (!maker.canTranscribe) return
        try {
            val count = VoiceCheck.SENTENCES.size
            val spoken = voice.output.speakSilently(NeuTtsPack.pack, CustomVoices.DRAFT_ID, VoiceCheck.SENTENCES) {
                working = "Testing the voice, sentence ${it + 1} of $count…"
            } ?: return
            working = "Checking what it said…"
            verdict = maker.check(spoken)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = "The test could not finish: ${e.message}"
        }
    }

    fun record() {
        voice.stopSpeaking()
        stopRecording.set(false)
        level = 0f
        seconds = 0f
        analysis = null
        work("Recording…") {
            recording = true
            val sound = ClipSource.record(stopRecording::get) { l, s -> level = l; seconds = s }
            recording = false
            look(sound)
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) record() else error = "Alal needs the microphone to record. You can choose an audio file instead."
    }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) work("Reading the file…") { analysis = null; look(ClipSource.fromFile(context, uri)) }
    }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.Filled.ArrowBack, contentDescription = "Back") }
                    Text("Add a voice", style = MaterialTheme.typography.titleLarge)
                }
                Text(
                    "Say one or two sentences in Darija, 4 to 8 seconds, in a quiet room. Speak the way the voice should sound. " +
                        "The recording is processed on this phone and is not kept.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (recording) {
                    LinearProgressIndicator(progress = level, modifier = Modifier.fillMaxWidth())
                    Text("Recording, %.0f s".format(seconds), style = MaterialTheme.typography.bodyMedium)
                    Button(onClick = { stopRecording.set(true) }, modifier = Modifier.fillMaxWidth()) { Text("Stop recording") }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            enabled = working == null,
                            onClick = {
                                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) record()
                                else permission.launch(Manifest.permission.RECORD_AUDIO)
                            },
                        ) { Text(if (analysis == null) "Record" else "Record again") }
                        OutlinedButton(enabled = working == null, onClick = { pickFile.launch(arrayOf("audio/*")) }) { Text("Choose a file") }
                    }
                    working?.let {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(it, style = MaterialTheme.typography.bodySmall)
                    }
                }
                error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }

                analysis?.let { found ->
                    if (found.seconds > 0f) {
                        Text(
                            "Using %.1f seconds of speech. %s".format(
                                found.seconds,
                                if (found.problems.isEmpty()) "The recording sounds clear." else "",
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    found.problems.forEach {
                        Text(
                            it.message, style = MaterialTheme.typography.bodyMedium,
                            color = if (it.blocking) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (found.usable) {
                        val problem = VoiceMaker.textProblem(text, found.seconds)
                        OutlinedTextField(
                            value = text,
                            onValueChange = { text = it },
                            label = { Text("What the recording says") },
                            supportingText = {
                                Text(
                                    problem?.takeIf { text.isNotBlank() }
                                        ?: if (maker.canTranscribe) "Fix any word that is wrong. A mismatch makes the voice worse."
                                        else "Type it in Arabic letters, word for word. With the Darija speech model installed, Alal fills this in."
                                )
                            },
                            isError = text.isNotBlank() && problem != null,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = name, onValueChange = { name = it.take(CustomVoices.MAX_NAME) }, singleLine = true,
                            label = { Text("Name of the voice") }, modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            Modifier.fillMaxWidth().toggleable(value = allowed, role = Role.Checkbox, onValueChange = { allowed = it }),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = allowed, onCheckedChange = null, modifier = Modifier.padding(end = 12.dp))
                            Text("This is my voice, or this person agreed to it being used", style = MaterialTheme.typography.bodyMedium)
                        }
                        val ready = working == null && !recording && allowed && problem == null

                        val made = CustomVoices.draft.takeIf { draftText == text }
                        if (made == null) {
                            Button(enabled = ready, onClick = {
                                work("Making the voice…") {
                                    verdict = null
                                    draftText = null
                                    val source = text
                                    CustomVoices.draft = maker.make(name, source, found.clip)
                                    draftText = source
                                    test()
                                }
                            }, modifier = Modifier.fillMaxWidth()) { Text("Make the voice") }
                            if (maker.canTranscribe) {
                                Text(
                                    "Alal then tests the voice without playing it. This takes one to two minutes.",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        } else if (working == null) {
                            Text(
                                verdict?.message ?: "The voice is made but was not tested. Listen to it before you save it.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (verdict == VoiceVerdict.BAD) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(enabled = ready, onClick = {
                                    voice.output.preview(NeuTtsPack.pack, CustomVoices.DRAFT_ID, name)
                                }) { Text("Listen") }
                                Button(enabled = ready && CustomVoices.cleanName(name).isNotEmpty(), onClick = {
                                    work("Saving…") {
                                        onSaved(withContext(Dispatchers.IO) { store.save(made.named(CustomVoices.cleanName(name))) })
                                    }
                                }) { Text(if (verdict == VoiceVerdict.BAD) "Save anyway" else "Save voice") }
                            }
                        }
                    }
                }
            }
        }
    }
}
