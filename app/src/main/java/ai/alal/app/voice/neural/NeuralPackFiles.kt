package ai.alal.app.voice.neural

import java.io.File

/** Files of an extracted voice pack, discovered at runtime (no hard-coded per-pack file names). */
data class NeuralPackFiles(
    val model: String,
    val voices: String?,
    val tokens: String,
    val espeakData: String,
    val lexicons: List<String>,
    val dictDir: String?,
    /** Matcha: the vocoder model. */
    val vocoder: String? = null,
    /** Supertonic: its parts by role (duration, text, vector, vocoder, json, indexer, voice). */
    val parts: Map<String, String> = emptyMap(),
) {
    companion object {
        /**
         * Scans [dir] (and, defensively, one level of sub-folders in case an archive's top folder was kept)
         * for *.onnx / voices.bin / tokens.txt / espeak-ng-data / lexicon*.txt / dict.
         * Throws [IllegalStateException] naming what is missing and what was found.
         */
        fun discover(dir: File, engine: NeuralEngineType): NeuralPackFiles {
            val root = locateRoot(dir)
            val files = root.listFiles()?.toList().orEmpty()
            if (engine == NeuralEngineType.SUPERTONIC) return supertonic(files)
            val models = files.filter { it.isFile && it.name.endsWith(".onnx") }
            // Matcha ships the voice ("model-steps-N.onnx") and a separate vocoder ("vocos-*.onnx").
            val vocoder = if (engine == NeuralEngineType.MATCHA) models.firstOrNull { it.name.startsWith("vocos") } else null
            val onnx = models.filter { it != vocoder }.minByOrNull { it.name.length }
            val tokens = files.firstOrNull { it.isFile && it.name == "tokens.txt" }
            val espeak = files.firstOrNull { it.isDirectory && it.name == "espeak-ng-data" }
            val voices = files.firstOrNull { it.isFile && it.name == "voices.bin" }
            val lexicons = files.filter { it.isFile && it.name.startsWith("lexicon") && it.name.endsWith(".txt") }
                .map { it.path }.sorted()
            val dict = files.firstOrNull { it.isDirectory && it.name == "dict" }
            val missing = ArrayList<String>()
            if (onnx == null) missing += "*.onnx model"
            if (tokens == null) missing += "tokens.txt"
            if (espeak == null) missing += "espeak-ng-data"
            if ((engine == NeuralEngineType.KOKORO || engine == NeuralEngineType.KITTEN) && voices == null) missing += "voices.bin"
            if (engine == NeuralEngineType.MATCHA && vocoder == null) missing += "vocos vocoder"
            if (missing.isNotEmpty()) {
                val found = files.joinToString(", ") { it.name }.ifEmpty { "nothing" }
                throw IllegalStateException("Voice pack incomplete: missing ${missing.joinToString(", ")} (found: $found)")
            }
            return NeuralPackFiles(
                model = onnx!!.path,
                voices = voices?.path,
                tokens = tokens!!.path,
                espeakData = espeak!!.path,
                lexicons = lexicons,
                dictDir = dict?.path,
                vocoder = vocoder?.path,
            )
        }

        private fun supertonic(files: List<File>): NeuralPackFiles {
            fun find(prefix: String, suffix: String) =
                files.firstOrNull { it.isFile && it.name.startsWith(prefix) && it.name.endsWith(suffix) }
            val wanted = linkedMapOf(
                "duration" to find("duration_predictor", ".onnx"),
                "text" to find("text_encoder", ".onnx"),
                "vector" to find("vector_estimator", ".onnx"),
                "vocoder" to find("vocoder", ".onnx"),
                "json" to find("tts", ".json"),
                "indexer" to find("unicode_indexer", ".bin"),
                "voice" to find("voice", ".bin"),
            )
            val missing = wanted.filterValues { it == null }.keys
            if (missing.isNotEmpty()) {
                val found = files.joinToString(", ") { it.name }.ifEmpty { "nothing" }
                throw IllegalStateException("Voice pack incomplete: missing ${missing.joinToString(", ")} (found: $found)")
            }
            return NeuralPackFiles(
                model = wanted["text"]!!.path, voices = wanted["voice"]!!.path, tokens = "", espeakData = "",
                lexicons = emptyList(), dictDir = null, parts = wanted.mapValues { it.value!!.path },
            )
        }

        private fun locateRoot(dir: File): File {
            val direct = dir.listFiles().orEmpty()
            if (direct.any { it.isFile && it.name.endsWith(".onnx") }) return dir
            val nested = direct.filter { it.isDirectory && it.listFiles().orEmpty().any { f -> f.name.endsWith(".onnx") } }
            return nested.singleOrNull() ?: dir
        }
    }
}

/** Speaker lists for packs. Pure Kotlin. */
object VoiceSpeakers {
    private val NAMED = Regex("^(\\d+)\\s*[:,\\t=]?\\s*(\\S+)")
    private val CODED = Regex("^([a-z])([fm])_(.+)$")
    private val LANG = mapOf(
        'a' to "US", 'b' to "UK", 'e' to "ES", 'f' to "FR", 'h' to "HI",
        'i' to "IT", 'j' to "JA", 'p' to "PT", 'z' to "ZH",
    )

    /** "af_maple" -> VoiceSpeaker(id, "Maple", "US F"); anything else keeps the raw name. */
    fun describe(id: Int, raw: String): VoiceSpeaker {
        val m = CODED.matchEntire(raw.trim().lowercase())
        if (m == null) return VoiceSpeaker(id, raw.trim().ifEmpty { "Voice $id" })
        val lang = LANG[m.groupValues[1][0]] ?: m.groupValues[1].uppercase()
        val gender = if (m.groupValues[2] == "f") "F" else "M"
        val name = m.groupValues[3].replace('_', ' ').replaceFirstChar { it.uppercase() }
        return VoiceSpeaker(id, name, "$lang $gender")
    }

    /** Parses a pack's own speaker-name file: "0 af_maple", "0,af_maple" or one name per line. */
    fun parseList(lines: List<String>): List<VoiceSpeaker> {
        val out = ArrayList<VoiceSpeaker>()
        for (line in lines.map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }) {
            val m = NAMED.find(line)
            if (m != null) out += describe(m.groupValues[1].toInt(), m.groupValues[2])
            else out += describe(out.size, line)
        }
        return out
    }

    private fun listFile(dir: File): File? =
        dir.listFiles().orEmpty().firstOrNull {
            it.isFile && it.name.endsWith(".txt") && it.name != "tokens.txt" && !it.name.startsWith("lexicon") &&
                (it.name.startsWith("speaker") || it.name.startsWith("voices"))
        }

    /** All speakers of [pack]. Multi-speaker packs without a list in [dir] get "Voice N". */
    fun forPack(pack: VoicePack, dir: File?): List<VoiceSpeaker> {
        if (pack.speakers.isNotEmpty()) return pack.speakers
        val parsed = dir?.let { d -> listFile(d)?.let { parseList(it.readLines()) } }.orEmpty()
        if (parsed.isNotEmpty()) return parsed
        return (0 until pack.speakerCount.coerceAtLeast(1)).map { VoiceSpeaker(it, "Voice $it") }
    }

    const val SAMPLE_DARIJA = "السلام عليكم. هكا غادي نقرا ليك الأجوبة."
    const val PREVIEW_PREFIX = "Hi, I'm "
    fun sample(name: String): String = "$PREVIEW_PREFIX$name. This is how I'll read your replies."
}
