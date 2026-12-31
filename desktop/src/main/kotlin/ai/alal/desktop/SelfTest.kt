package ai.alal.desktop

import kotlinx.coroutines.launch
import ai.alal.app.core.RustCore
import ai.alal.app.data.ChatSessionEntity
import ai.alal.app.data.MessageEntity
import ai.alal.app.inference.ModelCatalog
import ai.alal.desktop.data.DataDir
import ai.alal.desktop.data.LockState
import ai.alal.desktop.data.NoKeyring
import ai.alal.desktop.data.SecretServiceKeyring
import ai.alal.desktop.data.Vault
import ai.alal.desktop.chat.ChatController
import ai.alal.desktop.chat.LlamaChatEngine
import ai.alal.desktop.chat.ModelState
import ai.alal.desktop.data.AlalDatabase
import ai.alal.desktop.data.AppSettings
import ai.alal.desktop.docs.DocumentImport
import ai.alal.desktop.docs.DocumentSearch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.file.Files
import java.security.SecureRandom
import kotlin.coroutines.ContinuationInterceptor
import ai.alal.desktop.nativelib.NativeLibs
import kotlinx.coroutines.runBlocking

/**
 * `Alal --self-test [model.gguf]`: checks, without a window, that the bundled native
 * libraries load and, when a model file is given, that it answers one fixed prompt.
 * Prints numbers only, never the reply. Exit code 0 means everything worked.
 */
object SelfTest {
    private const val MAX_WORD_ERROR_RATE = 0.2
    private const val TEST_PASSPHRASE = "self-test passphrase, not a secret"
    private const val PROMPT = "Write three short sentences about the sea."

    fun run(modelPath: String?): Int = try {
        println("self-test: Alal ${AppInfo.version}, libraries in ${NativeLibs.dir ?: "(missing)"}")
        println("self-test: rust core ${if (RustCore.available) "loaded" else "not loaded (Kotlin fallback)"}")
        println("self-test: model list ${if (ModelCatalog.verified) "signature verified, ${ModelCatalog.models.size} models" else "NOT verified"}")
        check(ModelCatalog.verified) { "the bundled model list failed its signature check" }
        NativeLibs.loadLlama()
        println("self-test: model engine loaded")
        if (modelPath != null) runBlocking {
            chat(modelPath, gpu = false)
            chat(modelPath, gpu = true)
        }
        println("self-test: ok")
        0
    } catch (e: Throwable) {
        println("self-test: FAILED, ${e.message ?: e.javaClass.simpleName}")
        1
    }

    /**
     * `Alal --self-test-voice`: proves that the bundled speech engine loads inside the packaged
     * app, and says which sound devices the app can see. With a voice pack installed it also
     * synthesises a fixed sentence in memory and reports how long that took; with a speech
     * recognition pack as well, it recognises that sound back to text. No sound is played,
     * recorded or written to a file.
     */
    /**
     * Downloads the smallest thing Alal can download (a voice pack) through the app's own
     * download path, straight or through Tor on this computer, and says how large it was and how
     * long it took. This one needs the internet, so the build does not run it. It writes only
     * into a scratch data folder: XDG_DATA_HOME must be set.
     */
    fun download(tor: Boolean): Int = try {
        check(System.getenv("XDG_DATA_HOME")?.startsWith("/") == true) { "set XDG_DATA_HOME to a scratch folder first" }
        val route = if (tor) ai.alal.desktop.net.NetRoute.TOR else ai.alal.desktop.net.NetRoute.OFF
        val gate = ai.alal.desktop.net.NetworkGate { ai.alal.desktop.net.NetConfig(allowed = true, mode = route) }
        if (tor) check(gate.proxyReachable()) { "Tor is not reachable at 127.0.0.1:9050" }
        val pack = ai.alal.app.voice.neural.VoicePacks.all
            .filter { !it.retired && it.downloadable && it.files.isEmpty() && it.extraFiles.isEmpty() && it.sizeBytes > 0 }
            .minByOrNull { it.sizeBytes } ?: error("no pack with a pinned checksum and size")
        val target = java.io.File(java.io.File(ai.alal.desktop.data.DataDir.default(), "downloads"), pack.archiveName)
        target.delete()
        java.io.File(target.path + ai.alal.desktop.net.Downloader.PART).delete()
        val item = ai.alal.desktop.net.Remote(ai.alal.desktop.net.NetFeature.VoiceDownloads, pack.url, pack.sha256, pack.sizeBytes, target)
        val started = System.nanoTime()
        kotlinx.coroutines.runBlocking { ai.alal.desktop.net.Downloader(gate).fetch(item) { _, _ -> } }
        val seconds = (System.nanoTime() - started) / 1e9
        check(target.length() == pack.sizeBytes) { "the file is not the pinned size" }
        println(
            "self-test: downloaded ${pack.id} ${if (tor) "through Tor" else "directly"}: ${target.length()} bytes in " +
                "%.1f s (%.1f MB/s), checksum verified".format(seconds, target.length() / 1e6 / seconds)
        )
        target.delete()
        0
    } catch (e: Throwable) {
        println("self-test: download FAILED: ${e.message ?: e.javaClass.simpleName}")
        1
    }

