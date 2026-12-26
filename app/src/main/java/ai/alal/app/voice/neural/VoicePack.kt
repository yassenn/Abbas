package ai.alal.app.voice.neural

enum class NeuralEngineType(val label: String) {
    KOKORO("Kokoro"), PIPER("Piper"), MATCHA("Matcha"), KITTEN("Kitten"), SUPERTONIC("Supertonic"), NEUTTS("NeuTTS")
}

/** A file a pack needs that is published apart from its archive (Matcha's vocoder). */
data class PackExtra(val url: String, val sha256: String, val sizeBytes: Long) {
    val fileName: String get() = url.substringAfterLast('/')
    val baseUrl: String get() = url.substringBeforeLast('/') + "/"
}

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
    /** One line shown under the pack: who it suits, or why it is no longer offered. */
    val note: String = "",
    /** Licence of the voice data, as stated on the voice's own model card. */
    val license: String = "",
    /** No longer offered for download; listed only while it is installed. */
    val retired: Boolean = false,
    /** Downloaded and checked after the archive, then placed next to its files. */
    val extraFiles: List<PackExtra> = emptyList(),
    /**
     * For a Piper voice published as plain files instead of one ready-made archive: the
     * model, its JSON description and the phoneme data, each with its own checksum. The pack
     * is put together on the phone ([PiperVoiceAssembler]). [url] and [sha256] are then unused.
     */
    val files: List<ai.alal.app.voice.stt.PackFile> = emptyList(),
) {
    val downloadable: Boolean get() = if (files.isEmpty()) sha256.isNotBlank() else files.all { it.sha256.isNotBlank() }

    /** Archive file name taken from the URL. */
    val archiveName: String get() = url.substringAfterLast('/')
    val baseUrl: String get() = url.substringBeforeLast('/') + "/"
}

/** Catalogue of downloadable voice packs (NOT the signed model catalogue). */
object VoicePacks {
    private const val RELEASE = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/"

    const val DARIJA_ID = "piper-ary_MA-darija_m1-medium-v2"
    private const val DARIJA_REPO =
        "https://huggingface.co/maromoya/piper-darija/resolve/9fa37c6957d4bb2aee84ef39fe4806dde15f3056/"

    private const val NON_COMMERCIAL =
        "No longer offered: its voice data is not licensed for commercial use. Kept because it is on your phone."

