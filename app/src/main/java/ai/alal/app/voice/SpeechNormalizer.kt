package ai.alal.app.voice

/**
 * Rewrites written English into the words a person would say: "$3.50" becomes "three dollars
 * fifty", "3:30 PM" becomes "three thirty p m", "e.g." becomes "for example".
 *
 * Neural voices read digits, symbols and abbreviations badly or skip them, so the text is
 * spelled out before it reaches any engine. Pure Kotlin (no Android imports), unit tested.
 * English only: other languages go through [SpeechText.clean] alone.
 */
object SpeechNormalizer {

    fun normalize(input: String): String {
        var t = input
        t = ABBREVIATIONS.fold(t) { acc, (re, word) -> re.replace(acc, word) }
        t = ISO_DATE.replace(t) { m -> isoDate(m) ?: m.value }
        t = MONTH_DAY.replace(t) { m -> monthDay(m) }
        t = TIME.replace(t) { m -> time(m) ?: m.value }
        t = CURRENCY.replace(t) { m -> currency(m) }
        t = PERCENT.replace(t) { m -> "${number(m.groupValues[1])} percent" }
        t = TEMPERATURE.replace(t) { m ->
            val unit = when (m.groupValues[2].uppercase()) { "C" -> " Celsius"; "F" -> " Fahrenheit"; else -> "" }
            "${number(m.groupValues[1])} degrees$unit"
        }
        t = UNIT.replace(t) { m -> unit(m) }
        t = ORDINAL.replace(t) { m -> ordinal(m.groupValues[1].toLong()) }
        t = FRACTION.replace(t) { m -> fraction(m) ?: m.value }
        t = RANGE.replace(t) { m -> "${m.groupValues[1]} to ${m.groupValues[2]}" }
        t = VERSION.replace(t) { m -> m.value.split('.').joinToString(" point ") { number(it) } }
        t = HASH_NUMBER.replace(t) { m -> "number ${m.groupValues[1]}" }
        t = MATH.replace(t) { m -> "${m.groupValues[1]} ${MATH_WORDS[m.groupValues[2]]} " }
        t = APPROX.replace(t, "about ")
        t = YEAR.replace(t) { m -> year(m.value.toInt()) }
        t = NUMBER.replace(t) { m -> number(m.value) }
        t = t.replace("&", " and ").replace("@", " at ").replace("w/o ", "without ").replace("w/ ", "with ")
        t = SLASH_WORDS.replace(t, "$1 or $2")
        return SPACES.replace(t, " ").trim()
    }

    // ── Numbers ──────────────────────────────────────────────────────────

