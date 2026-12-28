package ai.alal.app.personal.index

/**
 * Turns the French, Arabic and Darija words that point at phone data ("hier", "mes appels",
 * "البارح", "شكون عيط ليا") into the English cues that [ContextPolicy] and [ChatContextBuilder]
 * look for. Only the copy used for that decision is changed, never what the model reads.
 * English text comes back unchanged. Pure Kotlin, unit tested.
 */
object CueTranslator {
    private const val BEFORE = "(?<![\\p{L}\\p{N}-])"
    private const val AFTER = "(?![\\p{L}\\p{N}])"
    /** One-letter Arabic words that are written joined to the next one ("and", "in", "with", "for"). */
    private const val JOINED = "[وفبل]?"

    private fun latin(pattern: String, english: String) =
        Regex("$BEFORE(?:$pattern)$AFTER", RegexOption.IGNORE_CASE) to english

    private fun arabic(pattern: String, english: String) =
        Regex("$BEFORE$JOINED(?:$pattern)$AFTER") to english

    /** Applied in order, so a phrase must come before the shorter words inside it. */
    private val cues: List<Pair<Regex, String>> = listOf(
        // French: time
        latin("(?:les\\s+)?(\\d{1,3})\\s+derniers\\s+jours", "last \$1 days"),
        latin("avant-hier", "last 3 days"),
        latin("hier(?:\\s+(?:soir|matin))?", "yesterday"),
        latin("aujourd['’]hui", "today"),
        latin("ce\\s+matin", "this morning"),
        latin("cet\\s+après-midi", "this afternoon"),
        latin("ce\\s+soir", "tonight"),
        latin("cette\\s+semaine", "this week"),
        latin("(?:la\\s+)?semaine\\s+(?:dernière|derniere|passée|passee)", "last week"),
        latin("janvier", "in january"),
        latin("février|fevrier", "in february"),
        // "Mars" and "mai" are only months after a preposition.
        latin("(?:en|depuis|début|fin|mois\\s+de)\\s+mars", "in march"),
        latin("avril", "in april"),
        latin("(?:en|depuis|début|fin|mois\\s+de)\\s+mai", "in may"),
        latin("juin", "in june"),
        latin("juillet", "in july"),
        latin("août", "in august"),
        latin("septembre", "in september"),
        latin("octobre", "in october"),
        latin("novembre", "in november"),
        latin("décembre", "in december"),
        // French: people, sources, "my". The name itself is matched to contacts elsewhere.
        latin("qui\\s+(?:m['’]a|a)\\s+(?:appelé|appele|téléphoné)e?", "who called"),
        latin("qui\\s+(?:m['’]a|a)\\s+(?:écrit|envoyé)", "who wrote"),
        latin("qu['’]a\\s+dit\\s+\\p{L}+", "what did they say"),
        latin("m['’]a\\s+(?:appelé|appele)e?", "called me"),
        latin("appels?\\s+manqués?", "missed calls"),
        latin("appels?", "calls"),
        latin("textos?", "texts"),
        latin("courriels?", "emails"),
        latin("boîte\\s+de\\s+réception", "inbox"),
        latin("rendez-vous|rdv", "appointments"),
        latin("réunions?", "meetings"),
        latin("agenda|calendrier", "calendar"),
        latin("fichiers?", "files"),
        latin("téléchargements?", "downloads"),
        latin("(?:mes|combien\\s+de|nombre\\s+de)\\s+pas", "my steps"),
        latin("sommeil", "sleep"),
        latin("fréquence\\s+cardiaque", "heart rate"),
        latin("entraînements?", "workouts"),
        latin("où\\s+(?:étais-je|j['’]étais)", "where was i"),
        latin("mes|mon|ma", "my"),
        latin("je", "i"),
        latin("j['’]ai", "i"),
        // French: greetings and general questions, which must not pull in phone data
        latin("bonjour|bonsoir|salut", "hello"),
        latin("merci", "thanks"),
        latin("quel(?:le)?s?\\s+(?:est|sont)|qu['’]est-ce\\s+que", "what is"),
        latin("explique(?:r|z)?(?:-moi)?", "explain"),
        // Darija in Latin letters
        latin("l?bare[7h]|elbareh", "yesterday"),
        latin("lyoum[ae]?|lyoma", "today"),
        latin("chkoun\\s+(?:3ayt|3ayet|3eyet)(?:\\s+(?:liya|lia))?", "who called me"),
        latin("dyali|diali", "my"),
        // Arabic and Darija: time
        arabic("آخر\\s+(\\d{1,3})\\s+(?:أيام|ايام|يوم|يوما)", "last \$1 days"),
        arabic("أول\\s+(?:أمس|امس|البارح|البارحة)", "last 3 days"),
        arabic("أمس|امس|البارحة|البارح|لبارح", "yesterday"),
        arabic("(?:هذا|هاد|هذه)\\s+(?:الأسبوع|الاسبوع|السيمانة)", "this week"),
        arabic("(?:الأسبوع|الاسبوع|السيمانة)\\s+(?:الماضي|(?:اللي|لي)\\s+فات(?:ت)?)", "last week"),
        arabic("(?:هذا|هاد)\\s+الصباح", "this morning"),
        arabic("الليلة|هاد\\s+الليلة", "tonight"),
        arabic("اليوم|ليوم", "today"),
        arabic("يناير", "in january"),
        arabic("فبراير", "in february"),
        // Also the verb "practised", so only after "in" or "month".
        arabic("(?:في|شهر)\\s+مارس", "in march"),
        arabic("أبريل|ابريل", "in april"),
        arabic("(?:في|شهر)\\s+(?:ماي|مايو)", "in may"),
        arabic("يونيو", "in june"),
        arabic("يوليوز|يوليو", "in july"),
        arabic("غشت|أغسطس", "in august"),
        arabic("شتنبر|سبتمبر", "in september"),
        arabic("أكتوبر|اكتوبر", "in october"),
        arabic("نونبر|نوفمبر", "in november"),
        arabic("دجنبر|ديسمبر", "in december"),
        // Arabic and Darija: people, sources, "my"
        arabic("(?:من|شكون)\\s+(?:اتصل|عيط|عيّط)(?:\\s+(?:بي|بيا|ليا|لي))?", "who called me"),
        arabic("(?:من|شكون)\\s+(?:أرسل|ارسل|صيفط|كتب)(?:\\s+(?:لي|ليا))?", "who sent"),
        arabic("(?:ماذا|شنو|آش)\\s+(?:قال|قالت|قالات)\\s+\\p{L}+", "what did they say"),
        arabic("مكالماتي", "my calls"),
        arabic("(?:ال)?(?:مكالمات|مكالمة|اتصالات)", "calls"),
        arabic("(?:ال)?فائتة", "missed"),
        arabic("رسائلي", "my messages"),
        arabic("(?:ال)?(?:رسائل|رسالة|ميساجات|ميساج)", "messages"),
        arabic("(?:ال)?(?:إيميلات|ايميلات|إيميل|ايميل)|البريد", "emails"),
        arabic("مواعيدي", "my appointments"),
        arabic("(?:ال)?(?:مواعيد|موعد|رونديفو)", "appointments"),
        arabic("(?:ال)?(?:اجتماعات|اجتماع)", "meetings"),
        arabic("التقويم|الرزنامة", "calendar"),
        arabic("(?:ال)?(?:إشعارات|اشعارات|إشعار)", "notifications"),
        arabic("خطواتي", "my steps"),
        arabic("(?:ال)?خطوات", "steps"),
        arabic("نومي", "my sleep"),
        arabic("النوم", "sleep"),
        arabic("ملفاتي", "my files"),
        arabic("(?:ال)?(?:ملفات|ملف|وثائق)", "files"),
        arabic("(?:أين|اين|فين)\\s+كنت", "where was i"),
        arabic("ديالي|ديالى", "my"),
        arabic("السلام\\s+عليكم|سلام|مرحبا", "hello"),
        arabic("شكرا", "thanks")
    )

    /** [text] with the known cue words replaced by English ones; everything else is kept as it is. */
    fun toEnglish(text: String): String {
        var out = if (text.any { it in '٠'..'٩' }) {
            String(CharArray(text.length) { i -> text[i].let { c -> if (c in '٠'..'٩') '0' + (c - '٠') else c } })
        } else text
        for ((pattern, english) in cues) out = pattern.replace(out, english)
        return out
    }
}
