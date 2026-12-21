package ai.alal.llama

/**
 * JNI bridge to llama.cpp native library.
 *
 * All methods are called from a single dedicated thread — the caller
 * is responsible for ensuring thread safety.
 */
object LlamaJni {

    /** Initialize llama backend and load CPU backend variants. */
    external fun init(nativeLibDir: String)

    /** Load a GGUF model from the given file path. Returns 0 on success. */
    external fun loadModel(modelPath: String): Int

    /** Layers to put on the GPU at the next [loadModel]: 0 = CPU only, negative = all. */
    external fun setGpuLayers(n: Int)

    /** Whether the loaded model is on the GPU (false after a fall back to the CPU). */
    external fun onGpu(): Boolean

    /** GPU devices the packaged backends offer; empty when there are none. */
    external fun gpuDevices(): String

    /**
     * Create inference context. [nThreadsBatch] is used for prompt evaluation and
     * [nThreads] for token-by-token generation. Returns 0 on success.
     */
    external fun createContext(nCtx: Int, nThreads: Int, nThreadsBatch: Int, nBatch: Int): Int

    /** Set sampling parameters (temperature, top_p, seed). */
    external fun setSamplerParams(temp: Float, topP: Float, seed: Int)

    /**
     * Counts and timings of the last [submitMessages], never prompt content:
     * [promptTokens, reusedTokens, evaluatedTokens, droppedTurns, renderMs, prefillMs].
     */
    external fun lastSubmitStats(): IntArray?

    /** Clear chat history and KV cache. */
    external fun resetChat()

    /**
     * Submit a conversation history as JSON and prepare for generation.
     *
     * JSON format: {"messages":[{"role":"user","content":"..."},{"role":"assistant","content":"..."},...]}
     * [enableThinking] false suppresses the model's reasoning trace (search mode).
     * The longest token prefix shared with the previous submission stays in the KV
     * cache, so a follow-up turn only evaluates what is new.
     * Returns 0 on success.
     */
    external fun submitMessages(messagesJson: String, maxTokens: Int, enableThinking: Boolean): Int

    /**
     * Get the next generated token as raw UTF-8 bytes.
     * Returns null when generation is complete or stopped; an empty array
     * means the token produced no visible output (e.g. a control token).
     */
    external fun nextToken(): ByteArray?

    /** Request generation to stop at the next token boundary. */
    external fun stopGeneration()

    /**
     * Reasoning delimiters declared by the loaded model's chat template, as JSON:
     * `{"thinking":bool,"start":"...","ends":["..."]}`.
     */
    external fun getThinkingTags(): String

    /** Unload model and free context resources. */
    external fun unload()

    /** Shutdown llama backend completely. */
    external fun shutdown()

    /** Get system info string (CPU features, backends). */
    external fun systemInfo(): String
}