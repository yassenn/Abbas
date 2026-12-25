package ai.alal.app.ui.settings

/** The nine systems of the Settings hub (hub -> system page -> controls). Pure Kotlin: no Android types. */
enum class SettingsSystem(val title: String, val blurb: String) {
    MODEL("Model & generation", "Loaded model and sampling"),
    CHAT("Chat & prompts", "System prompt and presets"),
    VOICE("Voice", "Input, read-aloud and voice packs"),
    PHONE("Phone data", "Sources, context mode and budget"),
    SUMMARIES("Summaries", "Schedule, options and saved prompts"),
    PRIVACY("Privacy & network", "Tor, proxy and HTTPS-only"),
    CATALOGUE("Models & catalogue", "Signed model list updates"),
    APPEARANCE("Appearance", "Theme and animated backdrop"),
    STORAGE("Storage", "Clear chats, data and voice packs"),
    ABOUT("About", "Version and licences")
}

/** One searchable control. [keywords] are extra words a user might type that the label lacks. */
data class SettingEntry(
    val id: String,
    val system: SettingsSystem,
    val label: String,
    val description: String,
    val keywords: List<String> = emptyList()
)

object SettingsRegistry {
    val entries: List<SettingEntry> = listOf(
        // Model & generation
        SettingEntry("model.current", SettingsSystem.MODEL, "Loaded model", "Which model answers your chats", listOf("llm", "switch", "download", "gguf")),
        SettingEntry("model.params", SettingsSystem.MODEL, "Generation parameters", "Temperature, top P, penalties, max tokens, seed", listOf("temperature", "top p", "sampling", "creativity", "max tokens", "seed", "penalty")),
        SettingEntry("model.processor", SettingsSystem.MODEL, "Processor", "Run models on the graphics chip or the main processor", listOf("gpu", "cpu", "graphics", "speed", "fast", "lag", "adreno", "opencl")),
        SettingEntry("model.thinking", SettingsSystem.MODEL, "Thinking mode", "Let reasoning models think before answering", listOf("reasoning", "think")),
        // Chat & prompts
        SettingEntry("chat.systemPrompt", SettingsSystem.CHAT, "System prompt", "Persona, style and options the assistant follows", listOf("persona", "style", "instructions", "personality")),
        SettingEntry("chat.customInstructions", SettingsSystem.CHAT, "Custom instructions", "Your own standing instructions", listOf("system prompt", "rules")),
        SettingEntry("chat.promptBuilder", SettingsSystem.CHAT, "Prompt builder presets", "Presets saved from the prompt builder in the composer", listOf("preset", "template", "builder")),
        SettingEntry("chat.documents", SettingsSystem.CHAT, "Documents", "Files you attached to chats", listOf("pdf", "files", "attachments", "rag")),
        // Voice
        SettingEntry("voice.input", SettingsSystem.VOICE, "Voice input", "Dictate messages on-device", listOf("microphone", "dictation", "speech to text", "mic")),
        SettingEntry("voice.autoRead", SettingsSystem.VOICE, "Read replies aloud", "Speak each finished reply automatically", listOf("tts", "text to speech", "auto read")),
        SettingEntry("voice.rate", SettingsSystem.VOICE, "Speech rate", "How fast replies are spoken", listOf("speed", "slow", "fast")),
        SettingEntry("voice.engine", SettingsSystem.VOICE, "Voice engine", "Natural (neural) or system voice", listOf("neural", "natural", "system", "kokoro", "piper", "sherpa")),
        SettingEntry("voice.speaker", SettingsSystem.VOICE, "Speaker", "Which voice of the installed pack speaks", listOf("voice", "pack", "accent")),
        SettingEntry("voice.language", SettingsSystem.VOICE, "Conversation language", "Talk with Alal in English or Moroccan Darija", listOf("arabic", "darija", "moroccan", "language", "عربية", "دارجة")),
        SettingEntry("voice.packs", SettingsSystem.VOICE, "Voice packs", "Download or delete natural voice packs", listOf("download", "delete", "kokoro", "piper", "install")),
        // Phone data
        SettingEntry("phone.sources", SettingsSystem.PHONE, "Collection sources", "Messages, calls, notifications, files, calendar and more", listOf("sms", "calls", "notifications", "calendar", "health", "location", "usage", "screen", "permissions")),
        SettingEntry("phone.collected", SettingsSystem.PHONE, "View collected data", "See what has been collected on this phone", listOf("browse", "inspect", "records")),
        SettingEntry("phone.email", SettingsSystem.PHONE, "Email & import", "Email accounts, imports and DM apps", listOf("imap", "outlook", "gmail", "mail", "import", "dm")),
        SettingEntry("phone.contextMode", SettingsSystem.PHONE, "Context mode", "When your phone data is added to chats", listOf("smart", "always", "off", "auto data")),
        SettingEntry("phone.budget", SettingsSystem.PHONE, "Data budget", "Share of the model context phone data may use", listOf("percent", "context", "tokens", "limit")),
        SettingEntry("phone.tools", SettingsSystem.PHONE, "Data tools", "Allow the model to look up phone data with tools", listOf("tool calling", "functions", "search")),
        SettingEntry("phone.write", SettingsSystem.PHONE, "Write access", "Let the app act on your phone", listOf("calendar", "contacts", "create", "permissions")),
        // Summaries
        SettingEntry("summaries.background", SettingsSystem.SUMMARIES, "Background summaries", "Summarize automatically while charging", listOf("schedule", "automatic", "worker")),
        SettingEntry("summaries.options", SettingsSystem.SUMMARIES, "Summary options", "Length, language and instructions", listOf("instructions", "length", "language")),
        SettingEntry("summaries.presets", SettingsSystem.SUMMARIES, "Saved summary prompts", "Add, rename or delete saved prompts", listOf("preset", "prompt", "add")),
        SettingEntry("summaries.schedule", SettingsSystem.SUMMARIES, "Summary schedule", "How often background summaries run and the next run", listOf("interval", "hours", "charging", "next run", "digest")),
        SettingEntry("summaries.sources", SettingsSystem.SUMMARIES, "Summary sources", "Which sources feed summaries and the time range covered", listOf("exclude", "scope", "include", "24 hours", "week")),
        SettingEntry("summaries.style", SettingsSystem.SUMMARIES, "Summary style", "Model, length, grouping and tone with a live example", listOf("model", "length", "brief", "detailed", "grouping", "tone", "casual", "professional")),
        SettingEntry("summaries.runNow", SettingsSystem.SUMMARIES, "Run summary now", "Start a summary immediately", listOf("summarize", "generate", "digest")),
        SettingEntry("summaries.reset", SettingsSystem.SUMMARIES, "Reset summary options", "Restore summary options to defaults", listOf("defaults", "restore", "reset")),
        SettingEntry("summaries.erase", SettingsSystem.SUMMARIES, "Erase collected data", "Delete everything collected, summaries and to-dos", listOf("delete", "wipe", "privacy")),
        // Privacy & network
        SettingEntry("privacy.network", SettingsSystem.PRIVACY, "Network privacy", "Tor, proxy and HTTPS-only for downloads", listOf("tor", "proxy", "socks", "https", "onion", "vpn")),
        SettingEntry("privacy.cloud", SettingsSystem.PRIVACY, "Cloud models", "Optional: answer chats with a cloud service using your own key", listOf("openrouter", "deepseek", "groq", "gemini", "mistral", "cerebras", "api key", "online", "cloud")),
        SettingEntry("privacy.offline", SettingsSystem.PRIVACY, "On-device processing", "Chats and phone data stay on this phone", listOf("offline", "local", "uploads")),
        // Models & catalogue
        SettingEntry("catalogue.autoUpdate", SettingsSystem.CATALOGUE, "Keep model list updated", "Weekly signed catalogue check on Wi-Fi", listOf("auto update", "catalog", "refresh", "check now", "wifi")),
        // Storage
        SettingEntry("appearance.theme", SettingsSystem.APPEARANCE, "Theme", "Alal, Sunny, Cloudy, Rainy, Snowy or automatic by weather", listOf("colour", "color", "weather", "sunny", "cloudy", "rainy", "snowy", "dark", "light", "look")),
        SettingEntry("appearance.animation", SettingsSystem.APPEARANCE, "Animated backdrop", "Subtle moving weather behind the app", listOf("motion", "animation", "reduce motion", "background")),
        SettingEntry("storage.chats", SettingsSystem.STORAGE, "Clear all chats", "Delete every chat session and message", listOf("delete", "history", "wipe")),
        SettingEntry("storage.data", SettingsSystem.STORAGE, "Erase collected data", "Delete collected phone data", listOf("delete", "wipe", "privacy")),
        SettingEntry("storage.voicePacks", SettingsSystem.STORAGE, "Voice pack storage", "Disk used by downloaded voice packs", listOf("space", "delete", "disk")),
        // About
        SettingEntry("about.version", SettingsSystem.ABOUT, "App version", "Installed build", listOf("build", "update")),
        SettingEntry("about.licenses", SettingsSystem.ABOUT, "Open-source licences", "sherpa-onnx, Kokoro, Piper voices", listOf("license", "apache", "sherpa-onnx", "kokoro", "piper", "legal"))
    )

