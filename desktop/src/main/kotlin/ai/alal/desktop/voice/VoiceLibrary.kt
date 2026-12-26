package ai.alal.desktop.voice

import ai.alal.app.voice.neural.NeuralEngineType
import ai.alal.app.voice.neural.NeuralPackFiles
import ai.alal.app.voice.neural.PiperVoiceAssembler
import ai.alal.app.voice.neural.Sha256Verify
import ai.alal.app.voice.neural.VoicePack
import ai.alal.app.voice.neural.VoicePackManager
import ai.alal.app.voice.neural.VoicePacks
import ai.alal.app.voice.stt.SttKind
import ai.alal.app.voice.stt.SttPack
import ai.alal.app.voice.stt.SttPackFiles
import ai.alal.app.voice.stt.SttPacks
import ai.alal.desktop.data.DataDir
import java.io.File
import java.io.IOException
import java.util.Properties
import java.util.UUID

enum class PackKind(val label: String) { Voice("Voice"), Recognition("Speech recognition") }

/** A pack that is on this computer and complete. */
data class InstalledPack(
    val id: String,
    val name: String,
    val kind: PackKind,
    val dir: File,
    /** For a voice: what the speech engine needs to know about it. */
    val voice: VoicePack?,
    /** It is one of the packs in Alal's list. */
    val listed: Boolean,
    /** Its files were checked against the checksums in Alal's list when it was imported. */
    val verified: Boolean,
    val sizeBytes: Long,
)

/** A pack could not be imported. The message is written for the person. */
class PackImportException(message: String) : Exception(message)

/**
 * The voice and speech recognition packs on this computer, and importing one from a folder
 * or a `.tar.bz2` archive. Nothing is downloaded here. A pack from Alal's list is checked against
 * the list's checksums: an archive against its checksum, loose files each against theirs.
 */
