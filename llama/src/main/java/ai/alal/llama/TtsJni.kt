package ai.alal.llama

/**
 * JNI bridge to the NeuTTS Darija voice: phonemes (espeak-ng) and the speech model that turns
 * them into audio codec tokens. It has its own model and context, separate from the chat model.
 *
 * Call from one thread; only [stop] may be called from another.
 */
object TtsJni {
    /** Sets up the shared backends. Safe to call when the chat engine already did. */
    external fun init(nativeLibDir: String)

    /** False in builds made without the espeak-ng source (scripts/vendor-espeak.sh). */
    external fun available(): Boolean

    /**
     * 0 = ok, 1 = model failed, 2 = context failed, 3 = not a NeuTTS model,
     * above 10 = the phoneme data failed.
     */
    external fun load(modelPath: String, espeakDataDir: String, threads: Int): Int

    /** Loads only the phoneme data, enough for [phonemize]. 0 = ok. Safe to call again. */
    external fun loadPhonemes(espeakDataDir: String): Int

    /** UTF-8 text to UTF-8 phonemes. */
    external fun phonemize(text: ByteArray): ByteArray?

    /** Codec tokens (50 per second) for [phonemes] in the given voice, or null when it failed or was stopped. */
    external fun speak(refPhonemes: ByteArray, refCodes: IntArray, phonemes: ByteArray, maxCodes: Int, seed: Int): IntArray?

    /** Prompt tokens, prompt ms, codes, generation ms of the last [speak]. */
    external fun lastStats(): IntArray

    external fun stop()

    external fun unload()
}