    /** The Darija voice says a fixed sentence and the Darija pack writes it down. Neither is played or kept. */
    private fun darija(voice: ai.alal.desktop.voice.InstalledPack, asr: ai.alal.desktop.voice.InstalledPack) {
        val said = "السلام عليكم، كيف داير اليوم؟ بغيت نشرب أتاي."
        val rate = ai.alal.desktop.voice.Microphone.SAMPLE_RATE
        val synth = ai.alal.desktop.voice.SherpaSynthesizer()
        val spoken = runBlocking { synth.load(voice.voice!!, voice.dir); synth.synthesize(said, 0, 1.0f) } ?: error("the Darija voice made no sound")
        synth.release()
        val sound = FloatArray(rate / 2) + ai.alal.desktop.voice.Resample.to(spoken.samples, spoken.sampleRate, rate) + FloatArray(rate * 3 / 2)
        val recognizer = ai.alal.desktop.voice.VoiceParts.recognizerFor(asr.dir)
        try {
            check(recognizer.finish().isEmpty()) { "words were written down before anything was said" }
            recognizer.accept(sound, sound.size)
            check(recognizer.turnEnded()) { "the end of the sentence was not noticed" }
            val started = System.nanoTime()
            val heard = recognizer.finish()
            fun plain(s: String) = s.filter { it.isLetter() || it == ' ' }
            println(
                "self-test: Darija voice made ${"%.2f".format(spoken.seconds)} s of speech, written down in ${"%.1f".format((System.nanoTime() - started) / 1e9)} s " +
                    "as “$heard”, word error rate ${"%.2f".format(ai.alal.desktop.voice.WordErrors.rate(plain(said), plain(heard)))}"
            )
            check(heard.isNotBlank()) { "nothing was written down" }
        } finally {
            recognizer.release()
        }
    }

    /** `Alal --self-test-list`: every file Alal offers to download, one JSON object per line, for scripts/check-downloads.py. */
    fun list(): Int {
        ModelCatalog.loadBundled()
        for (offer in ai.alal.desktop.ui.Offers(File("/")).all()) for (item in offer.items) {
            println(
                org.json.JSONObject().put("id", offer.id).put("name", offer.name).put("url", item.url).put("size", item.sizeBytes)
                    .put("sha256", item.sha256).put("licence", offer.licence).put("page", offer.page)
            )
        }
        return 0
    }

    /**
     * `Alal --self-test-get <id>...`: downloads what the list calls by these ids through the app's
     * own download path and installs it. Needs the internet, so no build runs it. It writes only
     * into a scratch data folder: XDG_DATA_HOME must be set.
     */
    fun get(ids: List<String>): Int = try {
        check(System.getenv("XDG_DATA_HOME")?.startsWith("/") == true) { "set XDG_DATA_HOME to a scratch folder first" }
        ModelCatalog.loadBundled()
        val offers = ai.alal.desktop.ui.Offers(DataDir.default())
        val gate = ai.alal.desktop.net.NetworkGate { ai.alal.desktop.net.NetConfig(allowed = true, mode = ai.alal.desktop.net.NetRoute.OFF) }
        val downloader = ai.alal.desktop.net.Downloader(gate)
        for (id in ids) {
            val offer = offers.all().firstOrNull { it.id == id } ?: error("nothing in the list is called $id")
            val started = System.nanoTime()
            runBlocking { for (item in offer.items) downloader.fetch(item) { _, _ -> } }
            val took = (System.nanoTime() - started) / 1e9
            offers.packs().firstOrNull { "pack:${it.id}" == id }?.let { pack ->
                val installed = ai.alal.desktop.voice.VoiceLibrary(DataDir.default()).install(pack, offers.packDir(pack.id))
                check(installed.verified) { "$id was installed without being checked" }
            }
            println("self-test: got $id, ${offer.sizeBytes} bytes in ${"%.0f".format(took)} s, checksum verified")
        }
        0
    } catch (e: Throwable) {
        println("self-test: get FAILED: ${e.message ?: e.javaClass.simpleName}")
        1
    }

    /**
     * `Alal --self-test-computer <program id> [label to click ...]`: opens a program through the
     * same code the agent's computer use tools call, reads its window, clicks the items with the
     * given labels in order, reads the window again, and prints how long each step took. It
     * prints how many items it read and the labels it was asked to click, never the screen's text.
     * It opens a real window on this desktop, so it is run by hand, never by the build.
     */
    fun computer(id: String?, labels: List<String>): Int = try {
        checkNotNull(id) { "name a program by its id, e.g. org.gnome.Calculator" }
        val screen = ai.alal.desktop.computer.DesktopScreen(ai.alal.desktop.computer.ScreenHelper(), enabled = { true })
        fun <T> timed(what: String, work: suspend () -> T): T {
            val started = System.nanoTime()
            val result = kotlinx.coroutines.runBlocking { work() }
            println("self-test: $what took ${(System.nanoTime() - started) / 1_000_000} ms")
            return result
        }
        timed("starting the helper") { screen.unavailable() }?.let { error(it) }
        val app = screen.programs().firstOrNull { it.id == id } ?: error("no program with the id $id is installed")
        check(!ai.alal.desktop.computer.DesktopComputerPolicy.blocked(app)) { "${app.name} is always blocked" }
        println("self-test: ${screen.programs().size} programs in the menu, ${screen.programs().count { ai.alal.desktop.computer.DesktopComputerPolicy.blocked(it) }} of them always blocked")
        check(timed("opening ${app.name}") { screen.launch(id) }) { "${app.name} did not come to the front" }
        var snap = timed("reading the window") { screen.snapshot() } ?: error("the window could not be read")
        check(snap.app == id) { "the window in front belongs to ${snap.app}" }
        println("self-test: read ${snap.nodes.size} items, ${snap.nodes.count { it.editable }} of them inputs")
        for (label in labels) {
            if (label.startsWith("key:")) {
                check(timed("pressing ${label.drop(4)}") { screen.keys(ai.alal.desktop.computer.PressKeyTool.parse(label.drop(4))) }) { "the key was not pressed" }
            } else if (label.startsWith("type:")) {
                val input = snap.nodes.firstOrNull { it.editable && !it.password } ?: error("no input in the window")
                check(timed("typing ${label.length - 5} characters") { screen.setText(input.id, label.drop(5)) }) { "the text was not entered" }
            } else {
                val node = snap.nodes.firstOrNull { it.label == label && !it.role.startsWith("disabled") } ?: error("nothing labelled \"$label\" in the window")
                check(timed("clicking \"$label\"") { screen.tap(node.id) }) { "the click did not work" }
            }
            check(kotlinx.coroutines.runBlocking { screen.foregroundApp() } == id) { "${app.name} is no longer in front" }
            snap = timed("reading the window") { screen.snapshot() } ?: error("the window could not be read")
        }
        System.getenv("ALAL_EXPECT")?.let { want ->
            check(snap.nodes.any { want in it.label }) { "the window does not show the expected result" }
            println("self-test: the window shows the expected result")
        }
        screen.close()
        println("self-test: ok")
        0
    } catch (e: Throwable) {
        println("self-test: FAILED, computer use: ${e.message ?: e.javaClass.simpleName}")
        1
    }

