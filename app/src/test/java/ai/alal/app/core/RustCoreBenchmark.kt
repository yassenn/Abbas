package ai.alal.app.core

import ai.alal.app.mcp.ToolCallParser
import ai.alal.app.personal.DigestParser
import ai.alal.app.personal.index.ContextPolicy
import ai.alal.app.personal.index.PersonalIndexText
import ai.alal.app.personal.index.PersonalRanker
import ai.alal.app.repository.TextChunker
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.Random
import java.util.TimeZone

/**
 * Kotlin versus Rust on the same inputs: wall time and JVM heap allocated per call.
 * Off by default; run with `./gradlew :app:testDebugUnitTest -Pbench=true --tests '*RustCoreBenchmark*'`.
 * Host JVM numbers (HotSpot, desktop CPU): ratios carry over to a phone better than absolutes.
 */
class RustCoreBenchmark {
    // java.lang.management is not on the Android compile classpath; the host JVM has it.
    private val threadBean: Any = Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)
    private val allocated = Class.forName("com.sun.management.ThreadMXBean").getMethod("getThreadAllocatedBytes", Long::class.javaPrimitiveType)
    private fun allocatedBytes(): Long = allocated.invoke(threadBean, Thread.currentThread().id) as Long

    private fun measure(name: String, runs: Int, kotlin: () -> Any?, rust: () -> Any?) {
        fun one(block: () -> Any?): Pair<Double, Double> {
            repeat(maxOf(3, runs / 5)) { block() } // warm-up
            val a0 = allocatedBytes()
            val t0 = System.nanoTime()
            repeat(runs) { block() }
            val ms = (System.nanoTime() - t0) / 1e6 / runs
            val kb = (allocatedBytes() - a0) / 1024.0 / runs
            return ms to kb
        }
        RustCore.setEnabled(false)
        val (kMs, kKb) = one(kotlin)
        RustCore.setEnabled(true)
        val (rMs, rKb) = one(rust)
        println("BENCH %-34s kotlin %9.3f ms %10.1f KB | rust %9.3f ms %10.1f KB | time x%.1f, heap x%.1f".format(name, kMs, kKb, rMs, rKb, kMs / rMs, kKb / maxOf(rKb, 0.1)))
    }

    @Test
    fun compare() {
        assumeTrue(System.getProperty("alal.bench") == "true" && RustCore.available)
        val r = Random(42)
        val vocab = List(3000) { i -> buildString { repeat(3 + r.nextInt(7)) { append('a' + r.nextInt(26)) }; if (i % 7 == 0) append("s") } }
        fun sentence(n: Int) = buildString {
            repeat(n) { append(vocab[(r.nextGaussian() * 400).toInt().let { Math.abs(it) % vocab.size }]).append(if (it % 12 == 11) ". " else " ") }
        }
        val now = 1_800_000_000_000L
        val candidates = List(5000) { PersonalRanker.Candidate(it.toLong(), "SMS", now - it * 600_000L, "[SMS] 2026-12-09 14:30 | from: Ann\n" + sentence(150)) }
        val query = "${vocab[3]} ${vocab[40]} ${vocab[200]} about my ${vocab[900]}"
        measure("personal rank, 5000 items ~1 KB", 20, { PersonalRanker.rankKotlin(query, candidates, 8, now) }, { PersonalRanker.rank(query, candidates, 8, now) })
        val few = candidates.take(300)
        measure("personal rank, 300 items", 200, { PersonalRanker.rankKotlin(query, few, 8, now) }, { PersonalRanker.rank(query, few, 8, now) })
        val doc = sentence(40_000)
        measure("chunk 40k-word document", 20, { TextChunker.chunkKotlin(doc) }, { TextChunker.chunk(doc) })
        val body = sentence(120)
        val zone = TimeZone.getTimeZone("Europe/Madrid")
        measure("index text, 200 items", 100,
            { repeat(200) { PersonalIndexText.buildKotlin("SMS", now, "Ann", null, "Messages", body, zone) } },
            { repeat(200) { PersonalIndexText.build("SMS", now, "Ann", null, "Messages", body, zone) } })
        val msg = "did Ana send me any emails about the invoice last week?"
        measure("smart-context decision", 2000, { ContextPolicy.decideKotlin(msg, ContextPolicy.Mode.SMART) }, { ContextPolicy.decide(msg, ContextPolicy.Mode.SMART) })
        val reply = "Let me check. <tool_call>{\"name\":\"personal.search\",\"arguments\":{\"query\":\"invoice\",\"source\":\"EMAIL\",\"limit\":10}}</tool_call>"
        measure("tool-call parse", 2000, { ToolCallParser.parseKotlin(reply) }, { ToolCallParser.parse(reply) })
        val digest = "SUMMARY:\n" + (1..12).joinToString("\n") { "- line $it ${sentence(12)}" } + "\nTODOS:\n" + (1..6).joinToString("\n") { "- task $it | due: 2026-11-2$it 10:00" }
        measure("digest parse", 1000, { DigestParser.parseKotlin(digest) }, { DigestParser.parse(digest) })
    }
}
