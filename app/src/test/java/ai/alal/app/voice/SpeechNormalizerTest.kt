package ai.alal.app.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeechNormalizerTest {
    private fun n(s: String) = SpeechNormalizer.normalize(s)

    @Test fun cardinals() {
        assertEquals("zero", SpeechNormalizer.cardinal(0))
        assertEquals("nineteen", SpeechNormalizer.cardinal(19))
        assertEquals("forty-two", SpeechNormalizer.cardinal(42))
        assertEquals("one hundred five", SpeechNormalizer.cardinal(105))
        assertEquals("one thousand two hundred thirty-four", SpeechNormalizer.cardinal(1234))
        assertEquals("two million five hundred thousand", SpeechNormalizer.cardinal(2_500_000))
        assertEquals("minus seven", SpeechNormalizer.cardinal(-7))
    }

    @Test fun ordinals() {
        assertEquals("first", SpeechNormalizer.ordinal(1))
        assertEquals("twelfth", SpeechNormalizer.ordinal(12))
        assertEquals("twentieth", SpeechNormalizer.ordinal(20))
        assertEquals("twenty-third", SpeechNormalizer.ordinal(23))
        assertEquals("one hundred first", SpeechNormalizer.ordinal(101))
        assertEquals("I came 3rd and she came 21st".replace("3rd", "third").replace("21st", "twenty-first"), n("I came 3rd and she came 21st"))
    }

    @Test fun plainNumbersAndDecimals() {
        assertEquals("I have three apples", n("I have 3 apples"))
        assertEquals("pi is three point one four", n("pi is 3.14"))
        assertEquals("one thousand two hundred thirty-four items", n("1,234 items"))
        assertEquals("code zero zero seven", n("code 007"))
        assertEquals("it dropped to minus five", n("it dropped to -5"))
    }

    @Test fun years() {
        assertEquals("in nineteen ninety-nine", n("in 1999"))
        assertEquals("since two thousand five", n("since 2005"))
        assertEquals("by twenty twenty-four", n("by 2024"))
        assertEquals("in two thousand", n("in 2000"))
        assertEquals("in nineteen hundred", n("in 1900"))
    }

    @Test fun currency() {
        assertEquals("five dollars", n("$5"))
        assertEquals("one dollar", n("$1"))
        assertEquals("three dollars fifty", n("$3.50"))
        assertEquals("ninety-nine cents", n("$0.99"))
        assertEquals("one point two million dollars", n("$1.2M"))
        assertEquals("twenty euros", n("€20"))
        assertEquals("one thousand five hundred pounds", n("£1,500"))
    }

    @Test fun percentAndUnits() {
        assertEquals("fifty percent", n("50%"))
        assertEquals("two point five percent", n("2.5 %"))
        assertEquals("five kilometers", n("5 km"))
        assertEquals("one kilometer", n("1 km"))
        assertEquals("sixty miles per hour", n("60mph"))
        assertEquals("eight gigabytes of memory", n("8GB of memory"))
        assertEquals("twenty degrees Celsius", n("20°C"))
        assertEquals("two hundred milliseconds", n("200 ms"))
    }

    @Test fun times() {
        assertEquals("three thirty p m", n("3:30 PM"))
        assertEquals("nine o'clock", n("9:00"))
        assertEquals("seven oh five a m", n("7:05am"))
        assertEquals("fourteen twenty", n("14:20"))
        assertEquals("ten a m", n("10:00 a.m."))
    }

    @Test fun dates() {
        assertEquals("March fifteenth, twenty twenty-four", n("2024-03-15"))
        assertEquals("on March fifth", n("on Mar 5"))
        assertEquals("January first, twenty twenty-six", n("Jan. 1, 2026"))
        assertEquals("December twenty-fifth", n("December 25th"))
        assertEquals("I may 5 times".replace("5", "five"), n("I may 5 times").replaceFirstChar { it })
    }

    @Test fun abbreviations() {
        assertEquals("fruit, for example, apples", n("fruit, e.g. apples"))
        assertEquals("that is, the first one", n("i.e. the first one"))
        assertEquals("cats versus dogs", n("cats vs. dogs"))
        assertEquals("Doctor Smith and Mister Jones", n("Dr. Smith and Mr. Jones"))
        assertEquals("apples, pears, et cetera.", n("apples, pears, etc."))
        assertEquals("number five", n("No. 5"))
        assertEquals("No. That is wrong", n("No. That is wrong"))
    }

    @Test fun rangesFractionsAndSymbols() {
        assertEquals("five to ten minutes", n("5-10 minutes"))
        assertEquals("pages twelve to fifteen", n("pages 12–15"))
        assertEquals("one half cup", n("1/2 cup"))
        assertEquals("three quarters", n("3/4"))
        assertEquals("two plus two equals four", n("2 + 2 = 4"))
        assertEquals("about fifty people", n("~50 people"))
        assertEquals("number one", n("#1"))
        assertEquals("salt and pepper", n("salt & pepper"))
        assertEquals("version one point six point sixty-one", n("version 1.6.61"))
        assertEquals("yes or no", n("yes/no"))
    }

    @Test fun leavesOrdinaryTextAlone() {
        val text = "The quick brown fox jumps over the lazy dog."
        assertEquals(text, n(text))
        assertEquals("well-known state-of-the-art", n("well-known state-of-the-art"))
    }
}
