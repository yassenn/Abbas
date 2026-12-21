package ai.alal.app.personal.index

import ai.alal.app.core.NativeCore
import ai.alal.app.core.RustCore
import java.util.Locale

/**
 * Pure logic deciding WHEN the phone-data block (and the tool manifest) is worth the tokens,
 * and HOW MUCH room it gets. No Android types, no logging of content.
 */
object ContextPolicy {
    enum class Mode {
        SMART, ALWAYS, OFF;

        companion object {
            fun fromName(name: String?): Mode = values().firstOrNull { it.name == name } ?: SMART
        }
    }

    /** [score] > 0 means at least one relevance signal; [hardSkip] means no need to even search the index. */
    data class Decision(val inject: Boolean, val score: Double, val reason: String, val hardSkip: Boolean = false)

    const val BM25_THRESHOLD = 4.0
    const val MIN_NCTX_FOR_DATA = 2048
    const val MIN_NCTX_FOR_TOOLS = 4096
    const val MAX_BUDGET_CHARS = 16000
    const val DEFAULT_BUDGET_PERCENT = 20
    const val MIN_BUDGET_PERCENT = 5
    const val MAX_BUDGET_PERCENT = 50
    const val CHARS_PER_TOKEN = 4
    const val ALREADY_PROVIDED_NOTE = "(already provided above)"

    private val greeting = Regex(
        "^\\s*(hi|hello|hey|hiya|yo|thanks|thank you|thx|ok|okay|cool|nice|good (morning|evening|night|afternoon)|" +
            "how are you|what'?s up|bye|goodbye|lol|great)\\b[\\s\\p{Punct}]*(there|you|again|alal|assistant)?[\\s\\p{Punct}]*$",
        RegexOption.IGNORE_CASE
    )
    private val coding = Regex(
        "\\b(python|kotlin|java|javascript|typescript|rust|golang|c\\+\\+|html|css|sql|regex|bash|code|coding|function|" +
            "loop|compile|compiler|algorithm|debug|bug|stack trace|script|api|json|class|variable|recursion)\\b",
        RegexOption.IGNORE_CASE
    )
    private val general = Regex(
        "^\\s*(what is|what are|who was|who is|explain|define|translate|how does|how do|why is|why do|capital of|tell me a joke|write a (poem|story|essay))\\b",
        RegexOption.IGNORE_CASE
    )
    /** A general question that is about a person ("who is Ana"), so a contact's name still counts. */
    private val aboutPerson = Regex("^\\s*who (is|was)\\b", RegexOption.IGNORE_CASE)
    private val personal = Regex("\\b(my|mine|me|i|i'm|i've|our)\\b", RegexOption.IGNORE_CASE)
    private val dataNouns = Regex(
        "\\b(messages?|texts?|sms|calls?|calling|emails?|mails?|steps|sleep|notifications?|calendar|meetings?|appointments?|" +
            "contacts?|files?|documents?|downloads?|inbox|heart rate|workouts?|schedule|todos?|to-dos|tasks?|missed|voicemail)\\b",
        RegexOption.IGNORE_CASE
    )
    private val whoDid = Regex(
        "\\bwho\\s+(called|texted|messaged|emailed|wrote|sent|rang|mailed)\\b|\\bwhat did\\s+\\w+\\s+(text|say|write|send|email)\\b",
        RegexOption.IGNORE_CASE
    )

    /**
     * Decides whether to inject the phone-data block for [message].
     * [knownContactName]: a name in the message matches a contact/sender known to the index.
     * [topBm25]: best index hit score for the message, or null when not searched yet.
     */
    fun decide(
        message: String,
        mode: Mode,
        knownContactName: Boolean = false,
        topBm25: Double? = null,
        now: Long = System.currentTimeMillis()
    ): Decision {
        RustCore.call {
            NativeCore.contextDecide(message, mode.ordinal, knownContactName, topBm25 ?: Double.NaN)
        }?.let { raw ->
            // "<inject>;<hardSkip>;<score>;<reason>"
            val parts = raw.split(';', limit = 4)
            val score = parts.getOrNull(2)?.toDoubleOrNull()
            if (parts.size == 4 && score != null) {
                return Decision(parts[0] == "1", score, parts[3], hardSkip = parts[1] == "1")
            }
        }
        return decideKotlin(message, mode, knownContactName, topBm25, now)
    }