    fun countFor(system: SettingsSystem): Int = entries.count { it.system == system }
}

/** Ranking search over [SettingEntry]. Every query word must match somewhere; higher score sorts first. */
object SettingsSearch {
    const val LABEL_EXACT = 100
    const val LABEL_PREFIX = 80
    const val LABEL_WORD_PREFIX = 60
    const val LABEL_CONTAINS = 50
    const val KEYWORD_EXACT = 40
    const val KEYWORD_CONTAINS = 30
    const val SYSTEM_TITLE = 15
    const val DESCRIPTION = 10

    fun tokens(query: String): List<String> =
        query.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }

    /** Score of one query word against an entry; 0 when it matches nothing. */
    private fun wordScore(entry: SettingEntry, word: String): Int {
        val label = entry.label.lowercase()
        if (label == word) return LABEL_EXACT
        if (label.startsWith(word)) return LABEL_PREFIX
        if (label.split(Regex("[^a-z0-9]+")).any { it.startsWith(word) }) return LABEL_WORD_PREFIX
        if (label.contains(word)) return LABEL_CONTAINS
        val kws = entry.keywords.map { it.lowercase() }
        if (kws.any { it == word }) return KEYWORD_EXACT
        if (kws.any { it.contains(word) }) return KEYWORD_CONTAINS
        if (entry.system.title.lowercase().contains(word)) return SYSTEM_TITLE
        if (entry.description.lowercase().contains(word)) return DESCRIPTION
        return 0
    }

    /** 0 when any word fails to match; otherwise the sum of the per-word scores. */
    fun score(entry: SettingEntry, query: String): Int {
        val words = tokens(query)
        if (words.isEmpty()) return 0
        var total = 0
        for (w in words) {
            val s = wordScore(entry, w)
            if (s == 0) return 0
            total += s
        }
        return total
    }

    /** Matches best-first; ties keep registry order. Blank query returns nothing. */
    fun search(query: String, entries: List<SettingEntry> = SettingsRegistry.entries): List<SettingEntry> =
        entries.withIndex()
            .map { (i, e) -> Triple(i, e, score(e, query)) }
            .filter { it.third > 0 }
            .sortedWith(compareByDescending<Triple<Int, SettingEntry, Int>> { it.third }.thenBy { it.first })
            .map { it.second }
}
