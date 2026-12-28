package ai.alal.app.personal

/**
 * Bookkeeping that must not run ahead of the data it belongs to. While held, steps wait for
 * [commit]; otherwise they run at once. Pure (no Android), used from one coroutine at a time.
 */
internal class HeldWrites {
    private var waiting: MutableList<() -> Unit>? = null

    /** Steps wait from here on. Anything still waiting is dropped. */
    fun hold() {
        waiting = mutableListOf()
    }

    fun whenSaved(step: () -> Unit) {
        val list = waiting
        if (list != null) list += step else step()
    }

    /** The data is stored: run the waiting steps, in order. */
    fun commit() {
        val steps = waiting.orEmpty()
        waiting = null
        steps.forEach { it() }
    }

    /** The data was not stored: forget the waiting steps, so it is read again next time. */
    fun discard() {
        waiting = null
    }
}
