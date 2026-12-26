package ai.alal.app.voice.neural

import org.json.JSONObject
import kotlin.math.sqrt

/** A voice NeuTTS can imitate: a few seconds of a real speaker as phonemes and codec tokens. */
class NeuTtsVoice(val name: String, val tag: String, val phonemes: String, val codes: IntArray) {
    fun named(name: String) = NeuTtsVoice(name, tag, phonemes, codes)
}

/** Reads the voices file of the NeuTTS pack. */
object NeuTtsVoices {
    fun parse(json: String): List<NeuTtsVoice> {
        val list = JSONObject(json).getJSONArray("voices")
        return (0 until list.length()).map { i ->
            val o = list.getJSONObject(i)
            val codes = o.getJSONArray("codes")
            NeuTtsVoice(
                name = o.getString("name"),
                tag = o.optString("tag"),
                phonemes = o.getString("phonemes"),
                codes = IntArray(codes.length()) { codes.getInt(it) },
            ).also {
                require(it.phonemes.isNotBlank() && it.codes.isNotEmpty()) { "Voice ${it.name} is empty" }
                require(it.codes.all { c -> c in 0 until NeuTtsSpeech.CODEBOOK }) { "Voice ${it.name} is damaged" }
            }
        }
    }
}

/**
 * Judges what the speech model produced. It samples, so now and then a sentence comes out
 * silent, cut short or rambling on; such a take is thrown away and made again.
 * Pure Kotlin, unit tested.
 */
object NeuTtsSpeech {
    const val SAMPLE_RATE = 24_000
    const val CODES_PER_SECOND = 50
    const val CODEBOOK = 65_536
    const val MAX_TAKES = 3

    private const val WINDOW = SAMPLE_RATE / 50 // 20 ms
    private const val LOUD = 0.01f

    /** Sounds that take time to say: letters, not marks of stress, length or punctuation. */
    fun sounds(phonemes: String): Int = phonemes.count { it.isLetter() && it != 'ː' && it != 'ˈ' && it != 'ˌ' }

    /** Upper limit for one sentence: slow speech is about 8 sounds a second, plus a second of slack. */
    fun maxCodes(phonemes: String): Int = (CODES_PER_SECOND * (1.0 + sounds(phonemes) / 6.0)).toInt().coerceIn(100, 1_500)

    /** Seconds of [pcm] in which something can be heard. */
    fun voicedSeconds(pcm: FloatArray): Float {
        var loud = 0
        var at = 0
        while (at + WINDOW <= pcm.size) {
            var sum = 0.0
            for (i in at until at + WINDOW) sum += pcm[i] * pcm[i]
            if (sqrt(sum / WINDOW) >= LOUD) loud++
            at += WINDOW
        }
        return loud * WINDOW / SAMPLE_RATE.toFloat()
    }

    /** Fast speech is about 25 sounds a second: less voiced time than that means words are missing. */
    fun isUsable(voicedSeconds: Float, codes: Int, phonemes: String): Boolean {
        val sounds = sounds(phonemes)
        if (sounds == 0) return true
        if (codes >= maxCodes(phonemes)) return false // ran into the limit: it never found the end
        return voicedSeconds >= (sounds / 25f).coerceAtLeast(0.12f)
    }
}
