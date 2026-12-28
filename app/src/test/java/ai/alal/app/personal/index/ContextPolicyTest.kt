package ai.alal.app.personal.index

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextPolicyTest {
    private val now = 1_700_000_000_000L

    private fun smart(msg: String, known: Boolean = false, bm25: Double? = null) =
        ContextPolicy.decide(msg, ContextPolicy.Mode.SMART, known, bm25, now)

    @Test fun greetingSkips() {
        val d = smart("hello")
        assertFalse(d.inject)
        assertEquals("greeting", d.reason)
    }

    @Test fun timeAndSourceInject() {
        val d = smart("what did mom text yesterday")
        assertTrue(d.inject)
        assertTrue(d.score > 0)
    }

    @Test fun codingSkips() {
        assertFalse(smart("write a python loop").inject)
    }

    @Test fun personalPronounWithNounInjects() {
        assertTrue(smart("how many steps did I walk, check my steps").inject)
        assertTrue(smart("who called me").inject)
    }

    @Test fun knownContactInjects() {
        assertTrue(smart("anything new from Alice", known = true).inject)
    }

    @Test fun contactNameAloneDoesNotMakeAGeneralQuestionPersonal() {
        for (decide in listOf<(String, Boolean, Double?) -> ContextPolicy.Decision>(
            { m, k, b -> smart(m, k, b) },
            { m, k, b -> ContextPolicy.decideKotlin(m, ContextPolicy.Mode.SMART, k, b, now) }
        )) {
            val d = decide("What is the capital of France?", true, null)
            assertFalse(d.inject)
            assertTrue(d.hardSkip)
            assertEquals("general-knowledge", d.reason)
            assertFalse(decide("Explain how Jordan became a country", true, 9.0).inject)
            // Questions about the person, or with another personal signal, still get phone data.
            assertTrue(decide("Who is Ana?", true, null).inject)
            assertTrue(decide("what is Ana's email", true, null).inject)
            assertTrue(decide("what did France text yesterday", true, null).inject)
        }
    }

    @Test fun keywordMatchAloneOnlyCountsForABareLookup() {
        val high = ContextPolicy.BM25_THRESHOLD + 1
        assertFalse(smart("dentist", bm25 = 1.0).inject)
        assertTrue(smart("dentist", bm25 = high).inject)
        assertTrue(smart("amazon delivery", bm25 = high).inject)
        // Everyday questions share words with things on the phone; that is not a reason to read them.
        for (q in listOf(
            "tell me about the plan", "Give me three short tips for sleeping better",
            "Suggest a dinner", "Write a short paragraph about the ocean", "tips for sleeping better tonight",
            "Say hello in one short sentence"
        )) {
            val d = smart(q, bm25 = high)
            assertFalse(q, d.inject)
            assertTrue(q, d.hardSkip)
        }
    }

    @Test fun timeWordAloneNeedsAShortOrPersonalQuestion() {
        assertTrue(smart("anything new today").inject)
        assertTrue(smart("what did I do yesterday afternoon at the office").inject)
        assertTrue(smart("summarize my messages from today").inject)
        assertFalse(smart("a few ideas for a healthy dinner tonight").inject)
    }

    @Test fun aboutPhoneIgnoresKeywordMatches() {
        assertTrue(ContextPolicy.aboutPhone("who called me", false, now))
        assertTrue(ContextPolicy.aboutPhone("ping Ana", true, now))
        assertFalse(ContextPolicy.aboutPhone("dentist", false, now))
        assertFalse(ContextPolicy.aboutPhone("how was your day at work", false, now))
    }

    @Test fun modesOverride() {
        assertTrue(ContextPolicy.decide("hello", ContextPolicy.Mode.ALWAYS).inject)
        assertFalse(ContextPolicy.decide("what did mom text yesterday", ContextPolicy.Mode.OFF).inject)
    }

    @Test fun budgetScalesWithContext() {
        assertEquals(0, ContextPolicy.budgetChars(1024))
        assertEquals(0, ContextPolicy.budgetChars(2047))
        // Phone data runs at about 3 characters per token, so that is what the budget counts.
        assertEquals(3, ContextPolicy.CHARS_PER_TOKEN)
        assertEquals(921, ContextPolicy.budgetChars(2048, 15))
        assertEquals(1843, ContextPolicy.budgetChars(4096, 15))
        assertEquals(4915, ContextPolicy.budgetChars(8192, 20))
        assertEquals(12000, ContextPolicy.budgetChars(32768, 15))
        assertEquals(12000, ContextPolicy.budgetChars(32768, 99))
        // 8192 x 50% x 3 = 12288 chars, capped at 12000; 6144 x 50% x 3 = 9216 stays under the cap.
        assertEquals(12000, ContextPolicy.budgetChars(8192, 50))
        assertEquals(6144 * 50 * 3 / 100, ContextPolicy.budgetChars(6144, 50))
        assertEquals(20, ContextPolicy.DEFAULT_BUDGET_PERCENT)
        assertEquals(ContextPolicy.budgetChars(8192, 20), ContextPolicy.budgetChars(8192))
        assertTrue(ContextPolicy.budgetChars(4096, 5) < ContextPolicy.budgetChars(4096, 50))
    }

    @Test fun toolsNeedGateAndRoom() {
        assertFalse(ContextPolicy.toolsAllowed(false, 8192))
        assertFalse(ContextPolicy.toolsAllowed(true, 2048))
        assertTrue(ContextPolicy.toolsAllowed(true, 4096))
    }

    @Test fun dedupeWithinSessionAndResetOnNewSession() {
        val m = ContextPolicy.SessionMemory()
        m.begin("a")
        assertTrue(m.isNew(1L))
        m.markProvided(listOf(1L, 2L), withInventory = true)
        assertFalse(m.isNew(1L))
        assertTrue(m.isNew(3L))
        assertTrue(m.inventoryShown)
        m.begin("a")
        assertFalse(m.isNew(2L))
        m.begin("b")
        assertTrue(m.isNew(1L))
        assertFalse(m.inventoryShown)
    }

    @Test fun namesInOtherScriptsAreSeen() {
        assertEquals(listOf("What", "Zoé", "Élodie"), ContextPolicy.capitalisedWords("What did Zoé and Élodie say to iPhone?"))
        assertTrue("محمد" in ContextPolicy.arabicWords("شنو قال محمد البارح"))
    }

    @Test fun aReplacedAnswerGivesItsItemsBack() {
        val m = ContextPolicy.SessionMemory()
        m.begin("a")
        m.markProvided(listOf(1L), withInventory = true)
        m.begin("a")
        m.markProvided(listOf(1L, 2L), withInventory = false)
        m.undoLast()
        assertTrue("given to the answer that was replaced", m.isNew(2L))
        assertFalse("given to an earlier answer", m.isNew(1L))
        assertTrue(m.inventoryShown)
        m.begin("a") // a question that was given nothing
        m.undoLast()
        assertFalse(m.isNew(1L))
    }

    @Test fun onlyAWholeWordOfAContactNameCounts() {
        assertTrue(ContextPolicy.namesContact("Ana", "Ana Lopez"))
        assertTrue(ContextPolicy.namesContact("lopez", "Ana Lopez"))
        assertTrue(ContextPolicy.namesContact("Mom", "Mom's dentist"))
        assertFalse(ContextPolicy.namesContact("Say", "Sayed Ali"))
        assertFalse(ContextPolicy.namesContact("Art", "Martha"))
        assertFalse(ContextPolicy.namesContact("A", "A B"))
    }

    @Test fun questionsInFrenchAndArabicGetPhoneData() {
        for (t in listOf(
            "Qui m'a appelé hier ?", "Montre-moi mes messages", "Quels sont mes rendez-vous de cette semaine",
            "شكون عيط ليا البارح", "أرني رسائلي", "ماذا قال أحمد أمس", "chkoun 3ayt liya lbareh"
        )) assertTrue(t, smart(t).inject)
    }

    @Test fun ordinaryFrenchAndArabicQuestionsDoNot() {
        for (t in listOf("Bonjour", "Merci !", "Explique-moi la photosynthèse", "السلام عليكم", "شكرا", "ما هي عاصمة فرنسا")) {
            assertFalse(t, smart(t).inject)
        }
    }

    @Test fun englishIsNotTouchedByTheTranslation() {
        for (t in listOf("what did mom text yesterday", "write a python loop", "May I ask?", "last 3 days, in March", "who called me")) {
            assertEquals(t, CueTranslator.toEnglish(t))
        }
    }
}
