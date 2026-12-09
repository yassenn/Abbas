package ai.alal.app.voice

enum class VoiceEngineChoice { NEURAL, SYSTEM }

/** Read-aloud engine/voice state; a settings UI can bind to this later. */
data class VoiceSettings(
    /** "Natural (neural)" vs "System voice". Neural is used only when a pack is installed. */
    val engine: VoiceEngineChoice = VoiceEngineChoice.NEURAL,
    val packId: String? = null,
    val speakerId: Int = 0,
    /** Speech speed (sherpa speed = 1/lengthScale). 1.0 is natural. */
    val speed: Float = 1.0f,
)
