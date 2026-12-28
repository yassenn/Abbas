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
    const val MAX_BUDGET_CHARS = 12000
    const val DEFAULT_BUDGET_PERCENT = 20
    const val MIN_BUDGET_PERCENT = 5
    const val MAX_BUDGET_PERCENT = 50
    /**
     * Characters per token of phone data. Ordinary prose is about 4, but phone data is names,
     * numbers, dates and short lines: on the S25 a block sized at 4 came out at about 2,400
     * tokens where 1,640 were allowed. At 3 the block costs the share of the context it was given.
     */
    const val CHARS_PER_TOKEN = 3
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

    private val wordRegex = Regex("[\\p{L}\\p{N}]+")
    /** Words of a request or a question: a message with one of them is not a bare lookup. */
    private val askWords = setOf(
        "what", "who", "whom", "whose", "why", "how", "when", "where", "which", "is",
        "are", "was", "were", "do", "does", "did", "can", "could", "should", "would",
        "will", "shall", "may", "might", "tell", "give", "show", "list", "write", "make",
        "create", "suggest", "recommend", "explain", "describe", "define", "translate", "summarize", "summarise", "help",
        "tips", "ideas", "advice", "please", "say", "let", "lets", "compare", "calculate", "draw",
        "generate", "plan", "think", "imagine", "story", "poem", "joke", "recipe", "best", "good",
        "better"
    )
    const val MAX_LOOKUP_WORDS = 3
    const val MAX_SHORT_TIME_WORDS = 4

    private fun words(lower: String): List<String> = wordRegex.findAll(lower).map { it.value }.toList()

    /**
     * A bare lookup such as "dentist" or "amazon delivery": a few words and none of them asks
     * for something to be written or explained. Only such a message may get phone data from a
     * keyword match alone. Sharing everyday words with something on the phone does not make
     * "tips for sleeping better" a question about the phone.
     */
    internal fun isLookup(lower: String): Boolean {
        val w = words(lower)
        return w.size in 1..MAX_LOOKUP_WORDS && w.none { it in askWords }
    }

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
        val english = CueTranslator.toEnglish(message)
        RustCore.call {
            NativeCore.contextDecide(english, mode.ordinal, knownContactName, topBm25 ?: Double.NaN)
        }?.let { raw ->
            // "<inject>;<hardSkip>;<score>;<reason>"
            val parts = raw.split(';', limit = 4)
            val score = parts.getOrNull(2)?.toDoubleOrNull()
            if (parts.size == 4 && score != null) {
                return Decision(parts[0] == "1", score, parts[3], hardSkip = parts[1] == "1")
            }
        }
        return decideKotlin(english, mode, knownContactName, topBm25, now)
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
        // "tonight" in "tips for sleeping better tonight" is not a question about the phone:
        // a time word alone counts in a short message ("anything new today") or next to "my"/"I".
        val timeOnly = reasons.size == 1 && reasons[0] == "time"
        val looseTime = timeOnly && !personal.containsMatchIn(lower) && words(lower).size > MAX_SHORT_TIME_WORDS
        if (score > 0 && !generalNotPersonal && !looseTime) return Decision(true, score, reasons.joinToString("+"))

        if (general.containsMatchIn(lower)) return Decision(false, 0.0, "general-knowledge", hardSkip = topBm25 == null)
        if (!isLookup(lower)) return Decision(false, 0.0, "not-a-lookup", hardSkip = true)
        if (topBm25 != null && topBm25 >= BM25_THRESHOLD) return Decision(true, topBm25, "bm25")
        return Decision(false, 0.0, "no-signal")
    }

    /**
     * True when the question itself is about the phone's data: a time, a source, "my …" or a
     * known contact. A keyword match in the index is not asked for here.
     */
    fun aboutPhone(message: String, knownContactName: Boolean, now: Long = System.currentTimeMillis()): Boolean =
        decide(message, Mode.SMART, knownContactName, null, now).inject

    private val capitalised = Regex("(?<![\\p{L}\\p{N}])\\p{Lu}[\\p{L}\\p{M}]+")
    private val arabicWord = Regex("[\\u0621-\\u064A]{3,}")

    /** Words written like a name in a script that has capitals: "Zoé", "Sara". */
    fun capitalisedWords(question: String): List<String> = capitalised.findAll(question).map { it.value }.distinct().toList()

    /** Arabic has no capitals, so any word may be a name: these are only candidates to look up in the contacts. */
    fun arabicWords(question: String): List<String> = arabicWord.findAll(question).map { it.value }.distinct().take(8).toList()

    /**
     * True when [word] from a question is one whole word of [contactName]. "Say" is not the
     * contact "Sayed" and "Art" is not "Martha": only a whole word counts as naming someone.
     */
    fun namesContact(word: String, contactName: String): Boolean {
        val w = word.trim()
        if (w.length < 2) return false
        return contactName.split(Regex("[^\\p{L}\\p{N}]+")).any { it.equals(w, ignoreCase = true) }
    }

    /** Character budget of the data block: [percent]% of n_ctx tokens at [CHARS_PER_TOKEN], capped; 0 when n_ctx is small. */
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
        private var lastIds: List<Long> = emptyList()
        private var lastShowedInventory = false
        var inventoryShown: Boolean = false
            private set

        /** Starts a question. Resets everything when [id] differs from the session seen last. */
        @Synchronized
        fun begin(id: String?) {
            if (id != sessionId) {
                sessionId = id
                seen.clear()
                inventoryShown = false
            }
            lastIds = emptyList()
            lastShowedInventory = false
        }

        @Synchronized
        fun isNew(itemId: Long): Boolean = itemId !in seen

        @Synchronized
        fun markProvided(ids: Collection<Long>, withInventory: Boolean) {
            lastIds = ids.filter { seen.add(it) }
            lastShowedInventory = withInventory && !inventoryShown
            if (withInventory) inventoryShown = true
        }

        /** Forgets what the last question was given: its answer is being replaced. */
        @Synchronized
        fun undoLast() {
            seen.removeAll(lastIds.toSet())
            if (lastShowedInventory) inventoryShown = false
            lastIds = emptyList()
            lastShowedInventory = false
        }
    }
}
