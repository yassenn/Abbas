package ai.alal.app.voice.neural

enum class NeuralEngineType { KOKORO, PIPER }

data class VoiceSpeaker(val id: Int, val name: String, val tag: String = "")

data class VoicePack(
    val id: String,
    val displayName: String,
    val engine: NeuralEngineType,
    val language: String,
    val approxSizeMb: Int,
    val url: String,
    /** Lowercase hex sha256 of the archive. Empty = not yet pinned; installs are refused. */
    val sha256: String,
    /** Exact archive size in bytes. */
    val sizeBytes: Long = 0L,
    val speakers: List<VoiceSpeaker> = listOf(VoiceSpeaker(0, "Default")),
    /** For packs whose speakers are read from the pack at runtime (empty [speakers]). */
    val speakerCount: Int = 0,
    val recommended: Boolean = false,
) {
    /** Archive file name taken from the URL. */
    val archiveName: String get() = url.substringAfterLast('/')
    val baseUrl: String get() = url.substringBeforeLast('/') + "/"
}

/** Catalogue of downloadable voice packs (NOT the signed model catalogue). */
object VoicePacks {
    private const val RELEASE = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/"

    val all: List<VoicePack> = listOf(
        VoicePack(
            id = "kokoro-int8-multi-lang-v1_1",
            displayName = "Kokoro multi-language (int8)",
            engine = NeuralEngineType.KOKORO,
            language = "multi",
            approxSizeMb = 140,
            url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-multi-lang-v1_1.tar.bz2",
            sha256 = "259c9c8bc906d6078e4e0570421885dabb68b539c2f970fcbb890a58eeaf3e9c",
            sizeBytes = 147_052_523L,
            // 103 speakers; names are read from the pack's own speaker list when present, else "Voice N".
            speakers = emptyList(),
            speakerCount = 103,
        ),
        VoicePack(
            id = "kokoro-en-v0_19",
            displayName = "Kokoro English v0.19",
            engine = NeuralEngineType.KOKORO,
            language = "en",
            approxSizeMb = 310,
            url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-en-v0_19.tar.bz2",
            sha256 = "912804855a04745fa77a30be545b3f9a5d15c4d66db00b88cbcd4921df605ac7",
            sizeBytes = 319_625_534L,
            recommended = true,
            speakers = listOf(
                VoiceSpeaker(0, "Default", "US F"),
                VoiceSpeaker(1, "Bella", "US F"),
                VoiceSpeaker(2, "Nicole", "US F"),
                VoiceSpeaker(3, "Sarah", "US F"),
                VoiceSpeaker(4, "Sky", "US F"),
                VoiceSpeaker(5, "Adam", "US M"),
                VoiceSpeaker(6, "Michael", "US M"),
                VoiceSpeaker(7, "Emma", "UK F"),
                VoiceSpeaker(8, "Isabella", "UK F"),
                VoiceSpeaker(9, "George", "UK M"),
                VoiceSpeaker(10, "Lewis", "UK M"),
            ),
        ),
        VoicePack(
            id = "vits-piper-en_US-lessac-medium",
            displayName = "Piper English (US) - Lessac",
            engine = NeuralEngineType.PIPER,
            language = "en-US",
            approxSizeMb = 65,
            url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-en_US-lessac-medium.tar.bz2",
            sha256 = "9e3febfacf0abf4270172d2958bcec246032b7e88efc2720840cc80c93de334e",
            sizeBytes = 67_230_653L,
            speakers = listOf(VoiceSpeaker(0, "Lessac", "US F")),
        ),
        VoicePack(
            id = "vits-piper-en_GB-alan-medium",
            displayName = "Piper English (GB) - Alan",
            engine = NeuralEngineType.PIPER,
            language = "en-GB",
            approxSizeMb = 65,
            url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-en_GB-alan-medium.tar.bz2",
            sha256 = "a48d4017da0f77668b27bed63fe6e04dd64c6397e1fadad4f460efb0ef7c9012",
            sizeBytes = 67_220_121L,
            speakers = listOf(VoiceSpeaker(0, "Alan", "UK M")),
        ),
    )

    fun byId(id: String?): VoicePack? = all.firstOrNull { it.id == id }
}
