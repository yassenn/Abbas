package ai.alal.app.viewmodel

import com.google.gson.Gson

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
        // Taken out first, so a card that changes counts as the newest one.
        val changed = if (state == null) states - key else (states - key) + (key to state)
        return changed.entries.toList().takeLast(KEEP).associate { it.key to it.value }
    }

    /**
     * What is saved. A run in progress is left out: if the app dies during it, nobody knows
     * whether it finished, so the card is shown again and the user decides.
     */
    fun persisted(states: Map<String, String>): Set<String> =
        states.filterValues { it != RUNNING }.map { "${it.key}=${it.value}" }.toSet()

    /** [persisted] states as text, oldest card first: a plain string set forgets the order. */
    fun encode(states: Map<String, String>): String = Gson().toJson(persisted(states))

    fun decode(saved: String): Map<String, String>? =
        runCatching { Gson().fromJson(saved, Array<String>::class.java)?.toList() }.getOrNull()?.let { parse(it) }

    fun parse(entries: Collection<String>): Map<String, String> =
        entries.mapNotNull { e -> e.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
}
