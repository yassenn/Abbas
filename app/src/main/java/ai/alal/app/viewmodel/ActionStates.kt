package ai.alal.app.viewmodel

/**
 * States of the confirm cards under a reply, keyed by card. Pure (no Android), so the rule
 * "one confirmation runs once" can be unit tested.
 */
internal object ActionStates {
    const val RUNNING = "running"
    const val DONE = "done"
    const val DISMISSED = "dismissed"
    const val FAILED_PREFIX = "failed"
    private const val KEEP = 500

    /**
     * [states] with [key] marked as running, or null when the action must not run: it is
     * already running (a second tap), done or dismissed. A failed one may be tried again.
     */
    fun claim(states: Map<String, String>, key: String): Map<String, String>? {
        val state = states[key]
        if (state != null && !state.startsWith(FAILED_PREFIX)) return null
        return with(states, key, RUNNING)
    }

    /** [states] with [key] set to [state], or without it when [state] is null. Only the newest cards are kept. */
    fun with(states: Map<String, String>, key: String, state: String?): Map<String, String> {
        val changed = if (state == null) states - key else states + (key to state)
        return changed.entries.toList().takeLast(KEEP).associate { it.key to it.value }
    }

    /**
     * What is saved. A run in progress is left out: if the app dies during it, nobody knows
     * whether it finished, so the card is shown again and the user decides.
     */
    fun persisted(states: Map<String, String>): Set<String> =
        states.filterValues { it != RUNNING }.map { "${it.key}=${it.value}" }.toSet()
}