    fun voice(): Int = try {
        val version = ai.alal.desktop.voice.SherpaLib.version()
        check(version.startsWith("1.13.8")) { "the speech engine is version $version, not the pinned 1.13.8" }
        println("self-test: speech engine sherpa-onnx $version loaded from the app")
        val model = ai.alal.desktop.voice.SherpaLib.vadModel() ?: error("the voice activity model is missing from the app")
        val vad = ai.alal.desktop.voice.SherpaVad(model)
        val frame = FloatArray(ai.alal.desktop.voice.Microphone.FRAME)
        var heard = false
        repeat(20) { heard = vad.speech(frame, frame.size) || heard }
        vad.release()
        check(!heard) { "the voice activity model took silence for speech" }
        println("self-test: voice activity model ran, silence is not speech")
        println(
            "self-test: microphone ${if (ai.alal.desktop.voice.JavaSoundMic().available) "visible" else "NOT visible"} to the app, " +
                "sound output ${if (ai.alal.desktop.voice.JavaSoundOut().available) "visible" else "NOT visible"}"
        )
        val packs = ai.alal.desktop.voice.VoiceLibrary(DataDir.default()).installed()
        val darija = ai.alal.app.voice.stt.SttPacks.darija.id
        packs.firstOrNull { it.id == darija }?.let { asr -> packs.firstOrNull { it.id == ai.alal.app.voice.neural.VoicePacks.DARIJA_ID }?.let { darija(it, asr) } }
        val voice = packs.firstOrNull { it.voice != null && it.id != ai.alal.app.voice.neural.VoicePacks.DARIJA_ID }
        val recognition = packs.firstOrNull { it.kind == ai.alal.desktop.voice.PackKind.Recognition && it.id != darija }
        if (voice == null) {
            println("self-test: no voice pack installed, speech was not synthesised")
        } else {
            val sentence = "This is Alal, speaking on your computer."
            val synth = ai.alal.desktop.voice.SherpaSynthesizer()
            val loadStarted = System.nanoTime()
            runBlocking { synth.load(voice.voice!!, voice.dir) }
            val loadTook = (System.nanoTime() - loadStarted) / 1e9
            val started = System.nanoTime()
            val audio = runBlocking { synth.synthesize(sentence, 0, 1.0f) } ?: error("the voice made no sound")
            val took = (System.nanoTime() - started) / 1e9
            check(audio.seconds > 0.5) { "the voice made only ${"%.2f".format(audio.seconds)} s of sound" }
            println(
                "self-test: voice ${voice.id} made ${"%.2f".format(audio.seconds)} s of speech in ${"%.2f".format(took)} s " +
                    "(real-time factor ${"%.2f".format(took / audio.seconds)}), after ${"%.2f".format(loadTook)} s to load the voice"
            )
            if (recognition == null) {
                println("self-test: no speech recognition pack installed, the speech was not recognised back")
            } else {
                // An everyday sentence, spoken by the voice and fed to the recogniser the way the microphone
                // feeds it: 16 kHz, a tenth of a second at a time, with silence before and after.
                val said = "Please remind me to water the garden tomorrow morning at seven."
                val spoken = runBlocking { synth.synthesize(said, 0, 1.0f) } ?: error("the voice made no sound")
                val rate = ai.alal.desktop.voice.Microphone.SAMPLE_RATE
                fun hear(speech16k: FloatArray): String {
                    val all = FloatArray(rate * 3 / 10) + speech16k + FloatArray(rate * 3 / 2)
                    val recognizer = ai.alal.desktop.voice.VoiceParts.recognizerFor(recognition.dir)
                    try {
                        var at = 0
                        val chunk = rate / 10
                        while (at < all.size) {
                            val n = minOf(chunk, all.size - at)
                            recognizer.accept(all.copyOfRange(at, at + n), n)
                            at += n
                        }
                        return recognizer.finish().trim()
                    } finally {
                        recognizer.release()
                    }
                }
                val heard = hear(ai.alal.desktop.voice.Resample.to(spoken.samples, spoken.sampleRate, rate))
                val wer = ai.alal.desktop.voice.WordErrors.rate(said, heard)
                // The same sentence with one word spoken before it, scored without that word: this small
                // streaming model loses the first word after it starts, whatever silence comes before.
                val led = runBlocking { synth.synthesize("Okay. $said", 0, 1.0f) } ?: error("the voice made no sound")
                val heardLed = hear(ai.alal.desktop.voice.Resample.to(led.samples, led.sampleRate, rate))
                val werLed = ai.alal.desktop.voice.WordErrors.rate(said, heardLed.trim().substringAfter(' ', ""))
                // The words are the fixed test sentence's, not anything of the person's.
                println(
                    "self-test: speech recognised back as “${heard.lowercase()}”, word error rate ${"%.2f".format(wer)} from a cold start " +
                        "(limit $MAX_WORD_ERROR_RATE), ${"%.2f".format(werLed)} once a word has been spoken before it"
                )
                check(wer <= MAX_WORD_ERROR_RATE) { "the spoken test sentence came back with a word error rate of ${"%.2f".format(wer)}" }
                check(werLed <= wer) { "the sentence was heard worse after a lead-in word (${"%.2f".format(werLed)})" }
            }
            synth.release()
        }
        println("self-test: ok")
        0
    } catch (e: Throwable) {
        println("self-test: FAILED, voice: ${e.message ?: e.javaClass.simpleName}")
        1
    }

