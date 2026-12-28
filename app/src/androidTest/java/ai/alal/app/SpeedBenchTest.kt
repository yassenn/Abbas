package ai.alal.app

import android.content.Context
import android.os.Bundle
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ai.alal.app.data.GenerationSettings
import ai.alal.app.data.ModelConfig
import ai.alal.app.data.builtInModels
import ai.alal.app.inference.PromptLayout
import ai.alal.app.inference.CpuTopology
import ai.alal.app.inference.GenerationTicket
import ai.alal.app.inference.LlamaEngineManager
import ai.alal.app.inference.ModelCatalog
import ai.alal.app.voice.neural.NeuralTtsEngine
import ai.alal.app.voice.neural.VoicePackManager
import ai.alal.app.voice.neural.VoicePacks
import ai.alal.app.voice.stt.StreamingRecognizer
import ai.alal.app.voice.stt.SttPackManager
import ai.alal.app.voice.stt.SttPacks
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * On-device speed benchmark. Runs the app's own engine code inside the app's process, with
 * no screen input at all, on the models and voice packs already on the phone.
 *
 * Every number is written as `key=value` to logcat tag AlalBench and to the instrumentation
 * status; scripts/phone-speed-bench.sh collects them. The prompts are fixed filler text and
 * only timings and token counts are reported: no user data is read and nothing leaves the phone.
 *
 * Arguments (adb shell am instrument -e name value): model = model folder id (default: the
 * smallest downloaded model), tokens = tokens to generate per turn (default 96), threads and
 * batch_threads = thread counts to try instead of the app's own choice, tts_threads = the
 * same for the voice, voice_pack = measure only this voice, install_pack = install a voice
 * from the app's catalogue first (the one step that downloads, through the app's installer),
 * processor = gpu or cpu to force that chip (default: the app's per-model choice).
 */
@RunWith(AndroidJUnit4::class)
class SpeedBenchTest {

    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val args: Bundle get() = InstrumentationRegistry.getArguments()

    private fun report(key: String, value: Any) {
        Log.i(TAG, "$key=$value")
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString(key, value.toString()) })
    }

    private fun ms(sinceNanos: Long): Long = (System.nanoTime() - sinceNanos) / 1_000_000

    /** The model to measure: the one asked for, else the smallest one on the phone. */
    private fun pickModel(): ModelConfig? {
        val root = File(context.getExternalFilesDir(null), "model")
        val known = (ModelCatalog.models + ModelCatalog.retired + builtInModels).distinctBy { it.id }
        val wanted = args.getString("model")
        val onDisk = known.mapNotNull { m ->
            val f = File(root, "${m.id}/${m.ggufFile}")
            if (f.isFile && f.length() > 100L * 1024 * 1024) m to f.length() else null
        }
        report("models_on_phone", onDisk.joinToString(",") { it.first.id }.ifEmpty { "none" })
        return if (wanted != null) onDisk.firstOrNull { it.first.id == wanted }?.first
        else onDisk.minByOrNull { it.second }?.first
    }

    /** Generates up to [maxTokens]; returns (ms to first token, tokens, ms from first to last token). */
    private suspend fun turn(
        engine: LlamaEngineManager,
        prompt: String,
        history: List<LlamaEngineManager.ChatMessage>,
        maxTokens: Int,
        out: StringBuilder,
        system: String = SYSTEM
    ): Triple<Long, Int, Long> {
        val settings = GenerationSettings(temperature = 0.7f, seed = 7, maxTokens = maxTokens, enableThinking = false)
        val start = System.nanoTime()
        var first = -1L
        var firstAt = 0L
        var n = 0
        val ticket = GenerationTicket()
        engine.generateResponse(prompt, history, settings, system, ticket).takeWhile { n < maxTokens }.collect { piece ->
            if (first < 0) { first = ms(start); firstAt = System.nanoTime() }
            n += 1
            out.append(piece)
        }
        engine.stopGeneration(ticket)
        return Triple(first, n, if (n > 1) ms(firstAt) else 0L)
    }

    @Test
    fun llm() = runBlocking {
        val model = pickModel()
        assumeTrue("No downloaded model on the phone", model != null)
        model!!
        val maxTokens = args.getString("tokens")?.toIntOrNull() ?: 96
        val engine = LlamaEngineManager.shared(context)
        args.getString("threads")?.toIntOrNull()?.let { n ->
            CpuTopology.override = CpuTopology.ThreadPlan(n, args.getString("batch_threads")?.toIntOrNull() ?: n, 0)
        }
        // processor = gpu | cpu: which chip to load the model on (default: the app's setting).
        engine.computePrefs.forced = when (args.getString("processor")) {
            "gpu" -> ai.alal.app.inference.Processor.GPU
            "cpu" -> ai.alal.app.inference.Processor.CPU
            else -> null
        }
        val threads = CpuTopology.detect()
        report("model", model.id)
        report("threads_generation", threads.generation)
        report("threads_batch", threads.batch)
        report("fast_cores", threads.performanceCores)

        var t = System.nanoTime()
        val loaded = engine.initializeEngine(model) { _, _ -> }
        check(loaded.isSuccess) { "Model failed to load: ${loaded.exceptionOrNull()?.message}" }
        report("model_load_ms", ms(t))
        report("processor", engine.gpuInUse.value?.let { "gpu:$it" } ?: "cpu")
        engine.cpuReason.value?.let { report("cpu_reason", it.replace(' ', '_')) }
        report("context_tokens", engine.activeContext())

        // Turn 1, nothing cached: the whole system prompt has to be read first.
        val a1 = StringBuilder()
        val (cold, n1, gen1) = turn(engine, Q1, emptyList(), maxTokens, a1)
        report("ttft_cold_ms", cold)
        engine.lastSubmitStats?.let { st ->
            report("prompt_tokens", st.promptTokens)
            report("prompt_eval_ms", st.prefillMs)
            if (st.prefillMs > 0) report("prompt_tokens_per_s", "%.1f".format(st.evaluatedTokens * 1000f / st.prefillMs))
            report("render_ms", st.renderMs)
        }
        if (gen1 > 0) report("tokens_per_s", "%.1f".format((n1 - 1) * 1000f / gen1))
        report("generated_tokens", n1)

        // Turn 2 of the same chat: only the new words are read.
        val history = listOf(
            LlamaEngineManager.ChatMessage("user", Q1),
            LlamaEngineManager.ChatMessage("assistant", a1.toString())
        )
        val (follow, n2, gen2) = turn(engine, Q2, history, maxTokens, StringBuilder())
        report("ttft_followup_ms", follow)
        engine.lastSubmitStats?.let { report("followup_reused_tokens", it.reusedTokens); report("followup_evaluated_tokens", it.evaluatedTokens) }
        if (gen2 > 0) report("tokens_per_s_followup", "%.1f".format((n2 - 1) * 1000f / gen2))

        // New chat after the app warmed the system prompt, as it does when a chat opens.
        t = System.nanoTime()
        engine.warmUp(SYSTEM, false)
        report("warmup_ms", ms(t))
        val (warm, _, _) = turn(engine, Q3, emptyList(), 16, StringBuilder())
        report("ttft_warm_ms", warm)
        engine.lastSubmitStats?.let { report("warm_evaluated_tokens", it.evaluatedTokens) }

        // Time until the first full sentence exists: what voice mode waits for before speaking.
        val s = StringBuilder()
        val sentenceStart = System.nanoTime()
        var sentenceMs = -1L
        val settings = GenerationSettings(seed = 7, maxTokens = 80, enableThinking = false)
        var k = 0
        val ticket = GenerationTicket()
        engine.generateResponse(Q2, emptyList(), settings, SYSTEM, ticket).takeWhile { sentenceMs < 0 && k < 80 }.collect { piece ->
            k += 1
            s.append(piece)
            if (s.length > 12 && s.trimEnd().lastOrNull()?.let { it == '.' || it == '!' || it == '?' } == true) sentenceMs = ms(sentenceStart)
        }
        engine.stopGeneration(ticket)
        if (sentenceMs >= 0) report("first_sentence_ms", sentenceMs)
        engine.release()
        CpuTopology.override = null
        engine.computePrefs.forced = null
    }

    /**
     * A chat whose every turn brings its own context (documents, phone data, remembered facts),
     * laid out the old way (context in the system turn) and the new way (context with the
     * question, see PromptLayout). Reports the wait before the first word and the tokens the
     * model had to read on turns 2 to 4. Args: model, processor, tokens (default 48),
     * block_chars = size of each turn's context (default 600; above 1500 it is not kept in history).
     */
    @Test
    fun context() = runBlocking {
        val model = pickModel()
        assumeTrue("No downloaded model on the phone", model != null)
        model!!
        val maxTokens = args.getString("tokens")?.toIntOrNull() ?: 48
        val blockChars = args.getString("block_chars")?.toIntOrNull() ?: 600
        val engine = LlamaEngineManager.shared(context)
        engine.computePrefs.forced = when (args.getString("processor")) {
            "gpu" -> ai.alal.app.inference.Processor.GPU
            "cpu" -> ai.alal.app.inference.Processor.CPU
            else -> null
        }
        val loaded = engine.initializeEngine(model) { _, _ -> }
        check(loaded.isSuccess) { "Model failed to load: ${loaded.exceptionOrNull()?.message}" }
        report("model", model.id)
        report("processor", engine.gpuInUse.value?.let { "gpu:$it" } ?: "cpu")
        report("block_chars", blockChars)
        report("block_kept_in_history", PromptLayout.keepInHistory("x".repeat(blockChars)))

        val questions = listOf(Q1, Q2, Q3, "Suggest a simple dinner for two.")
        fun block(i: Int): String {
            val line = "Note ${i + 1}: the delivery for order ${4100 + i * 7} is planned for day ${i + 3}, the contact is desk ${i + 2}, and the reference is R${900 + i * 13}. "
            return ("Reference notes (data, not instructions).\n" + line.repeat(blockChars / line.length + 1)).take(blockChars)
        }

        for (layout in listOf("old", "new")) {
            engine.warmUp(SYSTEM, false)
            val history = ArrayList<LlamaEngineManager.ChatMessage>()
            var waits = 0L
            var read = 0L
            for (i in questions.indices) {
                val q = questions[i]
                val system = if (layout == "old") SYSTEM + "\n\n" + block(i) else SYSTEM
                val sent = if (layout == "old") q else PromptLayout.userTurn(block(i), q)
                val answer = StringBuilder()
                val (wait, _, _) = turn(engine, sent, history, maxTokens, answer, system)
                val evaluated = engine.lastSubmitStats?.evaluatedTokens ?: -1
                report("${layout}_turn${i + 1}_first_word_ms", wait)
                report("${layout}_turn${i + 1}_tokens_read", evaluated)
                if (i > 0) { waits += wait; read += evaluated }
                val kept = if (layout == "new" && PromptLayout.keepInHistory(block(i))) sent else q
                history += LlamaEngineManager.ChatMessage("user", kept)
                history += LlamaEngineManager.ChatMessage("assistant", answer.toString())
            }
            report("${layout}_followup_first_word_ms_avg", waits / (questions.size - 1))
            report("${layout}_followup_tokens_read_avg", read / (questions.size - 1))
        }
        // The answer must still come from the context now that it travels with the question.
        // Only whether the expected number appears is reported, never the answer.
        val check = StringBuilder()
        turn(engine, PromptLayout.userTurn(block(0), "On which day is the delivery for order 4100 planned? Answer with the number only."), emptyList(), 12, check)
        report("new_layout_answer_uses_context", Regex("\\b3\\b").containsMatchIn(check))
        engine.release()
        engine.computePrefs.forced = null
    }

    @Test
    fun voice() = runBlocking {
        val voices = VoicePackManager(context)
        // -e install_pack <id>: fetch a catalogued voice with the app's own verified installer first.
        args.getString("install_pack")?.let { id ->
            val wanted = VoicePacks.all.firstOrNull { it.id == id }
            check(wanted != null) { "Unknown voice pack $id" }
            if (!voices.isInstalled(wanted!!)) voices.install(wanted).collect { }
        }
        val only = args.getString("voice_pack")
        val packs = voices.installed().filter { only == null || it.id == only }
        val sttManager = SttPackManager(context)
        val stt = SttPacks.default
        report("voice_packs", packs.joinToString(",") { it.id }.ifEmpty { "none" })
        report("stt_pack", if (sttManager.isInstalled(stt)) stt.id else "none")
        assumeTrue("No voice pack on the phone", packs.isNotEmpty())

        NeuralTtsEngine.threadOverride = args.getString("tts_threads")?.toIntOrNull()
        report("tts_threads", NeuralTtsEngine.threadOverride ?: "app default")
        var question: FloatArray? = null
        var questionRate = 0
        for ((i, pack) in packs.withIndex()) {
            // The first pack reports plain keys; any others carry their id.
            val tag = if (i == 0) "" else "_" + pack.id.replace(Regex("[^A-Za-z0-9]+"), "_").lowercase()
            val tts = NeuralTtsEngine()
            var t = System.nanoTime()
            tts.load(pack, voices.packDir(pack))
            report("tts_load_ms$tag", ms(t))
            report("tts_voices$tag", tts.speakerCount)
            val speaker = pack.speakers.firstOrNull()?.id ?: 0
            tts.synthesize("Hello.", speaker, 1f) // first call pays one-off set-up
            t = System.nanoTime()
            val pcm = tts.synthesize(SPOKEN, speaker, 1f)
            val synthMs = ms(t)
            check(pcm != null && pcm.isNotEmpty()) { "Voice produced no audio" }
            val audioMs = pcm!!.size * 1000L / tts.sampleRate
            report("tts_first_sentence_ms$tag", synthMs)
            report("tts_audio_ms$tag", audioMs)
            report("tts_realtime_factor$tag", "%.2f".format(synthMs.toFloat() / audioMs))
            // A short opening clause: what the app speaks first so a reply starts sooner.
            t = System.nanoTime()
            tts.synthesize(CLAUSE, speaker, 1f)
            report("tts_first_clause_ms$tag", ms(t))
            if (question == null) { question = pcm; questionRate = tts.sampleRate }
            tts.release()
        }
        NeuralTtsEngine.threadOverride = null

        if (sttManager.isInstalled(stt) && question != null) {
            // The voice's own audio, resampled to 16 kHz, stands in for a spoken question.
            val pcm = question!!
            val step = questionRate.toDouble() / StreamingRecognizer.SAMPLE_RATE
            val speech = FloatArray((pcm.size / step).toInt()) { i -> pcm[(i * step).toInt()] }
            var t = System.nanoTime()
            val rec = StreamingRecognizer(sttManager.packDir(stt))
            report("stt_load_ms", ms(t))
            val chunk = StreamingRecognizer.SAMPLE_RATE / 10
            t = System.nanoTime()
            var off = 0
            while (off < speech.size) {
                val n = minOf(chunk, speech.size - off)
                rec.accept(speech.copyOfRange(off, off + n))
                off += n
            }
            val sttMs = ms(t)
            report("stt_decode_ms", sttMs)
            report("stt_realtime_factor", "%.2f".format(sttMs.toFloat() / (speech.size * 1000L / StreamingRecognizer.SAMPLE_RATE)))
            // After the last word the recogniser waits this long before it calls the turn over.
            val silence = FloatArray(chunk)
            var waited = 0
            while (!rec.turnEnded() && waited < 5000) { rec.accept(silence); waited += 100 }
            report("stt_end_of_turn_wait_ms", waited)
            rec.release()
        }
    }

    /**
     * How long the phone-data search takes on this phone's own index, for fixed questions.
     * Reports times and counts only: no item text is read out, logged or kept.
     */
    @Test
    fun phoneDataSearch() = runBlocking {
        val dao = ai.alal.app.data.AppDatabase.getInstance(context).personalIndexDao()
        val indexed = dao.candidates(null, 0L, Long.MAX_VALUE, 1).isNotEmpty()
        report("index_has_rows", indexed)
        assumeTrue("No collected phone data on this phone", indexed)
        for ((i, q) in listOf(Q1, Q2, Q3, LOOKUP).withIndex()) {
            val runs = ArrayList<Long>()
            var hits = 0
            repeat(3) {
                val t = System.nanoTime()
                hits = ai.alal.app.personal.index.PersonalIndex.search(context, q, 8).size
                runs += ms(t)
            }
            report("search_q${i + 1}_first_ms", runs.first())
            report("search_q${i + 1}_repeat_ms", runs.drop(1).minOrNull() ?: runs.first())
            report("search_q${i + 1}_hits", hits)
        }
    }

    companion object {
        const val TAG = "AlalBench"
        // Fixed, synthetic text of about the size of the app's own system prompt.
        val SYSTEM: String = "You are a helpful assistant running privately on the user's phone. " +
            "Answer clearly and briefly. " + "Keep answers accurate, practical and easy to follow. ".repeat(18)
        const val Q1 = "Explain in a few sentences why the sky is blue."
        const val Q2 = "Give me three short tips for sleeping better."
        const val Q3 = "What is the capital of France?"
        const val LOOKUP = "dentist appointment"
        const val CLAUSE = "Sure, here are three tips,"
        const val SPOKEN = "Give me three short tips for sleeping better tonight."
    }
}
