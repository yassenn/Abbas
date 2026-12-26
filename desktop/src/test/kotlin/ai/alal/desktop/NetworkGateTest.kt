package ai.alal.desktop

import ai.alal.desktop.data.AppSettings
import ai.alal.desktop.net.NetConfig
import ai.alal.desktop.net.NetFeature
import ai.alal.desktop.net.NetRoute
import ai.alal.desktop.net.NetworkGate
import ai.alal.desktop.net.NetworkRefusedException
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** A local HTTPS server with its own certificate, and a gate that trusts it. Nothing leaves this computer. */
class LocalNet : AutoCloseable {
    private val held = HeldCertificate.Builder().addSubjectAlternativeName("localhost").addSubjectAlternativeName(PROXIED_HOST)
        .addSubjectAlternativeName("lite.duckduckgo.com").addSubjectAlternativeName("garden.example.org").build()
    private val trust = HandshakeCertificates.Builder().addTrustedCertificate(held.certificate).build()
    val serverTls = HandshakeCertificates.Builder().heldCertificate(held).build().sslSocketFactory()
    val server = MockWebServer().apply {
        useHttps(serverTls, false)
        start(InetAddress.getLoopbackAddress(), 0)
    }

    @Volatile
    var config = NetConfig(allowed = true)
    val gate = NetworkGate({ config }, trust.sslSocketFactory() to trust.trustManager, setOf("localhost", PROXIED_HOST))

    fun url(path: String) = "https://localhost:${server.port}$path"

    override fun close() = server.shutdown()

    companion object {
        /** A name no resolver knows: a request for it succeeds only when the proxy is given the name. */
        const val PROXIED_HOST = "models.test"

        fun closedPort(): Int = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
    }
}

/** A SOCKS5 proxy on this computer that sends every connection to [targetPort] and notes what it was asked for. */
class FakeSocks(private val targetPort: Int) : AutoCloseable {
    private val listener = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
    val port: Int get() = listener.localPort

    /** "name:port" for a host name the client left to the proxy, "address" for one it had already looked up. */
    val asked = CopyOnWriteArrayList<String>()

    init {
        thread(isDaemon = true) {
            while (true) {
                val client = try { listener.accept() } catch (e: IOException) { break }
                thread(isDaemon = true) { runCatching { serve(client) }; runCatching { client.close() } }
            }
        }
    }

    private fun serve(client: Socket) {
        val input = DataInputStream(client.getInputStream())
        val output = client.getOutputStream()
        if (input.read() != 5) return
        input.skipBytes(input.read())
        output.write(byteArrayOf(5, 0)); output.flush()
        if (input.read() != 5) return
        val command = input.read()
        input.read()
        when (input.read()) {
            3 -> {
                val name = ByteArray(input.read()).also { input.readFully(it) }.toString(Charsets.US_ASCII)
                asked += "$name:${input.readUnsignedShort()}"
            }
            1 -> { input.skipBytes(6); asked += "address" }
            else -> { input.skipBytes(18); asked += "address" }
        }
        if (command != 1) return
        Socket(InetAddress.getLoopbackAddress(), targetPort).use { target ->
            output.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0)); output.flush()
            val back = thread(isDaemon = true) { runCatching { target.getInputStream().copyTo(output) }; runCatching { client.close() } }
            runCatching { input.copyTo(target.getOutputStream()) }
            back.join(2000)
        }
    }

    override fun close() = listener.close()
}

class NetworkGateTest {
    private val net = LocalNet()

    @After
    fun stop() = net.close()

    @Test
    fun `the network is off until the person turns it on`() {
        assertFalse(AppSettings().networkAllowed)
        assertFalse(NetConfig().allowed)
        assertEquals(NetRoute.OFF, AppSettings().proxyMode)
    }

    @Test
    fun `with the switch off the gate refuses everything`() {
        net.config = NetConfig(allowed = false)
        net.server.enqueue(MockResponse().setBody("x"))
        for (feature in NetFeature.entries) {
            assertThrows(NetworkRefusedException::class.java) { net.gate.getBytes(feature, net.url("/f"), 100) }
        }
        net.config = NetConfig(allowed = false, on = NetFeature.entries.toSet())
        for (feature in NetFeature.entries) {
            assertThrows(NetworkRefusedException::class.java) { net.gate.getBytes(feature, net.url("/f"), 100) }
        }
        assertThrows(NetworkRefusedException::class.java) { net.gate.mailProperties("localhost", 993) }
        assertFalse(net.gate.proxyReachable())
        assertEquals(0, net.server.requestCount)
    }