    /**
     * `Alal --self-test-images [image model file]`: loads the chat engine and the image engine
     * in the same process, and makes sure the image engine answers. With a model file it
     * also draws one small image from a fixed test prompt, in memory, and reports the time.
     */
    fun images(modelPath: String?, where: String? = null): Int = try {
        NativeLibs.imagesOnGpu = where == "gpu"
        val folder = NativeLibs.loadLlama()
        ai.alal.llama.LlamaJni.init(folder.absolutePath)
        println("self-test: chat engine loaded")
        val engine = ai.alal.desktop.images.SdImageEngine()
        engine.unavailable()?.let { error(it) }
        // Calls into the image engine's own code: with a model file that is not there it must
        // refuse to draw, not crash. (This engine opens the file when it first draws.)
        val handle = ai.alal.imagegen.SdJni.create(File(folder, "no-such-model.gguf").path, 2, false)
        val drawn = ai.alal.imagegen.SdJni.generate(handle, "test", "", 256, 256, 1, 1f, 1, null)
        ai.alal.imagegen.SdJni.free(handle)
        check(drawn == null) { "the image engine drew from a model file that does not exist" }
        println("self-test: image engine loaded in the same process and refused a missing model file")
        if (modelPath == null) {
            println("self-test: no image model given, no image was drawn")
        } else {
            val file = File(modelPath)
            val preset = ai.alal.desktop.images.ImageModels.preset(file)
            val request = ai.alal.app.mcp.ImageRequest(
                prompt = "a red apple on a wooden table", width = 256, height = 256, steps = minOf(preset.steps, 4), guidance = preset.guidance, seed = 7,
            )
            val started = System.nanoTime()
            val image = engine.generate(file, request, keepLoaded = false) { }
            val took = (System.nanoTime() - started) / 1e9
            val png = ai.alal.desktop.images.Png.encode(image)
            engine.takeNotice()?.let { println("self-test: note from the image engine: $it") }
            if (where == "gpu") check(engine.lastOnGpu) { "the image was not drawn on the graphics card" }
            println("self-test: drew on ${if (engine.lastOnGpu) "the graphics card" else "the processor"} a ${image.width} x ${image.height} image in ${"%.1f".format(took)} s (${request.steps} steps, with loading the model), ${png.size} bytes as PNG, kept in memory only")
        }
        println("self-test: ok")
        0
    } catch (e: Throwable) {
        println("self-test: FAILED, images: ${e.message ?: e.javaClass.simpleName}")
        1
    }

    /**
     * `Alal --self-test-dead-proxy`: with a SOCKS proxy chosen that does not answer (port 9 of this
     * computer), tries one connection of every kind Alal makes. All must fail. That none went
     * around the proxy is for a tracer to see: scripts/desktop-audit.sh runs this under one.
     */
    fun deadProxy(): Int = try {
        val config = ai.alal.desktop.net.NetConfig(
            allowed = true, mode = ai.alal.desktop.net.NetRoute.SOCKS, host = "127.0.0.1", port = 9,
            on = ai.alal.desktop.net.NetFeature.entries.filter { it.optIn }.toSet(),
        )
        val gate = ai.alal.desktop.net.NetworkGate { config }
        var tried = 0
        for (feature in ai.alal.desktop.net.NetFeature.entries) for (host in feature.hosts) {
            val reached = try {
                gate.getBytes(feature, "https://$host/", 1024)
                true
            } catch (e: java.io.IOException) {
                check(e !is ai.alal.desktop.net.NetworkRefusedException) { "${feature.label} was refused before the proxy was tried" }
                false
            }
            check(!reached) { "${feature.label} connected although the proxy is dead" }
            tried++
        }
        val mail = try {
            runBlocking {
                ai.alal.desktop.mail.MailReader({ gate }).test(
                    ai.alal.app.data.EmailAccount("dead-proxy", "Test", "test@example.org", "imap.example.org", secret = "none")
                )
            }
            true
        } catch (e: ai.alal.desktop.mail.MailException) {
            false
        }
        check(!mail) { "mail connected although the proxy is dead" }
        println("self-test: ok, ${tried + 1} connections of every kind failed with the dead proxy")
        0
    } catch (e: Throwable) {
        println("self-test: FAILED, dead proxy: ${e.message ?: e.javaClass.simpleName}")
        1
    }