class VoiceLibrary(
    root: File,
    private val voices: List<VoicePack> = VoicePacks.all,
    private val recognition: List<SttPack> = listOf(SttPacks.english, SttPacks.darija),
) {
    private val voiceRoot = File(root, "voice-packs")
    private val recognitionRoot = File(root, "stt-packs")

    fun installed(): List<InstalledPack> =
        (packsIn(voiceRoot, PackKind.Voice) + packsIn(recognitionRoot, PackKind.Recognition)).sortedBy { it.name.lowercase() }

    /** Voices from Alal's list that are not on this computer, with the archive each comes in. */
    fun notInstalled(): List<VoicePack> {
        val have = installed().map { it.id }.toSet()
        return voices.filter { !it.retired && it.id !in have }
    }

    /** Speech recognition packs from Alal's list that are not on this computer. */
    fun recognitionNotInstalled(): List<SttPack> {
        val have = installed().map { it.id }.toSet()
        return recognition.filter { it.id !in have }
    }

    fun delete(pack: InstalledPack) {
        pack.dir.deleteRecursively()
    }

    /**
     * Imports the pack in [source]: a pack folder, or a `.tar.bz2` archive. [extras] are files of
     * the pack that come apart from its archive. With [move] a folder is moved, not copied.
     * @throws PackImportException when it is not a complete pack, or does not match Alal's list
     */
    fun import(source: File, extras: List<File> = emptyList(), move: Boolean = false): InstalledPack {
        val archive = source.isFile && source.name.endsWith(ARCHIVE)
        if (!archive && !source.isDirectory) {
            throw PackImportException("Choose a pack folder or a pack archive (a file ending in $ARCHIVE).")
        }
        val baseName = source.name.removeSuffix(ARCHIVE)
        val listedVoice = voices.firstOrNull { it.archiveName == source.name || it.id == baseName }
        val listedRecognition = recognition.filter { it.kind == SttKind.STREAMING_TRANSDUCER }
            .firstOrNull { it.archiveName == source.name || it.id == baseName || it.archiveName.removeSuffix(ARCHIVE) == baseName }
        val listedSha = listedVoice?.sha256 ?: listedRecognition?.sha256
        var verified = false
        if (archive && !listedSha.isNullOrBlank()) {
            if (!Sha256Verify.matches(source, listedSha)) {
                throw PackImportException(
                    "“${source.name}” has the name of a pack in Alal's list, but its contents are different. " +
                        "It may be damaged, cut short or changed. Get the file again."
                )
            }
            verified = true
        }

        DataDir.prepare(voiceRoot)
        DataDir.prepare(recognitionRoot)
        val work = File(voiceRoot, ".import-" + UUID.randomUUID())
        try {
            if (archive) {
                try {
                    VoicePackManager.extractTarBz2(source, work)
                } catch (e: IOException) {
                    throw PackImportException("“${source.name}” could not be unpacked. It may be damaged, or not a pack archive.")
                }
            } else if (!(move && source.renameTo(work)) && !source.copyRecursively(work, overwrite = true)) {
                throw PackImportException("“${source.name}” could not be copied.")
            }
            val content = contentRoot(work)
            // Each is checked against the list below, with the pack's other extra files.
            for (extra in extras) extra.copyTo(File(content, extra.name), overwrite = true)

            // A voice from the list that comes as loose files: each file is checked, then put together.
            if (listedVoice != null && listedVoice.files.isNotEmpty() && File(content, PiperVoiceAssembler.CONFIG_FILE).isFile &&
                !File(content, "tokens.txt").isFile
            ) {
                for (file in listedVoice.files) {
                    if (!Sha256Verify.matches(File(content, file.name), file.sha256)) {
                        throw PackImportException(
                            "“${file.name}” is missing or is not the file in Alal's list for ${listedVoice.displayName}. Get the pack again."
                        )
                    }
                }
                try {
                    PiperVoiceAssembler.assemble(content)
                } catch (e: Exception) {
                    throw PackImportException("${listedVoice.displayName} could not be put together from its files.")
                }
                verified = true
            }

            // Files the list gives a checksum for one by one (a pack's extra files) are checked in a
            // folder too. A pack's main files are listed only as the whole archive's checksum, so a
            // folder of them cannot be checked: import the archive to have it checked.
            if (listedVoice != null) {
                for (extra in listedVoice.extraFiles) {
                    val file = File(content, extra.fileName)
                    if (file.isFile && extra.sha256.isNotBlank() && !Sha256Verify.matches(file, extra.sha256)) {
                        throw PackImportException(
                            "“${extra.fileName}” is not the file in Alal's list for ${listedVoice.displayName}. Get the pack again."
                        )
                    }
                }
            }

            // An audio language model: two files, both in the list with a checksum. Others are not taken.
            val isAudioModel = File(content, SttPacks.MODEL_FILE).isFile && File(content, SttPacks.MMPROJ_FILE).isFile
            val listedAudio = if (!isAudioModel) null else recognition.filter { it.kind == SttKind.AUDIO_LLM }
                .firstOrNull { pack -> pack.files.all { Sha256Verify.matches(File(content, it.name), it.sha256) } }
                ?: throw PackImportException("The files in “${source.name}” are not those of a speech recognition pack in Alal's list. Get the pack again.")
            if (listedAudio != null) verified = true

            val isRecognition = isAudioModel || SttPackFiles.discover(content) != null
            val engine = listedVoice?.engine ?: guessEngine(content)
            if (!isRecognition) {
                try {
                    NeuralPackFiles.discover(content, engine)
                } catch (e: IllegalStateException) {
                    throw PackImportException(
                        "“${source.name}” is not a complete voice or speech recognition pack. " +
                            (e.message?.substringBefore(" (found")?.replace("Voice pack incomplete: ", "It is ")?.plus(".") ?: "")
                    )
                }
            }
            val kind = if (isRecognition) PackKind.Recognition else PackKind.Voice
            val listedId = if (isRecognition) (listedAudio ?: listedRecognition)?.id else listedVoice?.id
            val id = listedId ?: baseName.replace(Regex("[^A-Za-z0-9._-]"), "_").trim('.').ifEmpty { "pack" }
            val name = (if (isRecognition) (listedAudio ?: listedRecognition)?.displayName else listedVoice?.displayName) ?: baseName
            val target = File(if (isRecognition) recognitionRoot else voiceRoot, id)
            target.deleteRecursively()
            if (!content.renameTo(target)) throw PackImportException("The pack could not be moved into Alal's data folder.")
            Properties().apply {
                setProperty("name", name)
                setProperty("engine", engine.name)
                setProperty("listed", (listedId != null).toString())
                setProperty("verified", verified.toString())
            }.let { p -> File(target, INFO).outputStream().use { p.store(it, null) } }
            File(target, VoicePackManager.COMPLETE_MARKER).writeText("ok")
            return read(target, kind) ?: throw PackImportException("The pack could not be read back after importing it.")
        } finally {
            work.deleteRecursively()
        }
    }

    /** Installs [pack] from the files downloaded for it into [folder]. */
    fun install(pack: PackDownload, folder: File): InstalledPack {
        val first = File(folder, pack.files.first().name)
        return if (first.name.endsWith(ARCHIVE)) import(first, extras = pack.files.drop(1).map { File(folder, it.name) }) else import(folder, move = true)
    }

    /** Where the pack's files are: [dir] itself, or the one folder inside it that has the models. */
    private fun contentRoot(dir: File): File {
        val direct = dir.listFiles().orEmpty()
        if (direct.any { it.isFile && it.name.endsWith(".onnx") }) return dir
        val nested = direct.filter { d -> d.isDirectory && d.listFiles().orEmpty().any { it.name.endsWith(".onnx") } }
        return nested.singleOrNull() ?: dir
    }

    private fun guessEngine(dir: File): NeuralEngineType {
        val names = dir.list().orEmpty().toList()
        return when {
            names.any { it.startsWith("duration_predictor") } -> NeuralEngineType.SUPERTONIC
            names.any { it.startsWith("vocos") } -> NeuralEngineType.MATCHA
            "voices.bin" in names && dir.name.contains("kitten", ignoreCase = true) -> NeuralEngineType.KITTEN
            "voices.bin" in names -> NeuralEngineType.KOKORO
            else -> NeuralEngineType.PIPER
        }
    }

    private fun packsIn(root: File, kind: PackKind): List<InstalledPack> =
        root.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith(".") }.mapNotNull { read(it, kind) }

    private fun read(dir: File, kind: PackKind): InstalledPack? {
        if (!File(dir, VoicePackManager.COMPLETE_MARKER).isFile) return null
        val info = Properties().apply { File(dir, INFO).takeIf { it.isFile }?.inputStream()?.use { load(it) } }
        val size = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val name = info.getProperty("name") ?: dir.name
        val voice = if (kind != PackKind.Voice) null else voices.firstOrNull { it.id == dir.name } ?: VoicePack(
            id = dir.name, displayName = name,
            engine = NeuralEngineType.entries.firstOrNull { it.name == info.getProperty("engine") } ?: NeuralEngineType.PIPER,
            language = "", approxSizeMb = (size / 1_000_000).toInt(), url = "", sha256 = "", speakers = emptyList(),
        )
        return InstalledPack(
            id = dir.name, name = name, kind = kind, dir = dir, voice = voice,
            listed = info.getProperty("listed") == "true", verified = info.getProperty("verified") == "true", sizeBytes = size,
        )
    }

    private companion object {
        const val ARCHIVE = ".tar.bz2"
        const val INFO = "alal-pack.properties"
    }
}
