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
    /** Name of the graphics card the model runs on, or empty when it runs on the processor. */
    val gpu: String = "",
    /** Layers on the graphics card, out of [layerCount]. */
    val gpuLayers: Int = 0,
    val layerCount: Int = 0,
    /** Why the graphics card was not used although it was asked for. Null when all went as asked. */
    val gpuNote: String? = null,
) {
    /** One line for the screen: where the model runs. */
    val runsOn: String
        get() = if (gpu.isEmpty()) "CPU, $threads threads" else {
            val share = if (layerCount > 0 && gpuLayers in 1 until layerCount) "$gpuLayers of $layerCount layers" else "all layers"
            "$gpu, $share; the rest on the CPU with $threads threads"
        }
}

/** How a model is loaded. [threads] 0 means one per physical core. */
data class EngineOptions(
    val threads: Int = 0,
    val contextTokens: Int = 8192,
    /** Use the graphics card when there is one. Off unless the person switched it on. */
    val gpu: Boolean = false,
)

/**
 * A local model that can hold a conversation. The chat screen's state logic talks to this
 * and not to the native code, so it can be tested without a model.
 *
 * Failures are thrown as exceptions whose message can be shown to the person as it is.
 */
interface ChatEngine {
    /** Loads the model file at [path], replacing any loaded model. */
    suspend fun load(path: String, options: EngineOptions = EngineOptions()): LoadedModel

    /**
     * The reply with the model's reasoning switched off, where the model can do that. The agent
     * asks this way, as the Android app does: a model that reasons first can put its tool call
     * inside the reasoning, where it is never read.
     */
    fun replyPlain(messages: List<Pair<String, String>>, maxTokens: Int, temperature: Float): Flow<String> =
        reply(messages, maxTokens, temperature)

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