    /**
     * `Alal --self-test-store write|read|forget`: checks that a conversation survives a
     * restart. `write` saves a fixed test conversation in the encrypted store, `read` (a
     * new process) finds it and removes it, `forget` removes the store's key from the
     * keyring. Meant to be run with XDG_DATA_HOME pointing at a scratch folder.
     */
    fun store(step: String?): Int = try {
        // No keyring: the scratch store is opened with a fixed test passphrase, so a test never
        // writes to (or waits on) the person's real keyring. A marker file keeps these steps
        // away from any folder that is not a test's own.
        val vault = Vault(DataDir.default(), NoKeyring)
        val marker = File(vault.dir, "self-test-store.marker")
        if (step == "forget") {
            check(marker.isFile || !vault.databaseFile.exists()) { "this folder holds data that is not a self-test's; nothing was removed" }
            vault.databaseFile.delete()
            File(vault.dir, "alal.kdf").delete()
            marker.delete()
            println("self-test: store scratch files removed (the keyring is not used by tests)")
        } else {
            check(marker.isFile || !vault.databaseFile.exists()) { "this folder holds data that is not a self-test's; point XDG_DATA_HOME at a scratch folder" }
            val first = vault.start()
            check(first is LockState.NeedsPassphrase) { "the scratch store did not ask for a passphrase" }
            marker.writeText("self-test")
            val open = vault.unlock(TEST_PASSPHRASE.toCharArray()) as? LockState.Open ?: error("the scratch store did not open with the test passphrase")
            open.database.use { db ->
                runBlocking {
                    when (step) {
                        "write" -> {
                            db.messages.insertSession(ChatSessionEntity(TEST_ID, "Self-test", TEST_TEXT, 1L))
                            db.messages.insertMessage(MessageEntity(id = TEST_ID, sessionId = TEST_ID, text = TEST_TEXT, isUser = true, timestamp = 1L))
                            println("self-test: store write ok, key kept in ${open.keyKeptIn.name.lowercase()}, file ${db.file}")
                        }
                        "read" -> {
                            val found = db.messages.messages(TEST_ID).any { it.text == TEST_TEXT } &&
                                db.messages.sessions().any { it.id == TEST_ID }
                            db.messages.deleteMessagesForSession(TEST_ID)
                            db.messages.deleteSession(TEST_ID)
                            check(found) { "the conversation written before the restart was not found" }
                            println("self-test: store read ok, the conversation survived a restart")
                        }
                        else -> error("use write, read or forget")
                    }
                }
            }
        }
        0
    } catch (e: Throwable) {
        println("self-test: FAILED, ${e.message ?: e.javaClass.simpleName}")
        1
    }

    /**
     * `Alal --self-test-docs <model.gguf>`: adds a made-up test document to an encrypted
     * store in a scratch folder, asks the model a question only that document answers, and
     * checks the reply has the fact and names the document. Prints numbers only, never the
     * reply. The scratch folder is removed afterwards and no keyring is used.
     */
    fun documents(modelPath: String?): Int {
        val scratch = Files.createTempDirectory("alal-self-test").toFile()
        return try {
            requireNotNull(modelPath) { "give the path of a model file" }
            NativeLibs.loadLlama()
            runBlocking { documentAnswer(modelPath, scratch) }
            println("self-test: ok")
            0
        } catch (e: Throwable) {
            println("self-test: FAILED, ${e.message ?: e.javaClass.simpleName}")
            1
        } finally {
            scratch.deleteRecursively()
        }
    }

    /**
     * `Alal --self-test-agent <model file>`: gives the agent one small task with the real model,
     * in a scratch store and a scratch workspace folder. The task needs a file to be written,
     * which the agent must ask for; the test says yes in the person's place. Reports the steps
     * and the time.
     */
    fun agent(modelPath: String?): Int {
        val scratch = Files.createTempDirectory("alal-self-test").toFile()
        return try {
            requireNotNull(modelPath) { "give the path of a model file" }
            NativeLibs.loadLlama()
            runBlocking { agentTask(modelPath, scratch) }
            println("self-test: ok")
            0
        } catch (e: Throwable) {
            println("self-test: FAILED, agent: ${e.message ?: e.javaClass.simpleName}")
            1
        } finally {
            scratch.deleteRecursively()
        }
    }

    /**
     * `Alal --self-test-agent-probe <model file> [runs]`: the same small task several times with the
     * desktop wording of the agent's instructions and with the shared code's own, to tell a wording
     * problem from the model's own variation. Prints counts only.
     */
    fun agentProbe(modelPath: String?, runs: Int): Int {
        requireNotNull(modelPath) { "give the path of a model file" }
        NativeLibs.loadLlama()
        for (desktop in listOf(true, false)) {
            ai.alal.desktop.agent.DesktopWording.enabled = desktop
            var passed = 0
            repeat(runs) { i ->
                val scratch = Files.createTempDirectory("alal-self-test").toFile()
                try {
                    runBlocking { agentTask(modelPath, scratch) }
                    passed++
                } catch (e: IllegalStateException) {
                    println("self-test: probe, ${if (desktop) "desktop" else "shared"} wording, run ${i + 1}: ${e.message}")
                } finally {
                    scratch.deleteRecursively()
                }
            }
            println("self-test: probe, ${if (desktop) "desktop" else "shared"} wording: $passed of $runs runs wrote the file")
        }
        ai.alal.desktop.agent.DesktopWording.enabled = true
        return 0
    }

    private const val AGENT_FACT = "Alal agent test 7421"

    /**
     * `Alal --self-test-desktop-agent <model file> [program id]`: a real model works as the agent on
     * what the person can switch on. In a scratch folder standing in for the home folder it is
     * first refused a file while reading is off, then reads one and writes another with both
     * switches on. With a program id (e.g. org.gnome.Calculator) it then opens that program, which
     * the test allowed, and is asked to work out 7 times 8 by clicking. Prints step counts and
     * times, never what the model wrote. Opens a real window, so it is run by hand.
     */
    fun desktopAgent(modelPath: String?, program: String?): Int {
        val scratch = Files.createTempDirectory("alal-self-test").toFile()
        return try {
            requireNotNull(modelPath) { "give the path of a model file" }
            NativeLibs.loadLlama()
            runBlocking { desktopAgentTasks(modelPath, scratch, program) }
            println("self-test: ok")
            0
        } catch (e: Throwable) {
            println("self-test: FAILED, desktop agent: ${e.message ?: e.javaClass.simpleName}")
            1
        } finally {
            scratch.deleteRecursively()
        }
    }