    @Test
    fun `a client made while the switch was on stops when it is turned off`() {
        net.server.enqueue(MockResponse().setBody("x"))
        val client = net.gate.client(NetFeature.ModelDownloads)
        net.config = NetConfig(allowed = false)
        assertThrows(NetworkRefusedException::class.java) { client.newCall(net.gate.request(net.url("/f"))).execute() }
        assertEquals(0, net.server.requestCount)
    }

    @Test
    fun `a request over https to a listed host goes through`() {
        net.server.enqueue(MockResponse().setBody("hello"))
        assertEquals("hello", net.gate.getBytes(NetFeature.ModelDownloads, net.url("/f"), 100).toString(Charsets.UTF_8))
        val sent = net.server.takeRequest()
        // Nothing identifying is added: only what the HTTP client always sends.
        val transport = setOf("host", "connection", ":authority", ":scheme", ":method", ":path")
        assertEquals(setOf("accept-encoding", "user-agent"), sent.headers.names().map { it.lowercase() }.toSet() - transport)
        assertTrue(sent.getHeader("User-Agent")!!.startsWith("okhttp/"))
    }

    @Test
    fun `cleartext is refused`() {
        MockWebServer().use { plain ->
            plain.start(InetAddress.getLoopbackAddress(), 0)
            plain.enqueue(MockResponse().setBody("x"))
            assertThrows(NetworkRefusedException::class.java) {
                net.gate.getBytes(NetFeature.ModelDownloads, "http://localhost:${plain.port}/f", 100)
            }
            assertThrows(NetworkRefusedException::class.java) { net.gate.getBytes(NetFeature.ModelDownloads, "ftp://localhost/f", 100) }
            assertEquals(0, plain.requestCount)
        }
    }

