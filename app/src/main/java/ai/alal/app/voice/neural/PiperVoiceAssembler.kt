package ai.alal.app.voice.neural

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Turns a Piper voice as its author publishes it (model.onnx, its JSON description and the
 * espeak-ng phoneme data) into the layout the speech engine loads: tokens.txt, an
 * espeak-ng-data folder, and a model that carries the facts the engine asks for (sample
 * rate, speaker count, phoneme voice). Everything happens on the phone, from files whose
 * checksums were already verified.
 */
object PiperVoiceAssembler {
    const val MODEL_FILE = "model.onnx"
    const val CONFIG_FILE = "model.onnx.json"
    const val ESPEAK_ARCHIVE = "espeak-ng-data.tar.bz2"

    fun assemble(dir: File) {
        val config = File(dir, CONFIG_FILE)
        val model = File(dir, MODEL_FILE)
        val archive = File(dir, ESPEAK_ARCHIVE)
        if (!config.isFile || !model.isFile || !archive.isFile) throw IOException("Voice pack is incomplete")
        val json = config.readText()
        File(dir, "tokens.txt").writeText(tokens(json))
        FileOutputStream(model, true).use { it.write(metadata(json)) }
        VoicePackManager.extractTarBz2(archive, File(dir, "espeak-ng-data"))
        archive.delete()
    }

    /**
     * tokens.txt: one "symbol id" line per phoneme. Symbols longer than one character are
     * left out, as the engine's own converter does: it reads one character at a time.
     */
    fun tokens(configJson: String): String {
        val map = JSONObject(configJson).getJSONObject("phoneme_id_map")
        val rows = ArrayList<Pair<String, Int>>()
        for (symbol in map.keys()) {
            if (symbol.codePointCount(0, symbol.length) != 1) continue
            rows += symbol to map.getJSONArray(symbol).getInt(0)
        }
        rows.sortBy { it.second }
        return rows.joinToString("") { "${it.first} ${it.second}\n" }
    }

    /**
     * The metadata entries to append to the model file. An ONNX model is a protocol buffer
     * message, and repeated fields may simply follow at the end of one, so the entries are
     * added without rewriting the file (field 14, metadata_props: key = 1, value = 2).
     */
    fun metadata(configJson: String): ByteArray {
        val root = JSONObject(configJson)
        val entries = listOf(
            "model_type" to "vits",
            "comment" to "piper",
            "language" to (root.optJSONObject("language")?.optString("name_english").orEmpty().ifEmpty { "unknown" }),
            "voice" to root.getJSONObject("espeak").getString("voice"),
            "has_espeak" to "1",
            "n_speakers" to root.getInt("num_speakers").toString(),
            "sample_rate" to root.getJSONObject("audio").getInt("sample_rate").toString(),
        )
        val out = ByteArrayOutputStream()
        for ((key, value) in entries) {
            val entry = ByteArrayOutputStream()
            field(entry, 1, key.toByteArray(Charsets.UTF_8))
            field(entry, 2, value.toByteArray(Charsets.UTF_8))
            field(out, 14, entry.toByteArray())
        }
        return out.toByteArray()
    }

    private fun field(out: ByteArrayOutputStream, number: Int, data: ByteArray) {
        out.write((number shl 3) or 2)
        var n = data.size
        while (true) {
            val b = n and 0x7f
            n = n ushr 7
            if (n != 0) out.write(b or 0x80) else {
                out.write(b)
                break
            }
        }
        out.write(data)
    }
}