    /**
     * Order matters: the first installed pack is the default voice. Piper voices run faster
     * than real time on low-end phones; Kokoro sounds more natural but is about 3x slower
     * than real time there (docs/tts/TTS.md). Licences are the ones on each voice's model card.
     */
    val all: List<VoicePack> = listOf(
        VoicePack(
            id = "vits-piper-en_US-ljspeech-medium",
            displayName = "Piper English (US) - LJ",
            engine = NeuralEngineType.PIPER,
            language = "en-US",
            approxSizeMb = 64,
            url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-en_US-ljspeech-medium.tar.bz2",
            sha256 = "3dfb4b759d8be032a4903a9538d128b0fda2a06ab1de6cbc2d93a97e2dd83dba",
            sizeBytes = 67_169_893L,
            speakers = listOf(VoiceSpeaker(0, "LJ", "US F")),
            recommended = true,
            note = "Fast on any phone. Clear, natural reading voice.",
            license = "Public domain (LJ Speech)",
        ),
        VoicePack(
            id = "vits-piper-en_US-kristin-medium",
            displayName = "Piper English (US) - Kristin",
            engine = NeuralEngineType.PIPER,
            language = "en-US",
            approxSizeMb = 64,
            url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-en_US-kristin-medium.tar.bz2",
            sha256 = "c2206f572df2956c50b1ae3367eebce3853c663e890cba8048cd62b1e4dbe6c7",
            sizeBytes = 67_259_230L,
            speakers = listOf(VoiceSpeaker(0, "Kristin", "US F")),
            note = "Fast on any phone.",
            license = "Public domain (LibriVox)",
        ),
        VoicePack(
            id = "vits-piper-en_US-norman-medium",
            displayName = "Piper English (US) - Norman",
            engine = NeuralEngineType.PIPER,
            language = "en-US",
            approxSizeMb = 64,
            url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-en_US-norman-medium.tar.bz2",
            sha256 = "1f32065d480abe9abc7c7f91442125d0b34c1cc065d1e600466cac408eabf3b8",
            sizeBytes = 67_203_672L,
            speakers = listOf(VoiceSpeaker(0, "Norman", "US M")),
            note = "Fast on any phone.",
            license = "Public domain (LibriVox)",
        ),
        VoicePack(
            id = "vits-piper-en_GB-cori-medium",
            displayName = "Piper English (GB) - Cori",
            engine = NeuralEngineType.PIPER,
            language = "en-GB",
            approxSizeMb = 64,
            url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-en_GB-cori-medium.tar.bz2",
            sha256 = "49c9a5361bbdd95d7ca9687c4de11e5908481f65e7c7c368960df79949fdac2b",
            sizeBytes = 67_257_412L,
            speakers = listOf(VoiceSpeaker(0, "Cori", "UK F")),
            note = "Fast on any phone.",
            license = "CC BY 4.0 (Hi-Fi Multi-Speaker English TTS Dataset, NVIDIA)",
        ),
        // Timings below: first clause of a reply on a Galaxy S25 (docs/perf).
        VoicePack(
            id = "kitten-mini-en-v0_8",
            displayName = "Kitten mini English",
            engine = NeuralEngineType.KITTEN,
            language = "en",
            approxSizeMb = 75,
            url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kitten-mini-en-v0_8.tar.bz2",
            sha256 = "518f9b130320f690d5b5476df77bde4215fca67773cda16710318e5081234b9d",
            sizeBytes = 67_547_594L,
            speakers = emptyList(),
            speakerCount = 8,
            note = "Expressive. Eight voices. About 1.3 s to start speaking on a recent phone.",
            license = "Apache-2.0",
        ),
        VoicePack(
            id = "kitten-nano-en-v0_8-int8",
            displayName = "Kitten nano English",
            engine = NeuralEngineType.KITTEN,
            language = "en",
            approxSizeMb = 35,
            url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kitten-nano-en-v0_8-int8.tar.bz2",
            sha256 = "6fa5be852612ce761094ba74ee6123b4fc4acfefa79bf64dc63acae4a83af2fd",
            sizeBytes = 31_220_690L,
            speakers = emptyList(),
            speakerCount = 8,
            note = "Smallest download. Eight voices. About 0.7 s to start speaking on a recent phone.",
            license = "Apache-2.0",
        ),
        VoicePack(
            id = "matcha-icefall-en_US-ljspeech",
            displayName = "Matcha English (US) - LJ",
            engine = NeuralEngineType.MATCHA,
            language = "en-US",
            approxSizeMb = 130,
            url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/matcha-icefall-en_US-ljspeech.tar.bz2",
            sha256 = "717def62b56028ff489cbc84c769b177c861467ee79684982901a784d539260c",
            sizeBytes = 76_739_781L,
            extraFiles = listOf(
                PackExtra(
                    url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/vocoder-models/vocos-22khz-univ.onnx",
                    sha256 = "0574a135aa1db2de6e181050db2ec528496cacd4a4701fc5d7faf9f9804c0081",
                    sizeBytes = 53_884_024L,
                ),
            ),
            speakers = listOf(VoiceSpeaker(0, "LJ", "US F")),
            note = "As fast as Piper (about 0.3 s to start speaking), one voice.",
            license = "LJ Speech data is public domain; training code Apache-2.0; no licence file with the weights",
        ),
        VoicePack(
            id = "sherpa-onnx-supertonic-3-tts-int8-2026-05-11",
            displayName = "Supertonic 3",
            engine = NeuralEngineType.SUPERTONIC,
            language = "multi",
            approxSizeMb = 135,
            url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/sherpa-onnx-supertonic-3-tts-int8-2026-05-11.tar.bz2",
            sha256 = "82fa96f91c4ef8abaae3a14a3f4153facf88bed821d1f7331cec2700f432c427",
            sizeBytes = 128_774_318L,
            speakers = emptyList(),
            speakerCount = 10,
            note = "Natural and quick: about 0.6 s to start speaking on a recent phone. Ten voices. Reads English for now.",
            license = "OpenRAIL-M (model, use restrictions apply); MIT (code)",
        ),
        VoicePack(
            id = DARIJA_ID,
            displayName = "Piper Darija (Morocco) - M1",
            engine = NeuralEngineType.PIPER,
            language = "ary-MA",
            approxSizeMb = 71,
            url = "",
            sha256 = "",
            sizeBytes = 63_516_051L + 5_214L + 7_252_012L,
            speakers = listOf(VoiceSpeaker(0, "M1", "MA M")),
            note = "Moroccan Darija in Arabic letters. Used for voice conversation in Darija.",
            license = "CC BY 4.0 (maromoya; data: DODa / AtlasIA, Jip7e)",
            files = listOf(
                ai.alal.app.voice.stt.PackFile(
                    name = PiperVoiceAssembler.MODEL_FILE,
                    url = DARIJA_REPO + "ary_MA-darija_m1-medium-v2.onnx",
                    sha256 = "c73cc15a9c34746c8a17347a5e8a6fb03ba4f7f0681c34c36d3a42eb7279778b",
                    sizeBytes = 63_516_051L,
                ),
                ai.alal.app.voice.stt.PackFile(
                    name = PiperVoiceAssembler.CONFIG_FILE,
                    url = DARIJA_REPO + "ary_MA-darija_m1-medium-v2.onnx.json",
                    sha256 = "582170a9ea75a63db14983f38629358a168d1b16e93f82ab2db0374acd446503",
                    sizeBytes = 5_214L,
                ),
                ai.alal.app.voice.stt.PackFile(
                    name = PiperVoiceAssembler.ESPEAK_ARCHIVE,
                    url = RELEASE + "espeak-ng-data.tar.bz2",
                    sha256 = "4135ccf82e1f40613491c0874d4945ae9e9c7840933d8e25a6f9e003d9ebf533",
                    sizeBytes = 7_252_012L,
                ),
            ),
        ),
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
            note = "Many languages. Needs a fast phone: slower than real time on low-end ones.",
            license = "Apache-2.0",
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
            note = "Most natural. Needs a fast phone: about 3x slower than real time on low-end ones.",
            license = "Apache-2.0",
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
            note = NON_COMMERCIAL,
            license = "Blizzard 2013 (Lessac) research licence",
            retired = true,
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
            note = NON_COMMERCIAL,
            license = "All rights reserved (Mycroft AI), not for commercial use",
            retired = true,
        ),
    )

    fun byId(id: String?): VoicePack? = all.firstOrNull { it.id == id }

    /** The voice for a conversation language code ("ary"), when one is on offer. */
    fun forLanguage(code: String): VoicePack? = all.firstOrNull { !it.retired && it.language.startsWith(code) }

    /** Packs to list: everything on offer, plus retired packs that are still installed. */
    fun offered(installed: Collection<VoicePack>): List<VoicePack> = all.filter { !it.retired || it in installed }
}
