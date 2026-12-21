package ai.alal.llama

/**
 * JNI bridge to on-device speech recognition with an audio language model (llama.cpp's
 * multimodal stack). It has its own model and context, separate from the chat model.
 *
 * Call from one thread; only [stop] may be called from another.
 */
object AsrJni {
    /** Sets up the shared backends. Safe to call when the chat engine already did. */
    external fun init(nativeLibDir: String)

    /** 0 = ok, 1 = model failed, 2 = context failed, 3 = audio projector failed. */
    external fun load(modelPath: String, mmprojPath: String, threads: Int): Int

    /** Sample rate the loaded model expects, or 0. */
    external fun sampleRate(): Int

    /** The model's raw answer as UTF-8, or null when it failed or was stopped. */
    external fun transcribe(pcm: FloatArray, count: Int, maxTokens: Int): ByteArray?

    external fun stop()

    external fun unload()
}
