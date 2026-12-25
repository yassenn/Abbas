package ai.alal.desktop.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.sql.Connection

/** The `settings` table: one text value per key, inside the encrypted database. */
class SettingsDao internal constructor(private val connection: Connection) {
    fun all(): Map<String, String> = synchronized(connection) {
        connection.prepareStatement("SELECT key, value FROM settings").use { s ->
            s.executeQuery().use { rows ->
                buildMap { while (rows.next()) put(rows.getString(1), rows.getString(2)) }
            }
        }
    }

    fun put(key: String, value: String) {
        synchronized(connection) {
            connection.prepareStatement("INSERT OR REPLACE INTO settings (key, value) VALUES (?, ?)").use {
                it.setString(1, key)
                it.setString(2, value)
                it.executeUpdate()
            }
        }
    }
}

enum class ThemeChoice(val label: String) {
    System("Match system"),
    Light("Light"),
    Dark("Dark"),
}

/** Everything the person can change in Settings. */
data class AppSettings(
    val theme: ThemeChoice = ThemeChoice.System,
    /** Threads the model uses; 0 means one per physical core. */
    val threads: Int = 0,
    val contextTokens: Int = 8192,
    val temperature: Float = 0.7f,
    /** Instructions given to the model before every conversation. May be empty. */
    val systemPrompt: String = "",
    /** Model file to load when Alal starts. Empty for none. */
    val defaultModelPath: String = "",
    /** Run chat models on the graphics card when there is one. Off by default, as on Android. */
    val useGpu: Boolean = false,
    /** Draw images on the graphics card. Read when Alal starts. */
    val imagesUseGpu: Boolean = false,
) {
    /** The same settings with every number inside what the engine accepts. */
    fun normalized() = copy(
        threads = threads.coerceIn(0, MAX_THREADS),
        contextTokens = CONTEXT_CHOICES.minByOrNull { kotlin.math.abs(it - contextTokens) } ?: 8192,
        temperature = (Math.round(temperature.coerceIn(0f, 2f) * 10) / 10f),
        systemPrompt = systemPrompt.take(MAX_PROMPT_CHARS),
    )

    companion object {
        const val MAX_THREADS = 64
        const val MAX_PROMPT_CHARS = 8000
        val CONTEXT_CHOICES = listOf(2048, 4096, 8192, 16384, 32768)
    }
}

/** Loads the settings from the encrypted store and writes back every change. */
class SettingsRepository(private val dao: SettingsDao) {
    private val _settings = MutableStateFlow(read())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    @Synchronized
    fun update(change: (AppSettings) -> AppSettings) {
        val before = _settings.value
        val after = change(before).normalized()
        if (after == before) return
        if (after.theme != before.theme) dao.put("theme", after.theme.name)
        if (after.threads != before.threads) dao.put("threads", after.threads.toString())
        if (after.contextTokens != before.contextTokens) dao.put("context_tokens", after.contextTokens.toString())
        if (after.temperature != before.temperature) dao.put("temperature", after.temperature.toString())
        if (after.systemPrompt != before.systemPrompt) dao.put("system_prompt", after.systemPrompt)
        if (after.defaultModelPath != before.defaultModelPath) dao.put("default_model_path", after.defaultModelPath)
        if (after.useGpu != before.useGpu) dao.put("use_gpu", after.useGpu.toString())
        if (after.imagesUseGpu != before.imagesUseGpu) dao.put("images_use_gpu", after.imagesUseGpu.toString())
        _settings.value = after
    }

    private fun read(): AppSettings {
        val stored = dao.all()
        val defaults = AppSettings()
        return AppSettings(
            theme = stored["theme"]?.let { name -> ThemeChoice.entries.firstOrNull { it.name == name } } ?: defaults.theme,
            threads = stored["threads"]?.toIntOrNull() ?: defaults.threads,
            contextTokens = stored["context_tokens"]?.toIntOrNull() ?: defaults.contextTokens,
            temperature = stored["temperature"]?.toFloatOrNull() ?: defaults.temperature,
            systemPrompt = stored["system_prompt"] ?: defaults.systemPrompt,
            defaultModelPath = stored["default_model_path"] ?: defaults.defaultModelPath,
            useGpu = stored["use_gpu"] == "true",
            imagesUseGpu = stored["images_use_gpu"] == "true",
        ).normalized()
    }
}