    private val ONES = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
        "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen"
    )
    private val TENS = listOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
    private val SCALES = listOf("" to 1L, "thousand" to 1_000L, "million" to 1_000_000L, "billion" to 1_000_000_000L,
        "trillion" to 1_000_000_000_000L)

    private fun below100(n: Int): String = when {
        n < 20 -> ONES[n]
        n % 10 == 0 -> TENS[n / 10]
        else -> "${TENS[n / 10]}-${ONES[n % 10]}"
    }

    private fun below1000(n: Int): String = when {
        n < 100 -> below100(n)
        n % 100 == 0 -> "${ONES[n / 100]} hundred"
        else -> "${ONES[n / 100]} hundred ${below100(n % 100)}"
    }

    /** Whole number in words. Numbers past the trillions are read digit by digit. */
    fun cardinal(n: Long): String {
        if (n < 0) return "minus ${cardinal(-n)}"
        if (n < 1000) return below1000(n.toInt())
        if (n >= 1_000_000_000_000_000L) return digits(n.toString())
        val parts = ArrayList<String>()
        var rest = n
        for ((name, value) in SCALES.reversed()) {
            val q = (rest / value).toInt()
            if (q > 0) parts += if (name.isEmpty()) below1000(q) else "${below1000(q)} $name"
            rest %= value
        }
        return parts.joinToString(" ")
    }

    fun digits(s: String): String = s.filter { it.isDigit() }.map { ONES[it - '0'] }.joinToString(" ")

    private val IRREGULAR_ORDINALS = mapOf(
        "one" to "first", "two" to "second", "three" to "third", "five" to "fifth", "eight" to "eighth",
        "nine" to "ninth", "twelve" to "twelfth"
    )

    fun ordinal(n: Long): String {
        val words = cardinal(n)
        val cut = maxOf(words.lastIndexOf(' '), words.lastIndexOf('-')) + 1
        val last = words.substring(cut)
        val spoken = IRREGULAR_ORDINALS[last] ?: if (last.endsWith("y")) last.dropLast(1) + "ieth" else last + "th"
        return words.substring(0, cut) + spoken
    }

    /** "1,234.50" -> words. Leading zeros ("007") and very long numbers are read digit by digit. */
    fun number(raw: String): String {
        val s = raw.replace(",", "")
        val negative = s.startsWith("-") || s.startsWith("−")
        val body = s.trimStart('-', '−')
        val whole = body.substringBefore('.')
        val frac = body.substringAfter('.', "")
        val spokenWhole = when {
            whole.isEmpty() -> "zero"
            whole.length > 15 || (whole.length > 1 && whole.startsWith("0")) -> digits(whole)
            else -> cardinal(whole.toLong())
        }
        val out = if (frac.isEmpty()) spokenWhole else "$spokenWhole point ${digits(frac)}"
        return if (negative) "minus $out" else out
    }

    /** 1999 -> "nineteen ninety-nine", 2005 -> "two thousand five", 2024 -> "twenty twenty-four". */
    fun year(y: Int): String {
        val hi = y / 100
        val lo = y % 100
        return when {
            y % 1000 == 0 -> cardinal(y.toLong())
            lo == 0 -> "${below100(hi)} hundred"
            hi % 10 == 0 && lo < 10 -> "${cardinal((hi * 100).toLong())} ${ONES[lo]}"
            lo < 10 -> "${below100(hi)} oh ${ONES[lo]}"
            else -> "${below100(hi)} ${below100(lo)}"
        }
    }

    // ── Patterns ─────────────────────────────────────────────────────────

    private val I = RegexOption.IGNORE_CASE
    private const val NUM = "\\d{1,3}(?:,\\d{3})+(?:\\.\\d+)?|\\d+(?:\\.\\d+)?"

    private val ABBREVIATIONS: List<Pair<Regex, String>> = listOf(
        "e\\.g\\.,?" to "for example,", "i\\.e\\.,?" to "that is,", "etc\\.(?=\\s+[a-z]|,)" to "et cetera",
        "etc\\." to "et cetera.", "vs\\.?" to "versus", "approx\\." to "approximately", "Dr\\." to "Doctor",
        "Mr\\." to "Mister", "Mrs\\." to "Missus", "Ms\\." to "Miz", "Prof\\." to "Professor",
        "No\\.(?=\\s*\\d)" to "number", "Fig\\." to "Figure", "Inc\\." to "Incorporated", "Ltd\\." to "Limited",
        "Jr\\." to "Junior", "Sr\\." to "Senior", "a\\.k\\.a\\.?" to "also known as",
    ).map { (pattern, word) ->
        Regex("(?<![\\w.])$pattern", if (pattern[0].isUpperCase()) emptySet() else setOf(I)) to word
    }

    private val MONTHS = listOf(
        "January", "February", "March", "April", "May", "June", "July", "August", "September", "October",
        "November", "December"
    )
    private val MONTH_NAMES = "Jan(?:uary)?|Feb(?:ruary)?|Mar(?:ch)?|Apr(?:il)?|May|June?|July?|Aug(?:ust)?|" +
        "Sept?(?:ember)?|Oct(?:ober)?|Nov(?:ember)?|Dec(?:ember)?"

    private val ISO_DATE = Regex("\\b(\\d{4})-(\\d{2})-(\\d{2})\\b")
    private val MONTH_DAY = Regex("\\b($MONTH_NAMES)\\.?\\s+(\\d{1,2})(?:st|nd|rd|th)?(?:,?\\s+(\\d{4}))?\\b(?![:.]\\d)")
    private val TIME = Regex("\\b(\\d{1,2}):(\\d{2})(?::\\d{2})?(?:\\s*([AaPp])\\.?[Mm]\\b\\.?)?(?!\\d)")
    private val CURRENCY = Regex("([$€£])\\s?($NUM)(?:\\s?(k|m|bn|b|million|billion|trillion)\\b)?", I)
    private val PERCENT = Regex("($NUM)\\s?%")
    private val TEMPERATURE = Regex("(-?(?:$NUM))\\s?°\\s?([CF])?")
    private val UNITS = linkedMapOf(
        "km/h" to "kilometers per hour", "mph" to "miles per hour", "m/s" to "meters per second",
        "km" to "kilometers", "cm" to "centimeters", "mm" to "millimeters", "kg" to "kilograms", "mg" to "milligrams",
        "ml" to "milliliters", "lbs" to "pounds", "lb" to "pounds", "oz" to "ounces", "ft" to "feet",
        "GB" to "gigabytes", "MB" to "megabytes", "KB" to "kilobytes", "TB" to "terabytes",
        "GHz" to "gigahertz", "MHz" to "megahertz", "kHz" to "kilohertz", "Hz" to "hertz",
        "mAh" to "milliamp hours", "ms" to "milliseconds", "kWh" to "kilowatt hours", "kW" to "kilowatts",
        "fps" to "frames per second", "hrs" to "hours", "hr" to "hours", "mins" to "minutes", "min" to "minutes",
        "secs" to "seconds", "sec" to "seconds",
    )
    private val UNIT = Regex("($NUM)\\s?(${UNITS.keys.joinToString("|") { Regex.escape(it) }})(?![\\w/])")
    private val ORDINAL = Regex("\\b(\\d{1,9})(?:st|nd|rd|th)\\b")
    private val FRACTION = Regex("(?<![\\d/.])(\\d)/(\\d{1,2})(?![\\d/.])")
    private val RANGE = Regex("(?<![\\w.-])(\\d+(?:\\.\\d+)?)\\s?[–-]\\s?(\\d+(?:\\.\\d+)?)(?![\\w-])")
    private val VERSION = Regex("(?<![\\d.])\\d+(?:\\.\\d+){2,}(?![\\d.]*\\d)")
    private val HASH_NUMBER = Regex("#(\\d+)")
    private val MATH_WORDS = mapOf(
        "+" to "plus", "=" to "equals", "×" to "times", "÷" to "divided by", "<" to "is less than",
        ">" to "is greater than", "≤" to "is at most", "≥" to "is at least", "≈" to "is about", "*" to "times",
    )
    private val MATH = Regex("(\\w)\\s?([+=×÷<>≤≥≈*])\\s?(?=\\w)")
    private val APPROX = Regex("~\\s?(?=\\d)")
    private val YEAR = Regex("(?<![\\d,.$€£#-])(?:1[1-9]\\d{2}|20\\d{2})(?![\\d,]|\\.\\d|\\s?(?:%|percent))")
    private val NUMBER = Regex("(?<![\\w.])[-−]?(?:$NUM)|$NUM")
    private val SLASH_WORDS = Regex("\\b([A-Za-z]{2,})/([A-Za-z]{2,})\\b")
    private val SPACES = Regex("[ \\t]+")

    private fun monthName(token: String): String =
        MONTHS.first { it.startsWith(token.take(3), ignoreCase = true) }

    private fun isoDate(m: MatchResult): String? {
        val (y, mo, d) = m.destructured
        val month = mo.toInt()
        val day = d.toInt()
        if (month !in 1..12 || day !in 1..31) return null
        return "${MONTHS[month - 1]} ${ordinal(day.toLong())}, ${year(y.toInt())}"
    }

    private fun monthDay(m: MatchResult): String {
        val day = m.groupValues[2].toInt()
        if (day !in 1..31) return m.value
        val y = m.groupValues[3]
        val base = "${monthName(m.groupValues[1])} ${ordinal(day.toLong())}"
        return if (y.isEmpty()) base else "$base, ${year(y.toInt())}"
    }

    private fun time(m: MatchResult): String? {
        val h = m.groupValues[1].toInt()
        val min = m.groupValues[2].toInt()
        if (h > 23 || min > 59) return null
        val half = m.groupValues[3].lowercase()
        val minutes = when {
            min == 0 -> if (half.isEmpty()) " o'clock" else ""
            min < 10 -> " oh ${ONES[min]}"
            else -> " ${below100(min)}"
        }
        val hour = if (h == 0 && half.isEmpty()) "zero" else below100(h)
        return hour + minutes + if (half.isEmpty()) "" else " $half m"
    }

    private fun currency(m: MatchResult): String {
        val (one, many, cent) = when (m.groupValues[1]) {
            "€" -> Triple("euro", "euros", "cents")
            "£" -> Triple("pound", "pounds", "pence")
            else -> Triple("dollar", "dollars", "cents")
        }
        val amount = m.groupValues[2].replace(",", "")
        val scale = when (m.groupValues[3].lowercase()) {
            "k" -> "thousand"; "m", "million" -> "million"; "b", "bn", "billion" -> "billion"
            "trillion" -> "trillion"; else -> ""
        }
        if (scale.isNotEmpty()) return "${number(amount)} $scale $many"
        val whole = amount.substringBefore('.').toLongOrNull() ?: return m.value
        val frac = amount.substringAfter('.', "")
        val main = "${cardinal(whole)} ${if (whole == 1L) one else many}"
        if (frac.length != 2) return if (frac.isEmpty()) main else "${number(amount)} $many"
        val cents = frac.toInt()
        return when {
            cents == 0 -> main
            whole == 0L -> "${below100(cents)} $cent"
            else -> "$main ${below100(cents)}"
        }
    }

    private fun unit(m: MatchResult): String {
        val value = m.groupValues[1]
        val word = UNITS.getValue(m.groupValues[2])
        val singular = value == "1" && word.endsWith("s") && word != "hertz"
        return "${number(value)} ${if (singular) word.dropLast(1).replace("s per", " per") else word}"
    }

    private fun fraction(m: MatchResult): String? {
        val n = m.groupValues[1].toInt()
        val d = m.groupValues[2].toInt()
        if (n == 0 || d < 2 || n >= d || d > 10) return null
        val part = when (d) { 2 -> "half"; 4 -> "quarter"; else -> ordinal(d.toLong()) }
        val plural = if (n == 1) part else if (part == "half") "halves" else part + "s"
        return "${ONES[n]} $plural"
    }
}
