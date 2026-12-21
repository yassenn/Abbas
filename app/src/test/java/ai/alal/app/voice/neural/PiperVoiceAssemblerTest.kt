package ai.alal.app.voice.neural

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PiperVoiceAssemblerTest {
    private val config = """{"audio": {"sample_rate": 22050}, "espeak": {"voice": "ar"}, "num_speakers": 1,
        "language": {"name_english": "Moroccan Arabic (Darija)"},
        "phoneme_id_map": {"_": [0], "^": [1], "$": [2], " ": [3], "a": [14], "aɪ": [161], "ʕ": [120]}}"""

    @Test fun tokensListSingleCharacterSymbolsById() {
        assertEquals("_ 0\n^ 1\n$ 2\n  3\na 14\nʕ 120\n", PiperVoiceAssembler.tokens(config))
    }

    /** The bytes a reference implementation appends for the same description. */
    @Test fun metadataMatchesTheReferenceEncoding() {
        val expected = "72120a0a6d6f64656c5f7479706512047669747372100a07636f6d6d656e741205706970657272240a086c616e6775" +
            "61676512184d6f726f6363616e204172616269632028446172696a6129720b0a05766f69636512026172720f0a0a6861735f6573" +
            "7065616b120131720f0a0a6e5f737065616b65727312013172140a0b73616d706c655f7261746512053232303530"
        assertEquals(expected, PiperVoiceAssembler.metadata(config).joinToString("") { "%02x".format(it) })
    }

    @Test fun theDarijaVoiceIsPinnedFileByFile() {
        val pack = VoicePacks.byId(VoicePacks.DARIJA_ID)
        assertNotNull(pack)
        assertTrue(pack!!.downloadable)
        assertEquals(pack, VoicePacks.forLanguage("ary"))
        assertEquals(
            setOf(PiperVoiceAssembler.MODEL_FILE, PiperVoiceAssembler.CONFIG_FILE, PiperVoiceAssembler.ESPEAK_ARCHIVE),
            pack.files.map { it.name }.toSet(),
        )
        for (f in pack.files) assertTrue(Regex("[0-9a-f]{64}").matches(f.sha256))
        assertEquals(pack.sizeBytes, pack.files.sumOf { it.sizeBytes })
        // Every other pack is still one archive with its own checksum.
        assertTrue(VoicePacks.all.filter { it.files.isEmpty() }.all { it.downloadable })
    }
}
