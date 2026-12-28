package ai.alal.app.inference

/**
 * One generation's own Stop. Every caller (a chat reply, a background summary, an agent run)
 * makes its own, so stopping one never ends another's.
 */
class GenerationTicket {
    @Volatile
    var stopped: Boolean = false
        internal set
}

/**
 * Decides when the engine's single native stop flag may be set or cleared. The flag is shared
 * by everything that generates, so it is only ever set for the generation that is running.
 * Pure (no Android, no native code) so it can be unit tested.
 */
internal class StopGate(private val nativeStop: () -> Unit, private val nativeClear: () -> Unit) {
    private var running: GenerationTicket? = null

    /**
     * Call with the engine lock held, before the prompt is handed to the engine.
     * False when [ticket] was already stopped: the generation must not start.
     */
    @Synchronized
    fun begin(ticket: GenerationTicket): Boolean {
        // A flag left by the generation before this one must not end this one. Cleared here, in
        // the same step that makes this ticket the running one, so a Stop for it is never lost:
        // it either arrived before (seen below) or arrives after (sets the native flag).
        nativeClear()
        if (ticket.stopped) return false
        running = ticket
        return true
    }

    @Synchronized
    fun end(ticket: GenerationTicket) {
        if (running === ticket) running = null
    }

    @Synchronized
    fun stop(ticket: GenerationTicket) {
        ticket.stopped = true
        if (running === ticket) nativeStop()
    }
}
