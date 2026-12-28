package ai.alal.app.personal.index

/**
 * Decides whether a question may go to a web search. One about the user's own messages, calls or
 * files stays on the phone, in every language [CueTranslator] knows, unless the user asks for the
 * web in so many words. Pure Kotlin, unit tested.
 */
object WebGate {
    /** Words that point at the phone's own data. */
    val phoneWords = Regex(
        "\\b(messages?|texts|sms|whatsapp|telegram|signal|calls?|called|missed|voicemail|notifications?|" +
            "e-?mails?|mail|inbox|documents?|downloads?|files|pdfs?|today|yesterday|this week|" +
            "summar\\w*|digest|to-?dos?|tasks?|said|say|says|told|talk\\w*|conversations?|chats?|dms?|inbox|" +
            "instagram|facebook|twitter|linkedin|tiktok|snapchat|discord|outlook|gmail|tuta)\\b",
        RegexOption.IGNORE_CASE
    )

    private const val BEFORE = "(?<![\\p{L}\\p{N}])"
    private const val AFTER = "(?![\\p{L}\\p{N}])"

    private val webWords = Regex(
        BEFORE + "(?:search|google|online|web|internet|news|latest|price|weather|look up|" +
            "cherche[rz]?|recherche[rz]?|en ligne|actualités?|météo|meteo|prix|" +
            "[وفبل]?(?:ال)?(?:إنترنت|انترنت|انترنيت|أنترنيت|أخبار|اخبار|طقس|أسعار|سعر|ثمن)|ابحث|بحث|قلب\\s+(?:على|ليا)|كوكل|غوغل|جوجل)" + AFTER,
        RegexOption.IGNORE_CASE
    )

    fun staysOnPhone(question: String): Boolean =
        !webWords.containsMatchIn(question) &&
            (phoneWords.containsMatchIn(question) || phoneWords.containsMatchIn(CueTranslator.toEnglish(question)))
}