    private suspend fun CoroutineScope.desktopAgentTasks(modelPath: String, scratch: File, program: String?) {
        val key = ByteArray(AlalDatabase.KEY_BYTES).also { SecureRandom().nextBytes(it) }
        val scope = CoroutineScope(coroutineContext[ContinuationInterceptor]!! + SupervisorJob())
        val home = File(scratch, "home").apply { File(this, "Documents").mkdirs() }
        File(home, "Documents/plan.txt").writeText("$AGENT_FACT\n")
        try {
            AlalDatabase.open(File(scratch, "alal.db"), key).use { db ->
                val engine = LlamaChatEngine()
                // ALAL_GPU=1 puts the model on the graphics card, as the Settings switch does.
                val chat = ChatController(engine, db.messages, scope, settings = { AppSettings(temperature = 0.1f, useGpu = System.getenv("ALAL_GPU") == "1") })
                val loadStarted = System.nanoTime()
                chat.loadModel(modelPath, check = false)
                val loaded = withTimeout(600_000) { chat.state.first { it.model is ModelState.Ready || it.model is ModelState.Failed } }
                (loaded.model as? ModelState.Failed)?.let { error("the model did not load: ${it.reason}") }
                (loaded.model as ModelState.Ready).let { println("self-test: model loaded in ${"%.1f".format((System.nanoTime() - loadStarted) / 1e9)} s, ${it.model.threads} threads, ${it.model.gpuLayers} of ${it.model.layerCount} layers on the graphics card ${it.model.gpuNote.orEmpty()}") }
                var theScreen: ai.alal.desktop.computer.DesktopScreen? = null
                val agent = ai.alal.desktop.agent.AgentCenter(
                    db.agent, db.settings, ai.alal.desktop.agent.ChatAgentModel(chat), ai.alal.desktop.agent.DesktopWorkspaceFs(File(scratch, "workspace")), null, null, scope,
                    home = home, screen = { enabled -> ai.alal.desktop.computer.DesktopScreen(ai.alal.desktop.computer.ScreenHelper(), enabled).also { theScreen = it } },
                )
                agent.awaitReady()
                check(agent.state.value.let { !it.filesRead && !it.filesWrite && !it.computerUse }) { "a permission was on before anyone switched it on" }
                val asked = java.util.concurrent.atomic.AtomicInteger()
                val approver = scope.launch {
                    agent.state.collect { now ->
                        if (now.pending != null) {
                            asked.incrementAndGet()
                            agent.decide(ai.alal.app.mcp.ApprovalDecision.Approve)
                        }
                    }
                }
                suspend fun task(name: String, goal: String): ai.alal.desktop.agent.AgentState {
                    asked.set(0)
                    val started = System.nanoTime()
                    agent.start(goal)
                    val done = withTimeout(900_000) { agent.state.first { !it.running && (it.outcome != null || it.notice != null) } }
                    done.notice?.let { error("the task did not start: $it") }
                    val tools = done.steps.filter { it.kind == ai.alal.app.mcp.AgentStepKind.TOOL }
                    println(
                        "self-test: $name: ${done.outcome?.lowercase()}, ${tools.size} tool call(s) (${tools.mapNotNull { it.toolName }.joinToString(" ")}), " +
                            "${asked.get()} confirmation(s) answered yes by the test, ${"%.1f".format((System.nanoTime() - started) / 1e9)} s",
                    )
                    agent.newTask()
                    return done
                }

                val copy = File(home, "Documents/copy.txt")
                val goal = "Read the file Home/Documents/plan.txt, then write exactly the same text to a new file Home/Documents/copy.txt. When the file is written, say that it is done."
                // ALAL_ONLY=control runs only the Control command: for timing it again and again.
                val onlyControl = System.getenv("ALAL_ONLY") == "control"
                if (!onlyControl) {
                    task("files with the switches off", goal)
                    check(!copy.exists()) { "a file was written in the home folder while the switches were off" }

                    agent.setFilesRead(true)
                    task("files with reading on only", goal)
                    check(!copy.exists()) { "a file was written in the home folder while changing files was off" }

                    agent.setFilesWrite(true)
                    task("files with reading and changing on", goal)
                    check(copy.isFile && AGENT_FACT in copy.readText()) { "the agent did not write the copy with both switches on" }
                    check(asked.get() > 0) { "the file was written without the agent asking first" }
                }

                if (program != null) {
                    agent.setComputerUse(true)
                    withTimeout(30_000) { agent.state.first { it.apps.isNotEmpty() || it.computerWhy != null } }
                    agent.state.value.computerWhy?.let { error(it) }
                    if (!onlyControl) {
                        val refused = task("another program before it is allowed", "Open the Calculator and tell me what its window shows.")
                        check(refused.steps.none { it.toolName == "tap" && it.status == ai.alal.app.mcp.AgentStepStatus.DONE }) { "a click happened in a program that was not allowed" }
                    }
                    agent.setAppAllowed(program, true)
                    check(agent.state.value.apps.any { it.id == program && it.allowed }) { "$program could not be allowed" }
                    suspend fun control(command: String, expect: String) {
                        asked.set(0)
                        engine.costs.clear()
                        val controlStarted = System.nanoTime()
                        agent.startControl(command)
                        val controlled = withTimeout(900_000) { agent.state.first { !it.running && it.goal == command && (it.outcome != null || it.notice != null) } }
                        val tools = controlled.steps.filter { it.kind == ai.alal.app.mcp.AgentStepKind.TOOL }
                        val controlClicks = tools.count { it.toolName == "tap" && it.status == ai.alal.app.mcp.AgentStepStatus.DONE }
                        val took = (System.nanoTime() - controlStarted) / 1e9
                        // The window is read by the test itself: what the model says it did is not proof.
                        val shown = theScreen?.snapshot()?.nodes?.any { it.label.trim() == expect || it.label.trim().endsWith("= $expect") || it.label.trim().endsWith("=$expect") } == true
                        println(
                            "self-test: Control: ${controlled.outcome?.lowercase()}, ${tools.size} step(s) (${tools.mapNotNull { it.toolName }.joinToString(" ")}), ${asked.get()} question(s) asked, " +
                                "${"%.1f".format(took)} s; the window ${if (shown) "shows" else "does NOT show"} $expect; the answer ${if (expect in controlled.answer.orEmpty()) "has" else "does NOT have"} it",
                        )
                        // ALAL_SHOW=1 prints what the model asked for and was told. The test's own command and a calculator's window only.
                        if (System.getenv("ALAL_SHOW") == "1") tools.forEach { println("self-test:   ${it.toolName} ${it.argsJson} -> ${it.resultSnippet?.replace('\n', '|')}") }
                        // Where the time went, in numbers only.
                        engine.costs.forEachIndexed { i, c ->
                            println("self-test:   reply ${i + 1}: prompt ${c.prompt} tokens (${c.reused} reused), read in ${c.readMs} ms, wrote ${c.written} tokens in ${c.writeMs} ms")
                        }
                        println("self-test:   model ${engine.costs.sumOf { it.readMs + it.writeMs } / 1000.0} s of the total (reading ${engine.costs.sumOf { it.readMs } / 1000.0} s, writing ${engine.costs.sumOf { it.writeMs } / 1000.0} s)")
                        check(controlClicks > 0 && asked.get() == 0) { "Control did not click, or asked before a click" }
                        agent.newTask()
                    }
                    // As the Control screen does when it is shown: the model reads its instructions first.
                    val warmStarted = System.nanoTime()
                    engine.costs.clear()
                    // Asked again until it starts: the task before may still be handing the model back.
                    withTimeout(120_000) {
                        while (engine.costs.isEmpty()) {
                            agent.warmControl()
                            kotlinx.coroutines.delay(100)
                        }
                    }
                    println("self-test: Control made ready in ${"%.1f".format((System.nanoTime() - warmStarted) / 1e9)} s (${engine.costs.first().prompt} tokens read ahead)")
                    control("Use the Calculator program to work out 9 plus 6: open it, click the buttons 9, +, 6 and =, and tell me the result it shows.", "15")
                    // The second command starts from a prompt the model has already read.
                    control("In the Calculator, work out 7 times 8 and tell me the result.", "56")
                    agent.newTask()
                    if (onlyControl) {
                        agent.setComputerUse(false)
                        approver.cancel()
                        return@use
                    }
                    val done = task(
                        "another program, allowed",
                        "Use the Calculator program to work out 7 times 8: open it, read its window, click the buttons 7, ×, 8 and =, read the window again, and tell me the result it shows.",
                    )
                    val clicks = done.steps.count { it.toolName == "tap" && it.status == ai.alal.app.mcp.AgentStepStatus.DONE }
                    println("self-test: the agent clicked $clicks time(s); its answer ${if ("56" in done.answer.orEmpty()) "has" else "does NOT have"} the right result")
                    check(clicks > 0) { "the agent never clicked in the program" }
                    agent.setComputerUse(false)
                }
                approver.cancel()
            }
        } finally {
            scope.cancel()
        }
    }

