package ai.alal.app.core

import ai.alal.app.mcp.ToolCallParser
import ai.alal.app.personal.DigestParser
import ai.alal.app.personal.PersonalSummarizer
import ai.alal.app.personal.SummaryChunker
import ai.alal.app.personal.index.ChatContextBuilder
import ai.alal.app.personal.index.ContextPolicy
import ai.alal.app.personal.index.PersonalIndexText
import ai.alal.app.personal.index.PersonalRanker
import ai.alal.app.repository.Bm25
import ai.alal.app.repository.TextChunker
import ai.alal.app.ui.promptbuilder.PromptBuilder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.util.Random
import java.util.TimeZone

/**
 * The Rust core must give the same answers as the Kotlin implementations it replaces.
 * Each test runs both on fixed and on seeded random inputs. Runs on the JVM against a host
 * build of `core-rs` (Gradle passes its path in `alal.core.lib`).
 */
class RustCoreParityTest {

    @Before
    fun requireCore() {
        if (System.getProperty("alal.core.required") == "true") {
            assertTrue("Rust core host library did not load", RustCore.available)
        }
        assumeTrue(RustCore.available)
        RustCore.setEnabled(true)
    }

    @After
    fun noFallbackHappened() {
        if (RustCore.available) assertEquals("a native call failed and fell back", 0, RustCore.failures)
    }

    private val words = listOf(
        "invoice", "Invoices", "running", "parties", "boss", "the", "my", "call", "called", "Mom", "Ünïcode",
        "straße", "ΣΟΦΟΣ", "كتاب", "日本語", "😀", "code", "2024", "e-mail", "don't", "A.B.", "x", "messages",
        "passes", "dentist", "rent", "paid", "Friday", "<<<", ">>>", "meeting", "tomorrow", "OTP", "123456"
    )
    private val seps = listOf(" ", " ", " ", "  ", "\n", "\n\n", ". ", "! ", "? ", ", ", "… ", "\t", "\r\n", " - ", "|", " ", "\n \n")

    private fun text(r: Random, maxWords: Int): String = buildString {
        repeat(r.nextInt(maxWords + 1)) {
            append(words[r.nextInt(words.size)])
            append(seps[r.nextInt(seps.size)])
        }
    }