    @Test
    fun `a redirect to cleartext is not followed`() {
        MockWebServer().use { plain ->
            plain.start(InetAddress.getLoopbackAddress(), 0)
            plain.enqueue(MockResponse().setBody("x"))
            net.server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "http://localhost:${plain.port}/f"))
            assertThrows(IOException::class.java) { net.gate.getBytes(NetFeature.ModelDownloads, net.url("/f"), 100) }
            assertEquals(0, plain.requestCount)
        }
    }

    @Test
    fun `a host the feature does not list is refused`() {
        val strict = NetworkGate { NetConfig(allowed = true) }
        assertThrows(NetworkRefusedException::class.java) { strict.getBytes(NetFeature.ModelDownloads, net.url("/f"), 100) }
        assertThrows(NetworkRefusedException::class.java) {
            strict.getBytes(NetFeature.CatalogueUpdate, "https://huggingface.co.example.org/f", 100)
        }
        assertEquals(0, net.server.requestCount)
    }

    @Test
    fun `a file larger than allowed is refused`() {
        net.server.enqueue(MockResponse().setBody("x".repeat(500)))
        assertThrows(IOException::class.java) { net.gate.getBytes(NetFeature.ModelDownloads, net.url("/f"), 100) }
    }

    @Test
    fun `with the proxy down nothing falls back to a direct connection`() {
        net.server.enqueue(MockResponse().setBody("x"))
        net.config = NetConfig(allowed = true, mode = NetRoute.SOCKS, host = "127.0.0.1", port = LocalNet.closedPort())
        assertThrows(IOException::class.java) { net.gate.getBytes(NetFeature.ModelDownloads, net.url("/f"), 100) }
        assertEquals(0, net.server.requestCount)
        assertFalse(net.gate.proxyReachable())
    }

    @Test
    fun `with a proxy set the host name is left to the proxy`() {
        FakeSocks(net.server.port).use { proxy ->
            net.server.enqueue(MockResponse().setBody("through"))
            net.config = NetConfig(allowed = true, mode = NetRoute.SOCKS, host = "127.0.0.1", port = proxy.port)
            val url = "https://${LocalNet.PROXIED_HOST}:${net.server.port}/f"
            assertEquals("through", net.gate.getBytes(NetFeature.ModelDownloads, url, 100).toString(Charsets.UTF_8))
            assertEquals(listOf("${LocalNet.PROXIED_HOST}:${net.server.port}"), proxy.asked.toList())
            assertTrue(net.gate.proxyReachable())
        }
    }

    @Test
    fun `Tor is always the Tor service on this computer`() {
        val tor = AppSettings(proxyMode = "TOR", proxyHost = "elsewhere.example", proxyPort = 1).normalized()
        assertEquals("127.0.0.1" to 9050, tor.proxyHost to tor.proxyPort)
        assertEquals("OFF", AppSettings(proxyMode = "nonsense").normalized().proxyMode)
    }

    /** The build fails here when a class outside the gate could open a connection. */
    @Test
    fun `only the network gate opens connections`() {
        val shared = File("shared-sources.txt").readLines().map { it.trim() }.filter { it.endsWith(".kt") && !it.startsWith("#") }
            .map { File("../app/src/main/java", it) }
        val own = File("src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue(own.size > 50 && shared.size > 30)
        // Anything that can open a connection by itself.
        val anywhere = Regex(
            """\bSocket\s*\(|ServerSocket|DatagramSocket|SocketChannel|MulticastSocket|\bURL\s*\(|\bURI\s*\([^)]*\)\s*\.toURL|openConnection|""" +
                """openStream\s*\(|HttpURLConnection|HttpsURLConnection|java\.net\.http|OkHttpClient(\.Builder)?\s*\(|\.newBuilder\s*\(|""" +
                """import okhttp3\S* as |SocketFactory|jakarta\.mail|\bjava\.rmi|""" +
                """InetAddress\.getByName|InetAddress\.getAllByName|Desktop\.getDesktop\(\)\.browse"""
        )
        // One exception: OpenPage.kt hands an https page to the person's browser when they click its link.
        // Only that call is allowed there, only there, and only Session.openPage may use it.
        val browse = "Desktop.getDesktop().browse(page)"
        fun checked(file: File) = if (file.path.endsWith("/desktop/ui/OpenPage.kt")) code(file).replaceFirst(browse, "") else code(file)
        val offenders = (own + shared).filter { it.name != "NetworkGate.kt" && anywhere.containsMatchIn(checked(it)) }.map { it.name }
        val opens = (own + shared).filter { Regex("""openInBrowser\s*\(|xdg-open""").containsMatchIn(code(it)) }.map { it.name }.sorted()
        assertEquals("only these may open the browser", listOf("AppModel.kt", "OpenPage.kt"), opens)
        assertEquals("these files could open a connection outside the gate", emptyList<String>(), offenders)
        // The HTTP library itself stays inside the net package.
        // (Android's CloudLlm, WebSearchRepository and OutlookAuth build requests with it; their client is the gate's.)
        val library = own.filter { !it.path.contains("/desktop/net/") && it.name != "NetworkPrivacyDesktop.kt" && Regex("""\bokhttp3\.|\bokio\.""").containsMatchIn(code(it)) }.map { it.name }
        assertEquals("these files use the HTTP library outside the net package", emptyList<String>(), library)
        // The mail library could connect by itself. One class uses it, and only with the gate's properties.
        val mail = (own + shared).filter { Regex("""javax\.mail|com\.sun\.mail""").containsMatchIn(code(it)) }
        assertEquals(listOf("MailReader.kt"), mail.map { it.name })
        val reader = code(mail.single())
        assertEquals(listOf("Session.getInstance(properties)"), Regex("""Session\.get\w*Instance\([^)]*\)""").findAll(reader).map { it.value }.toList())
        assertTrue(reader.contains("val properties = gate().mailProperties(account.host, account.port)"))
        assertFalse(Regex("""socks|proxy\.host|\.socketFactory|setDebug|mail\.debug|Transport""").containsMatchIn(reader))
    }

    /** A source file without its comments, so that words in prose do not count. */
    private fun code(file: File): String =
        file.readText().replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "").lines().joinToString("\n") { it.substringBefore("//") }
}