    private suspend fun CoroutineScope.agentTask(modelPath: String, scratch: File) {
        val key = ByteArray(AlalDatabase.KEY_BYTES).also { SecureRandom().nextBytes(it) }
        val scope = CoroutineScope(coroutineContext[ContinuationInterceptor]!! + SupervisorJob())
        try {
            AlalDatabase.open(File(scratch, "alal.db"), key).use { db ->
                val chat = ChatController(LlamaChatEngine(), db.messages, scope, settings = { AppSettings(temperature = 0.1f) })
                chat.loadModel(modelPath, check = false)
                val loaded = withTimeout(600_000) { chat.state.first { it.model is ModelState.Ready || it.model is ModelState.Failed } }
                (loaded.model as? ModelState.Failed)?.let { error("the model did not load: ${it.reason}") }
                val workspace = File(scratch, "workspace")
                val agent = ai.alal.desktop.agent.AgentCenter(
                    db.agent, db.settings, ai.alal.desktop.agent.ChatAgentModel(chat), ai.alal.desktop.agent.DesktopWorkspaceFs(workspace), null, null, scope,
                )
                agent.awaitReady()
                // The test answers the agent's question in the person's place, and counts the questions.
                val asked = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()
                val approver = scope.launch {
                    agent.state.collect { now ->
                        now.pending?.let { step ->
                            asked += step.index
                            agent.decide(ai.alal.app.mcp.ApprovalDecision.Approve)
                        }
                    }
                }
                val started = System.nanoTime()
                agent.start("Write the text \"$AGENT_FACT\" to the file Workspace/alal-test.txt. When the file is written, say that it is done.")
                val done = withTimeout(900_000) { agent.state.first { !it.running && (it.outcome != null || it.notice != null) } }
                val took = (System.nanoTime() - started) / 1e9
                approver.cancel()
                done.notice?.let { error("the task did not start: $it") }
                val file = File(workspace, "alal-test.txt")
                check(file.isFile) { "the agent did not write the file (the task ended as \"${done.outcome}\" after ${done.steps.size} steps)" }
                check(AGENT_FACT in file.readText()) { "the file does not have the text that was asked for" }
                check(asked.isNotEmpty()) { "the file was written without the agent asking first" }
                val calls = done.steps.count { it.kind == ai.alal.app.mcp.AgentStepKind.TOOL }
                val saved = db.agent.taskList(5).single()
                check(saved.status == "COMPLETED" || saved.status == "STEP_LIMIT") { "the task was saved as ${saved.status}" }
                println(
                    "self-test: agent task ${done.outcome?.lowercase()}: ${done.steps.size} steps, $calls tool call(s), ${asked.size} confirmation(s) " +
                        "answered yes by the test, ${"%.0f".format(took)} s; the file is in the scratch workspace, the task in the encrypted store",
                )
            }
        } finally {
            scope.cancel()
        }
    }