    private fun repairSurrogates(s: String): String = buildString {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()) {
                append(c).append(s[i + 1]); i += 2
            } else {
                append(if (c.isSurrogate()) '\uFFFD' else c); i++
            }
        }
    }

    private fun close(a: Double, b: Double) = Math.abs(a - b) <= 1e-9 * maxOf(1.0, Math.abs(a), Math.abs(b))

    @Test
    fun chunker() {
        val r = Random(1)
        repeat(300) {
            val t = text(r, 400)
            val target = 1 + r.nextInt(60)
            val overlap = r.nextInt(20)
            assertEquals(TextChunker.chunkKotlin(t, target, overlap), NativeCore.chunk(t, target, overlap)!!.asList())
        }
        val prose = "First sentence here. Second one!  Third?\n\nNew paragraph… and more.\nline\n \nend"
        assertEquals(TextChunker.chunkKotlin(prose, 5, 2), NativeCore.chunk(prose, 5, 2)!!.asList())
    }

    @Test
    fun terms() {
        val r = Random(2)
        repeat(500) {
            val t = text(r, 60)
            assertEquals(Bm25.terms(t), NativeCore.terms(t)!!.asList())
        }
    }

    @Test
    fun bm25Ranking() {
        val r = Random(3)
        repeat(150) {
            val docs = List(1 + r.nextInt(40)) { Bm25.Doc(it, text(r, 80), if (r.nextInt(3) == 0) text(r, 4) else "") }
            val query = text(r, 6)
            val k = r.nextInt(10)
            val floor = listOf(0.0, 0.25, 0.9)[r.nextInt(3)]
            val expected = Bm25.rankKotlin(query, docs, k, floor)
            val actual = Bm25.rank(query, docs, k, floor)
            assertEquals(expected.map { it.key }, actual.map { it.key })
            expected.zip(actual).forEach { (e, a) -> assertTrue(close(e.score, a.score)) }
        }
    }

    @Test
    fun personalRanking() {
        val r = Random(4)
        val now = 1_800_000_000_000L
        repeat(150) {
            val candidates = List(1 + r.nextInt(40)) {
                PersonalRanker.Candidate(it.toLong(), "SMS", now - r.nextInt(90) * 86_400_000L - it, text(r, 60))
            }
            val query = text(r, 5)
            val k = 1 + r.nextInt(8)
            val expected = PersonalRanker.rankKotlin(query, candidates, k, now)
            val actual = PersonalRanker.rank(query, candidates, k, now)
            assertEquals(expected.map { it.candidate.itemId }, actual.map { it.candidate.itemId })
            expected.zip(actual).forEach { (e, a) ->
                assertTrue(close(e.score, a.score))
                assertTrue(close(e.bm25, a.bm25))
            }
        }
    }

    @Test
    fun indexText() {
        val r = Random(5)
        val zones = listOf("UTC", "America/New_York", "Asia/Kolkata", "Australia/Lord_Howe", "Europe/Madrid").map { TimeZone.getTimeZone(it) }
        repeat(400) {
            val ts = 946_684_800_000L + (r.nextDouble() * 1_100_000_000_000.0).toLong()
            val zone = zones[r.nextInt(zones.size)]
            fun field() = when (r.nextInt(4)) { 0 -> null; 1 -> "  "; else -> " " + text(r, 3) }
            val sender = field(); val title = field(); val app = field()
            val body = text(r, if (r.nextInt(5) == 0) 400 else 30)
            val expected = PersonalIndexText.buildKotlin("SMS", ts, sender, title, app, body, zone)
            assertEquals(expected, NativeCore.indexText("SMS", ts, zone.getOffset(ts), sender, title, app, body))
        }
    }

    @Test
    fun contextDecision() {
        val phrases = listOf(
            "hi", "Hey there!", "thanks", "who called me", "yesterday", "last 3 days", "in March", "may", "in May",
            "my messages", "emails", "write a python loop", "what is", "explain", "the door code", "Ana", "steps",
            "this week", "what did Sam say", "files", "notifications from", "how are you", "?", "!", "tell me a joke",
            "where was I", "our meetings", "debug this", "I'm", "missed", "since October", "ok", "good morning"
        )
        val r = Random(6)
        repeat(2_000) {
            val msg = List(r.nextInt(5)) { phrases[r.nextInt(phrases.size)] }.joinToString(if (r.nextBoolean()) " " else ", ")
            val mode = ContextPolicy.Mode.values()[if (r.nextInt(6) == 0) 1 + r.nextInt(2) else 0]
            val known = r.nextInt(4) == 0
            val top = when (r.nextInt(3)) { 0 -> null; 1 -> 1.5; else -> 6.25 }
            assertEquals(msg, ContextPolicy.decideKotlin(msg, mode, known, top), ContextPolicy.decide(msg, mode, known, top))
            assertEquals(msg, ChatContextBuilder.parseSourceHintKotlin(msg), ChatContextBuilder.parseSourceHint(msg))
        }
    }

    @Test
    fun contextPackAndWrap() {
        val r = Random(7)
        repeat(300) {
            val candidates = List(r.nextInt(30)) {
                ChatContextBuilder.Candidate(r.nextInt(12).toLong(), text(r, 40), r.nextInt(8) / 2.0)
            }
            val inventory = if (r.nextBoolean()) "" else "Data inventory:\n- SMS: 3 items\n- " + text(r, 10)
            val budget = r.nextInt(900)
            var keptKotlin: List<Long>? = null
            var keptRust: List<Long>? = null
            val expected = ChatContextBuilder.packKotlin(inventory, candidates, budget) { keptKotlin = it }
            val actual = ChatContextBuilder.pack(inventory, candidates, budget) { keptRust = it }
            assertEquals(expected, actual)
            assertEquals(keptKotlin, keptRust)
            assertEquals(ChatContextBuilder.wrapKotlin(expected), ChatContextBuilder.wrap(expected))
        }
        assertEquals(ChatContextBuilder.wrapKotlin(" \n"), ChatContextBuilder.wrap(" \n"))
    }

    @Test
    fun toolCalls() {
        val parts = listOf(
            "<tool_call>", "</tool_call>", "<tool_result>", "</tool_result>", "<think>", "</think>", "{", "}", "[", "]",
            "\"name\"", ":", "\"personal.search\"", ",", "\"arguments\"", "\"query\"", "\"re\\\"nt\\n\\u00e9\"", "12", "-1.5e3",
            "true", "null", " ", "\n", "answer text", "\"a b\"", "1.", "--2", "\"limit\"", "<tool_call", "\"\\ud83d\\ude00\""
        )
        val r = Random(8)
        val fixed = listOf(
            "<tool_call>{\"name\":\"personal.search\",\"arguments\":{\"query\":\"rent\",\"limit\":5}}</tool_call>",
            "text <tool_call>{\"name\":\"a\"}</tool_call> more <tool_call>{\"name\":\"b\"}",
            "<tool_result><tool_call>{\"name\":\"x\"}</tool_call></tool_result>",
            "<tool_call>{\"name\":\"a\",\"arguments\":{\"k\":1,\"k\":[1,{\"z\":null}]}}</tool_call>",
            "<tool_call>{\"name\":\"a\",\"arguments\":7}</tool_call>", "<tool_call>oops", "nothing",
            "<tool_call>{\"name\":\"run_code\",\"code\":\"12 * 8\"}\n</tool_call>",
            "<tool_call>{\"k\":1,\"name\":\"a\",\"parameters\":{\"q\":[1,null]}}</tool_call>",
            "<tool_call>{\"name\":\"a\",\"parameters\":7,\"z\":{}}</tool_call>"
        )
        val inputs = fixed + List(3_000) { List(r.nextInt(14)) { parts[r.nextInt(parts.size)] }.joinToString("") }
        for (s in inputs) {
            assertEquals(s, ToolCallParser.parseKotlin(s), ToolCallParser.parse(s))
            assertEquals(s, ToolCallParser.stripCallsKotlin(s), ToolCallParser.stripCalls(s))
        }
    }

    @Test
    fun digests() {
        val lines = listOf(
            "SUMMARY:", "**Summary:**", "TODOS:", "To-dos:", "Tasks", "Action items:", "- Mom asked about Sunday",
            "* Missed call from Dentist", "1. Pay rent | due: 2026-11-20 10:00", "2) Reply to Ana | due: none", "- none",
            "None of these", "• Call back - Due: 2026-12-01", "", "   ", "<think>plan</think>", "- ok", "plain line",
            "- Send report |due:2026-11-21T09:30", "- x | due: tomorrow"
        )
        val r = Random(9)
        repeat(1_000) {
            val raw = List(r.nextInt(14)) { lines[r.nextInt(lines.size)] }.joinToString(if (r.nextInt(5) == 0) "\r\n" else "\n")
            assertEquals(raw, DigestParser.parseKotlin(raw), DigestParser.parse(raw))
        }
    }

    @Test
    fun noiseAndNormalise() {
        val r = Random(10)
        val samples = listOf(
            "Your verification code is 123456", "482913 is your Acme login code", "Code: 4821", "See you at 5pm",
            "one-time passcode 1", "2FA enabled", "the door code", "code 12", "OTP " + "x".repeat(300)
        ) + List(500) { text(r, 12) }
        for (s in samples) {
            assertEquals(s, PersonalSummarizer.isNoiseKotlin(s), PersonalSummarizer.isNoiseText(s))
            assertEquals(s, PersonalSummarizer.normalizeKotlin(s), NativeCore.todoNormalize(s))
        }
    }

    @Test
    fun summaryChunks() {
        val r = Random(11)
        repeat(300) {
            val sections = List(r.nextInt(6)) { text(r, 60) }
            val budget = 1 + r.nextInt(200)
            // Documented difference: a hard cut through an emoji leaves half a surrogate pair in
            // Kotlin; Rust cannot hold one and writes U+FFFD instead.
            val expected = SummaryChunker.chunkKotlin(sections, budget).map(::repairSurrogates)
            assertEquals(expected, SummaryChunker.chunk(sections, budget))
        }
    }

    @Test
    fun promptBuilder() {
        val r = Random(12)
        val all = PromptBuilder.catalogue
        repeat(500) {
            val picked = List(r.nextInt(8)) { all[r.nextInt(all.size)] }
            val draft = if (r.nextInt(4) == 0) "  " else text(r, 8)
            val ordered = picked.distinctBy { it.id }.sortedBy { b -> all.indexOfFirst { it.id == b.id } }
            val expected = if (picked.isEmpty()) draft else PromptBuilder.composeKotlin(draft, ordered)
            assertEquals(expected, PromptBuilder.buildPrompt(draft, picked))
        }
    }

    /** The Kotlin path must keep working when the core is switched off. */
    @Test
    fun switchingOffUsesKotlin() {
        RustCore.setEnabled(false)
        try {
            assertEquals(listOf("a b", "c d", "e"), TextChunker.chunk("a b c d e", 2, 0))
            assertEquals(ToolCallParser.parseKotlin("x"), ToolCallParser.parse("x"))
        } finally {
            RustCore.setEnabled(true)
        }
    }
}
