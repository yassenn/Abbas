package ai.alal.desktop.chat

import kotlinx.coroutines.flow.Flow

/** Reasoning markers of the loaded model's chat template. */
data class ThinkingMarkers(val supported: Boolean, val start: String, val ends: List<String>) {
    companion object {
        val NONE = ThinkingMarkers(supported = false, start = "", ends = emptyList())
    }
}

/** A model that is loaded and ready to answer. */
data class LoadedModel(
    val name: String,
    val path: String,
    val sizeBytes: Long,
    val threads: Int,
    val contextTokens: Int,
)

/** How a model is loaded. [threads] 0 means one per physical core. */
data class EngineOptions(val threads: Int = 0, val contextTokens: Int = 8192)

/**
 * A local model that can hold a conversation. The chat screen's state logic talks to this
 * and not to the native code, so it can be tested without a model.
 *
 * Failures are thrown as exceptions whose message can be shown to the person as it is.
 */
interface ChatEngine {
    /** Loads the model file at [path], replacing any loaded model. */
    suspend fun load(path: String, options: EngineOptions = EngineOptions()): LoadedModel

    /** Streams the reply to [messages] (role to content, oldest first) piece by piece. */
    fun reply(
        messages: List<Pair<String, String>>,
        maxTokens: Int = DEFAULT_MAX_TOKENS,
        temperature: Float = DEFAULT_TEMPERATURE,
    ): Flow<String>

    fun thinkingMarkers(): ThinkingMarkers

    /** Asks the running reply to end at the next token. Safe to call from any thread. */
    fun stop()

    /** Forgets the conversation the model has cached. */
    suspend fun reset()

    /** Frees the loaded model's memory. Another [load] brings a model back. */
    suspend fun unload() {}

    companion object {
        const val DEFAULT_MAX_TOKENS = 2048
        const val DEFAULT_TEMPERATURE = 0.7f
    }
}
