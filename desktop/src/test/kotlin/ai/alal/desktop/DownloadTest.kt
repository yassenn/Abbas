package ai.alal.desktop

import ai.alal.app.inference.ModelCatalog
import ai.alal.desktop.models.ModelFiles
import ai.alal.desktop.net.DownloadState
import ai.alal.desktop.net.Downloader
import ai.alal.desktop.net.Downloads
import ai.alal.desktop.net.NetConfig
import ai.alal.desktop.net.NetFeature
import ai.alal.desktop.net.NetRoute
import ai.alal.desktop.net.NetworkRefusedException
import ai.alal.desktop.net.Remote
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class DownloadTest {
    private val net = LocalNet()
    private val dir: File = Files.createTempDirectory("alal-download-test").toFile()
    private val data = Random(7).nextBytes(300_000)
    private val sha = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
    private val target = File(dir, "model.gguf")
    private val part = File(dir, "model.gguf.part")
    private val ranges = CopyOnWriteArrayList<String>()

    @After
    fun stop() {
        net.close()
        dir.deleteRecursively()
    }

    private fun item(size: Long = data.size.toLong(), checksum: String = sha) = Remote(NetFeature.ModelDownloads, net.url("/model.gguf"), checksum, size, target)

    /** A server that continues from where the client says it is, as file servers do. */
    private fun serveWithRanges(cutAfterFirst: Boolean = false) {
        var cut = cutAfterFirst
        net.server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.getHeader("Range")
                ranges += range.orEmpty()
                val from = range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
                if (from >= data.size) return MockResponse().setResponseCode(416)
                val response = MockResponse().setResponseCode(if (range != null) 206 else 200).setBody(Buffer().write(data, from, data.size - from))
                if (cut) {
                    cut = false
                    response.setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                }
                return response
            }
        }
    }

    private fun fetch(item: Remote, downloader: Downloader = Downloader(net.gate)) = runBlocking { downloader.fetch(item) { _, _ -> } }

    private fun failure(block: () -> Unit): IOException = try {
        block()
        fail("expected the download to fail")
        throw IllegalStateException()
    } catch (e: IOException) {
        e
    }

    @Test
    fun `a file is downloaded, checked and only then put in place`() {
        serveWithRanges()
        val seen = CopyOnWriteArrayList<Pair<Long, Long>>()
        runBlocking { Downloader(net.gate).fetch(item()) { read, total -> seen += read to total } }
        assertArrayEquals(data, target.readBytes())
        assertFalse(part.exists())
        assertEquals(data.size.toLong() to data.size.toLong(), seen.last())
    }

    @Test
    fun `a file of unknown size is downloaded and checked too`() {
        serveWithRanges()
        fetch(item(size = 0))
        assertArrayEquals(data, target.readBytes())
    }

    @Test
    fun `a download that lost its connection continues from where it stopped`() {
        serveWithRanges(cutAfterFirst = true)
        failure { fetch(item()) }
        assertFalse(target.exists())
        val kept = part.length()
        assertTrue("part of the file is kept", kept in 1 until data.size)
        fetch(item())
        assertEquals(listOf("", "bytes=$kept-"), ranges.toList())
        assertArrayEquals(data, target.readBytes())
        assertFalse(part.exists())
    }

    @Test
    fun `a server that sends the whole file again instead of continuing is handled`() {
        part.writeBytes(data.copyOf(100_000))
        net.server.enqueue(MockResponse().setBody(Buffer().write(data)))
        fetch(item())
        assertEquals("bytes=100000-", net.server.takeRequest().getHeader("Range"))
        assertArrayEquals(data, target.readBytes())
    }

    @Test
    fun `a part that is already the whole file is checked and used without downloading again`() {
        serveWithRanges()
        part.writeBytes(data)
        fetch(item())
        fetch(item(size = 0).copy(target = File(dir, "other.gguf")).also { File(dir, "other.gguf.part").writeBytes(data) })
        assertEquals(listOf("bytes=${data.size}-"), ranges.toList())
        assertArrayEquals(data, File(dir, "other.gguf").readBytes())
    }

    @Test
    fun `a file that does not match its checksum is deleted`() {
        serveWithRanges()
        val wrong = "0".repeat(64)
        assertEquals(Downloader.MISMATCH, failure { fetch(item(checksum = wrong)) }.message)
        assertFalse(target.exists())
        assertFalse(part.exists())
    }

    @Test
    fun `a wrong part left from before is deleted and fetched again`() {
        serveWithRanges()
        part.writeBytes(ByteArray(data.size) { 1 })
        assertEquals(Downloader.MISMATCH, failure { fetch(item()) }.message)
        assertFalse(part.exists())
        fetch(item())
        assertArrayEquals(data, target.readBytes())
    }

    @Test
    fun `a file without a checksum is never downloaded`() {
        serveWithRanges()
        assertEquals(Downloader.NO_CHECKSUM, failure { fetch(item(checksum = "")) }.message)
        assertEquals(0, net.server.requestCount)
    }

    @Test
    fun `a file that is not the expected size is refused`() {
        serveWithRanges()
        assertEquals(Downloader.WRONG_SIZE, failure { fetch(item(size = data.size + 5L)) }.message)
        assertFalse(target.exists())
    }

    @Test
    fun `no download starts without enough free space`() {
        serveWithRanges()
        val message = failure { fetch(item(), Downloader(net.gate) { 1_000_000L }) }.message!!
        assertTrue(message, message.startsWith("Not enough free space"))
        assertEquals(0, net.server.requestCount)
        // Size unknown beforehand: the server's own figure is checked before anything is written.
        failure { fetch(item(size = 0), Downloader(net.gate) { 1_000_000L }) }
        assertFalse(part.exists() && part.length() > 0)
    }

    @Test
    fun `with the network off nothing is downloaded`() {
        serveWithRanges()
        net.config = NetConfig(allowed = false)
        assertTrue(failure { fetch(item()) } is NetworkRefusedException)
        assertEquals(0, net.server.requestCount)
    }

    @Test
    fun `a download through a proxy that is down fails and never goes direct`() {
        serveWithRanges()
        net.config = NetConfig(allowed = true, mode = NetRoute.SOCKS, host = "127.0.0.1", port = LocalNet.closedPort())
        failure { fetch(item()) }
        assertEquals(0, net.server.requestCount)
        assertFalse(target.exists())
    }

    @Test
    fun `a download through a proxy leaves the name to the proxy and resumes`() {
        FakeSocks(net.server.port).use { proxy ->
            serveWithRanges(cutAfterFirst = true)
            net.config = NetConfig(allowed = true, mode = NetRoute.SOCKS, host = "127.0.0.1", port = proxy.port)
            val through = item().copy(url = "https://${LocalNet.PROXIED_HOST}:${net.server.port}/model.gguf")
            failure { fetch(through) }
            fetch(through)
            assertArrayEquals(data, target.readBytes())
            assertEquals(setOf("${LocalNet.PROXIED_HOST}:${net.server.port}"), proxy.asked.toSet())
        }
    }

    @Test
    fun `pausing stops at once, keeps what arrived and can be continued`() = runBlocking {
        net.server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val from = request.getHeader("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
                ranges += request.getHeader("Range").orEmpty()
                val response = MockResponse().setResponseCode(if (from > 0) 206 else 200).setBody(Buffer().write(data, from, data.size - from))
                // Slow the first answer down, so that it is still arriving when it is cancelled.
                return if (from == 0) response.throttleBody(20_000, 100, TimeUnit.MILLISECONDS) else response
            }
        }
        val downloads = Downloads(CoroutineScope(Dispatchers.Default), Downloader(net.gate)::fetch)
        downloads.start("m", "Model", listOf(item()))
        withTimeout(10_000) { while (part.length() < 20_000) delay(20) }
        val started = System.nanoTime()
        downloads.pause("m")
        assertTrue(downloads.state.value["m"]!!.paused)
        delay(500)
        val kept = part.length()
        delay(500)
        assertEquals("nothing more arrives after pausing", kept, part.length())
        assertTrue(kept in 1 until data.size)
        assertFalse(target.exists())
        assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000)

        downloads.resume("m")
        withTimeout(10_000) { downloads.state.first { it["m"] == null } }
        assertEquals("bytes=$kept-", ranges.last())
        assertArrayEquals(data, target.readBytes())
    }

    @Test
    fun `cancelling deletes what arrived, and a new start begins again`() = runBlocking {
        net.server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                ranges += request.getHeader("Range").orEmpty()
                val response = MockResponse().setBody(Buffer().write(data))
                return if (ranges.size == 1) response.throttleBody(20_000, 100, TimeUnit.MILLISECONDS) else response
            }
        }
        val downloads = Downloads(CoroutineScope(Dispatchers.Default), Downloader(net.gate)::fetch)
        downloads.start("m", "Model", listOf(item()))
        withTimeout(10_000) { while (part.length() < 20_000) delay(20) }
        downloads.cancel("m")
        assertNull(downloads.state.value["m"])
        withTimeout(10_000) { while (part.exists()) delay(20) }
        assertFalse(target.exists())

        // Started again right after a cancel: the clean-up must not take the new download's file.
        var after = false
        downloads.start("m", "Model", listOf(item())) { after = true }
        withTimeout(10_000) { downloads.state.first { it["m"] == null } }
        assertTrue(after)
        assertEquals("", ranges.last())
        assertArrayEquals(data, target.readBytes())
    }

    @Test
    fun `several files count as one download, and one that is already here is not fetched again`() = runBlocking {
        serveWithRanges()
        val second = File(dir, "second.bin")
        val items = listOf(item().copy(sizeBytes = data.size.toLong()), item().copy(sizeBytes = data.size.toLong(), target = second))
        target.parentFile.mkdirs()
        target.writeBytes(data)
        val before = net.server.requestCount
        val totals = CopyOnWriteArrayList<Long>()
        val downloads = Downloads(CoroutineScope(Dispatchers.Default)) { item, progress ->
            Downloader(net.gate).fetch(item) { read, total -> progress(read, total) }
        }
        val watch = launch { downloads.state.collect { all -> all["m"]?.let { totals += it.total } } }
        downloads.start("m", "Model", items)
        withTimeout(10_000) { while (!second.isFile || downloads.state.value["m"] != null) delay(20) }
        watch.cancelAndJoin()
        assertEquals(before + 1, net.server.requestCount)
        assertArrayEquals(data, second.readBytes())
        assertTrue(totals.all { it == 0L || it == 2L * data.size })
    }

    @Test
    fun `a failed download says why and waits`() = runBlocking {
        serveWithRanges()
        val downloads = Downloads(CoroutineScope(Dispatchers.Default), Downloader(net.gate)::fetch)
        var after = false
        downloads.start("m", "Model", listOf(item(checksum = "0".repeat(64)))) { after = true }
        val failed: DownloadState = withTimeout(10_000) { downloads.state.first { it["m"]?.problem != null } }["m"]!!
        assertEquals(Downloader.MISMATCH, failed.problem)
        assertFalse("what follows a download does not run when it failed", after)
        downloads.cancel("m")
        assertNull(downloads.state.value["m"])
    }

    // ── Model list updates ───────────────────────────────────────────

    private val catalogue = javaClass.getResourceAsStream("/catalog/models.json")!!.readBytes()
    private val signature = javaClass.getResourceAsStream("/catalog/models.json.sig")!!.readBytes().toString(Charsets.UTF_8).trim()

    private fun serveCatalogue(json: ByteArray, sig: String = signature) {
        net.server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.path!!.endsWith(".sig")) MockResponse().setBody(sig) else MockResponse().setBody(Buffer().write(json))
        }
    }

    private fun tampered(): ByteArray {
        val text = catalogue.toString(Charsets.UTF_8)
        val name = Regex(""""name"\s*:\s*"([^"]+)"""").find(text)!!.groupValues[1]
        return text.replaceFirst(name, name + "x").toByteArray()
    }

    @Test
    fun `a model list is accepted only when signed and newer than the one in use`() {
        assertTrue(ModelCatalog.loadBundled())
        val v = ModelCatalog.version
        assertTrue(ModelCatalog.judge(catalogue, signature, v - 1) is ModelCatalog.Verdict.Accept)
        assertEquals(ModelCatalog.Verdict.NotNewer, ModelCatalog.judge(catalogue, signature, v))
        assertEquals("an older list is never put back", ModelCatalog.Verdict.NotNewer, ModelCatalog.judge(catalogue, signature, v + 1))
        assertEquals(ModelCatalog.Verdict.Invalid, ModelCatalog.judge(tampered(), signature, 0))
        assertEquals(ModelCatalog.Verdict.Invalid, ModelCatalog.judge(catalogue, "AAAA", 0))
        // A newer version number written into the file breaks its signature.
        val bumped = catalogue.toString(Charsets.UTF_8).replaceFirst(v.toString(), (v + 1).toString()).toByteArray()
        assertEquals(ModelCatalog.Verdict.Invalid, ModelCatalog.judge(bumped, signature, v))
    }

    @Test
    fun `a tampered, older or unreachable model list leaves the bundled one in use`() {
        assertTrue(ModelCatalog.loadBundled())
        val before = ModelCatalog.models
        val version = ModelCatalog.version
        val saved = ArrayList<String>()
        val url = net.url("/catalog/models.json")

        serveCatalogue(tampered())
        assertEquals("Update rejected: signature or contents invalid", ModelCatalog.refresh(net.gate, url) { json, _ -> saved += json })
        serveCatalogue(catalogue)
        assertEquals("Model list is up to date", ModelCatalog.refresh(net.gate, url) { json, _ -> saved += json })
        serveCatalogue(ByteArray(600_000) { 'a'.code.toByte() })
        assertEquals("Couldn't check for model updates: network error", ModelCatalog.refresh(net.gate, url) { json, _ -> saved += json })
        val requests = net.server.requestCount
        net.config = NetConfig(allowed = false)
        assertTrue(ModelCatalog.refresh(net.gate, url) { json, _ -> saved += json }.startsWith("The network is off"))
        assertEquals(requests, net.server.requestCount)

        assertEquals(before, ModelCatalog.models)
        assertEquals(version, ModelCatalog.version)
        assertTrue(saved.isEmpty())
        // What was kept from an earlier run is judged the same way at the next start.
        assertFalse(ModelCatalog.loadSaved(tampered().toString(Charsets.UTF_8), signature))
        assertFalse(ModelCatalog.loadSaved(catalogue.toString(Charsets.UTF_8), signature))
        assertFalse(ModelCatalog.loadSaved(null, null))
        assertEquals(version, ModelCatalog.version)
    }

    @Test
    fun `download addresses come from the Android source and are https on listed hosts`() {
        assertTrue(ai.alal.desktop.net.Sources.catalogueUrl.startsWith("https://raw.githubusercontent.com/"))
        assertTrue(ai.alal.desktop.net.Sources.imageModelUrl.startsWith("https://huggingface.co/"))
        assertTrue(ModelCatalog.loadBundled())
        for (entry in ModelCatalog.models) {
            assertTrue(entry.baseUrl.startsWith("https://huggingface.co/"))
            assertNotNull(entry.sha256)
        }
        val hosts = NetFeature.VoiceDownloads.hosts
        for (pack in ai.alal.app.voice.neural.VoicePacks.all.filter { it.url.isNotEmpty() }) {
            assertTrue(pack.url, hosts.any { pack.url.startsWith("https://$it/") })
        }
        assertEquals(64, ModelFiles.sha256(File("shared-sources.txt")).length)
    }
}