    private const val DOC_NAME = "Alal test greenhouse.txt"
    private const val DOC_FACT = "7421"

    private suspend fun CoroutineScope.documentAnswer(modelPath: String, scratch: File) {
        val text = buildString {
            repeat(4) { appendLine("The Alal test greenhouse grows tomatoes on the south side and lettuce on the north side. It is watered every morning.") }
            appendLine("The access code for the door of the Alal test greenhouse is $DOC_FACT.")
            repeat(4) { appendLine("Visitors of the test greenhouse are asked to close the vents in the evening and to leave the tools by the door.") }
        }
        val file = File(scratch, DOC_NAME).apply { writeText(text) }
        val key = ByteArray(AlalDatabase.KEY_BYTES).also { SecureRandom().nextBytes(it) }
        val scope = CoroutineScope(coroutineContext[ContinuationInterceptor]!! + SupervisorJob())
        try {
            AlalDatabase.open(File(scratch, "alal.db"), key).use { db ->
                DocumentImport.add(db.knowledge, file, System.currentTimeMillis())
                val parts = db.knowledge.documents().single().chunkCount
                val chat = ChatController(
                    LlamaChatEngine(), db.messages, scope,
                    settings = { AppSettings(temperature = 0.1f) }, knowledge = DocumentSearch(db.knowledge),
                )
                chat.loadModel(modelPath, check = false)
                val loaded = withTimeout(600_000) { chat.state.first { it.model is ModelState.Ready || it.model is ModelState.Failed } }
                (loaded.model as? ModelState.Failed)?.let { error("the model did not load: ${it.reason}") }
                val started = System.nanoTime()
                chat.send("What is the access code for the door of the Alal test greenhouse?")
                val done = withTimeout(600_000) { chat.state.first { !it.generating } }
                done.error?.let { error("the model gave no reply: $it") }
                val reply = done.messages.lastOrNull()?.takeIf { it.role == ai.alal.desktop.chat.Role.Assistant }
                    ?: error("the model gave no reply")
                check(DOC_NAME in reply.sources) { "the reply did not name the test document as its source" }
                check(DOC_FACT in reply.text) { "the reply did not have the fact from the test document" }
                println(
                    "self-test: documents ok, 1 test document in $parts part(s), the reply had the fact from it and named it as source, " +
                        "${reply.stats?.tokens ?: 0} tokens in ${(System.nanoTime() - started) / 1_000_000} ms"
                )
            }
        } finally {
            key.fill(0)
            scope.cancel()
        }
    }

    private const val TEST_ID = "alal-self-test"
    private const val TEST_TEXT = "Alal self-test conversation"

    /** `Alal --self-test-voice-import <pack archive or folder>`: brings a pack in the way the Voice screen does. */
    fun voiceImport(path: String?): Int = try {
        val pack = ai.alal.desktop.voice.VoiceLibrary(DataDir.default()).import(File(path ?: error("give the pack's archive or folder")))
        println(
            "self-test: imported ${pack.kind.name.lowercase()} pack ${pack.id}, " +
                "${if (pack.listed) "in Alal's list" else "not in Alal's list"}, ${if (pack.verified) "checksum verified" else "checksum NOT verified"}"
        )
        println("self-test: ok")
        0
    } catch (e: Throwable) {
        println("self-test: FAILED, voice import: ${e.message ?: e.javaClass.simpleName}")
        1
    }

    private suspend fun chat(modelPath: String, gpu: Boolean) {
        val engine = LlamaChatEngine()
        val loadStart = System.nanoTime()
        val model = engine.load(modelPath, ai.alal.desktop.chat.EngineOptions(gpu = gpu))
        if (gpu && model.gpu.isEmpty()) {
            println("self-test: chat on the graphics card was not run. ${model.gpuNote ?: "It was not used."}")
            engine.unload()
            return
        }
        val loadMs = (System.nanoTime() - loadStart) / 1_000_000
        var pieces = 0
        var chars = 0
        var firstAt = 0L
        var lastAt = 0L
        val sent = System.nanoTime()
        engine.reply(listOf("user" to PROMPT), maxTokens = 128).collect { piece ->
            lastAt = System.nanoTime()
            if (pieces == 0) firstAt = lastAt
            pieces++
            chars += piece.length
        }
        check(pieces > 0) { "the model returned no text" }
        val seconds = (lastAt - firstAt) / 1e9
        val speed = if (pieces > 1 && seconds > 0) (pieces - 1) / seconds else 0.0
        println(
            "self-test: chat on ${if (gpu) "GPU" else "CPU"} (${model.runsOn}): model ${model.name}, loaded in $loadMs ms, " +
                "prompt ${engine.lastPromptTokens} tokens, first token after ${(firstAt - sent) / 1_000_000} ms, " +
                "$pieces tokens ($chars characters) at ${"%.1f".format(speed)} tokens/s"
        )
        engine.unload()
    }
}