    /** Reference implementation and fallback for the Rust core. */
    internal fun decideKotlin(
        message: String,
        mode: Mode,
        knownContactName: Boolean = false,
        topBm25: Double? = null,
        now: Long = System.currentTimeMillis()
    ): Decision {
        when (mode) {
            Mode.OFF -> return Decision(false, 0.0, "mode-off", hardSkip = true)
            Mode.ALWAYS -> return Decision(true, 1.0, "mode-always")
            Mode.SMART -> Unit
        }
        val text = message.trim()
        if (text.isEmpty()) return Decision(false, 0.0, "empty", hardSkip = true)
        if (greeting.containsMatchIn(text)) return Decision(false, 0.0, "greeting", hardSkip = true)

        val lower = text.lowercase(Locale.US)
        val pronounNoun = personal.containsMatchIn(lower) && dataNouns.containsMatchIn(lower)
        val whoDidMatch = whoDid.containsMatchIn(lower)
        val isCoding = coding.containsMatchIn(lower) && !pronounNoun && !whoDidMatch
        if (isCoding) return Decision(false, 0.0, "coding", hardSkip = true)

        var score = 0.0
        val reasons = ArrayList<String>()
        if (ChatContextBuilder.parseTimeRange(lower, now) != null) { score += 2.0; reasons += "time" }
        if (ChatContextBuilder.parseSourceHintKotlin(lower) != null) { score += 2.0; reasons += "source" }
        if (pronounNoun || whoDidMatch) { score += 3.0; reasons += "personal" }
        if (knownContactName) { score += 2.0; reasons += "contact" }
        // A name that happens to match a contact ("capital of France") does not make a
        // general-knowledge question a personal one.
        val contactOnly = reasons.size == 1 && knownContactName
        val generalNotPersonal = contactOnly && general.containsMatchIn(lower) && !aboutPerson.containsMatchIn(lower)
        if (score > 0 && !generalNotPersonal) return Decision(true, score, reasons.joinToString("+"))

        if (general.containsMatchIn(lower)) return Decision(false, 0.0, "general-knowledge", hardSkip = topBm25 == null)
        if (topBm25 != null && topBm25 >= BM25_THRESHOLD) return Decision(true, topBm25, "bm25")
        return Decision(false, 0.0, "no-signal")
    }

    /**
     * True when [word] from a question is one whole word of [contactName]. "Say" is not the
     * contact "Sayed" and "Art" is not "Martha": only a whole word counts as naming someone.
     */
    fun namesContact(word: String, contactName: String): Boolean {
        val w = word.trim()
        if (w.length < 2) return false
        return contactName.split(Regex("[^\\p{L}\\p{N}]+")).any { it.equals(w, ignoreCase = true) }
    }

    /** Character budget of the data block: [percent]% of n_ctx tokens at 4 chars/token, capped; 0 when n_ctx is small. */
    fun budgetChars(nCtx: Int, percent: Int = DEFAULT_BUDGET_PERCENT): Int {
        if (nCtx < MIN_NCTX_FOR_DATA) return 0
        val pct = percent.coerceIn(MIN_BUDGET_PERCENT, MAX_BUDGET_PERCENT)
        val chars = nCtx.toLong() * pct * CHARS_PER_TOKEN / 100
        return chars.coerceIn(0L, MAX_BUDGET_CHARS.toLong()).toInt()
    }

    /** The tool manifest costs tokens: only when the gate fired and the model has room. */
    fun toolsAllowed(gateFired: Boolean, nCtx: Int): Boolean = gateFired && nCtx >= MIN_NCTX_FOR_TOOLS

    /** In-memory record of item ids already injected in the current chat session. */
    class SessionMemory {
        private var sessionId: String? = null
        private val seen = HashSet<Long>()
        var inventoryShown: Boolean = false
            private set

        /** Resets everything when [id] differs from the session seen last. */
        @Synchronized
        fun begin(id: String?) {
            if (id != sessionId) {
                sessionId = id
                seen.clear()
                inventoryShown = false
            }
        }

        @Synchronized
        fun isNew(itemId: Long): Boolean = itemId !in seen

        @Synchronized
        fun markProvided(ids: Collection<Long>, withInventory: Boolean) {
            seen.addAll(ids)
            if (withInventory) inventoryShown = true
        }
    }
}
