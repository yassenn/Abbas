package ai.alal.app.net

import ai.alal.app.data.EmailAccount
import ai.alal.app.personal.EmailCollector
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import java.io.File
import java.net.InetSocketAddress
import java.security.KeyStore
import java.util.Properties
import javax.mail.MessagingException
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import org.junit.Assert.fail
import org.junit.Test
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * Mail through Tor or a SOCKS proxy: the proxy must be given the mail server's NAME (so the
 * phone never looks it up itself), and nothing may go direct when the proxy is down.
 * Everything here runs on the loopback interface; no packet leaves the machine.
 */
class MailProxyTest {
    private val loopback: InetAddress = InetAddress.getLoopbackAddress()
    private val open = ArrayList<Closeable>()

    /**
     * The second name check. The desktop JVM's default verifier refuses every name (Android's
     * checks the certificate), so these tests bring one that agrees and rely on the first check.
     */
    private val accept = HostnameVerifier { _, _ -> true }

    @After fun closeAll() = open.forEach { runCatching { it.close() } }

    /** A SOCKS5 server that records what it is asked to reach, then relays to [relayPort] or refuses. */
    private inner class FakeSocks(private val relayPort: Int? = null) : Closeable {
        private val server = ServerSocket(0, 50, loopback)
        val port: Int get() = server.localPort
        /** "name:<host>:<port>" when asked by name, "ip:<address>:<port>" when the client resolved it itself. */
        val requests = CopyOnWriteArrayList<String>()

        init {
            open += this
            thread(isDaemon = true) {
                while (true) {
                    val client = try { server.accept() } catch (_: IOException) { break }
                    thread(isDaemon = true) { runCatching { serve(client) } }
                }
            }
        }

        private fun serve(client: Socket) = client.use {
            val input = DataInputStream(client.getInputStream())
            val out = client.getOutputStream()
            if (input.readUnsignedByte() != 5) { requests += "not-socks5"; return@use }
            input.readFully(ByteArray(input.readUnsignedByte()))
            out.write(byteArrayOf(5, 0)); out.flush() // no authentication
            input.readFully(ByteArray(3)) // version, command, reserved
            val target = when (input.readUnsignedByte()) {
                1 -> "ip:" + ByteArray(4).also(input::readFully).joinToString(".") { (it.toInt() and 0xff).toString() }
                3 -> "name:" + String(ByteArray(input.readUnsignedByte()).also(input::readFully), Charsets.US_ASCII)
                else -> "ip:" + ByteArray(16).also(input::readFully).joinToString(":") { (it.toInt() and 0xff).toString(16) }
            }
            requests += "$target:${input.readUnsignedShort()}"
            if (relayPort == null) {
                out.write(byteArrayOf(5, 5, 0, 1, 0, 0, 0, 0, 0, 0)); out.flush() // connection refused
                return@use
            }
            Socket(loopback, relayPort).use { upstream ->
                out.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0)); out.flush()
                val back = thread(isDaemon = true) {
                    runCatching { upstream.getInputStream().copyTo(out) }
                    runCatching { client.shutdownOutput() }
                }
                runCatching { client.getInputStream().copyTo(upstream.getOutputStream()) }
                runCatching { upstream.shutdownOutput() }
                back.join(2_000)
            }
        }

        override fun close() = server.close()
    }

    private fun account(host: String, port: Int) =
        EmailAccount(id = "a", label = "Test", email = "user@example.test", host = host, port = port, secret = "pw")

    private fun closedPort(): Int = ServerSocket(0, 1, loopback).use { it.localPort }

    @Test fun theProxyIsGivenTheServersNameNotAnAddressThePhoneLookedUp() {
        val socks = FakeSocks()
        try {
            EmailCollector.open(account("localhost", 993), "pw", NetworkPrivacy.Route(NetworkPrivacy.SOCKS, "127.0.0.1", socks.port)).close()
            fail("the fake proxy refuses every connection")
        } catch (_: Exception) {
        }
        assertEquals(
            "the mail server's name must reach the proxy unresolved (an address means the phone did the DNS lookup)",
            listOf("name:localhost:993"), socks.requests.toList()
        )
    }

    @Test fun nothingGoesDirectWhenTheProxyIsDown() {
        val mailServer = ServerSocket(0, 1, loopback).also { open += it }
        mailServer.soTimeout = 1_500
        try {
            EmailCollector.open(
                account("localhost", mailServer.localPort), "pw",
                NetworkPrivacy.Route(NetworkPrivacy.TOR, "127.0.0.1", closedPort())
            ).close()
            fail("must fail when the proxy is unreachable")
        } catch (_: Exception) {
        }
        try {
            mailServer.accept().close()
            fail("the mail server was contacted directly, around the proxy")
        } catch (_: SocketTimeoutException) {
            assertTrue(true)
        }
    }

    // ── TLS: a test certificate authority, trusted only by these tests ──────────

    /** A server identity for [name] and a client factory that trusts exactly that certificate. */
    private class TestTls(name: String) {
        val server: SSLContext
        val client: SSLSocketFactory

        init {
            val file = File.createTempFile("mailtls", ".p12").apply { delete() }
            try {
                val keytool = File(System.getProperty("java.home"), "bin/keytool").path
                val made = ProcessBuilder(
                    keytool, "-genkeypair", "-alias", "mail", "-keyalg", "RSA", "-keysize", "2048", "-validity", "2",
                    "-dname", "CN=$name", "-ext", "san=dns:$name", "-storetype", "PKCS12",
                    "-keystore", file.path, "-storepass", PASS, "-keypass", PASS
                ).redirectErrorStream(true).start()
                made.inputStream.readBytes()
                check(made.waitFor() == 0) { "keytool failed" }
                val keys = KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, PASS.toCharArray()) } }
                val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, PASS.toCharArray()) }
                server = SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) }
                val trusted = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                    load(null, null)
                    setCertificateEntry("mail", keys.getCertificate("mail"))
                }
                val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trusted) }
                client = SSLContext.getInstance("TLS").apply { init(null, tmf.trustManagers, null) }.socketFactory
            } finally {
                file.delete()
            }
        }

        private companion object { const val PASS = "test-only" }
    }

    /** An IMAP server over TLS that accepts any login. Records the commands it was sent (never arguments). */
    private inner class FakeImap(tls: TestTls) : Closeable {
        private val server = tls.server.serverSocketFactory.createServerSocket(0, 50, loopback)
        val port: Int get() = server.localPort
        val commands = CopyOnWriteArrayList<String>()

        init {
            open += this
            thread(isDaemon = true) {
                while (true) {
                    val client = try { server.accept() } catch (_: IOException) { break }
                    thread(isDaemon = true) { runCatching { serve(client) } }
                }
            }
        }

        private fun serve(client: Socket) = client.use {
            val reader = client.getInputStream().bufferedReader(Charsets.US_ASCII)
            val out = client.getOutputStream()
            fun say(line: String) { out.write((line + "\r\n").toByteArray(Charsets.US_ASCII)); out.flush() }
            say("* OK ready")
            while (true) {
                val parts = (reader.readLine() ?: break).split(' ')
                val tag = parts[0]
                val command = parts.getOrNull(1)?.uppercase().orEmpty()
                commands += command
                when (command) {
                    "CAPABILITY" -> { say("* CAPABILITY IMAP4rev1"); say("$tag OK done") }
                    "LOGOUT" -> { say("* BYE"); say("$tag OK done"); break }
                    else -> say("$tag OK done")
                }
            }
        }

        override fun close() = server.close()
    }

    @Test fun mailLogsInThroughTheProxyWithTheServersNameAndCheckedTls() {
        val tls = TestTls("localhost")
        val imap = FakeImap(tls)
        val socks = FakeSocks(relayPort = imap.port)
        val store = EmailCollector.open(
            account("localhost", imap.port), "pw",
            NetworkPrivacy.Route(NetworkPrivacy.SOCKS, "127.0.0.1", socks.port), tls.client, accept
        )
        try {
            assertTrue(store.isConnected)
        } finally {
            store.close()
        }
        assertEquals(listOf("name:localhost:${imap.port}"), socks.requests.toList())
        assertTrue("logged in: ${imap.commands}", "LOGIN" in imap.commands)
    }

    @Test fun aCertificateForAnotherNameIsRefused() {
        // Trusted by the client, but issued to another name: only the hostname check can refuse it.
        val tls = TestTls("other.example.test")
        val imap = FakeImap(tls)
        val socks = FakeSocks(relayPort = imap.port)
        val socket = ProxiedTlsSocketFactory("127.0.0.1", socks.port, "localhost", imap.port, tls.client, accept).createSocket()
        try {
            socket.connect(InetSocketAddress("192.0.2.1", imap.port), 5_000)
            fail("a certificate for another name must not be accepted")
        } catch (e: SSLException) {
            assertTrue(imap.commands.isEmpty())
        } finally {
            socket.close()
        }
        try {
            EmailCollector.open(
                account("localhost", imap.port), "pw",
                NetworkPrivacy.Route(NetworkPrivacy.SOCKS, "127.0.0.1", socks.port), tls.client, accept
            ).close()
            fail("login must not happen over a connection with the wrong certificate")
        } catch (e: MessagingException) {
            assertFalse("no address in the message: ${e.message}", e.message.orEmpty().contains("192.0.2"))
        }
        assertFalse("no password may be sent", "LOGIN" in imap.commands)
    }

    @Test fun theSecondNameCheckAloneAlsoRefuses() {
        // A good certificate for the right name, but the platform's verifier says no.
        val tls = TestTls("localhost")
        val imap = FakeImap(tls)
        val socks = FakeSocks(relayPort = imap.port)
        val socket = ProxiedTlsSocketFactory(
            "127.0.0.1", socks.port, "localhost", imap.port, tls.client, HostnameVerifier { _, _ -> false }
        ).createSocket()
        try {
            socket.connect(InetSocketAddress("192.0.2.1", imap.port), 5_000)
            fail("must be refused")
        } catch (e: SSLException) {
            assertTrue(imap.commands.isEmpty())
        } finally {
            socket.close()
        }
    }

    @Test fun theSameCertificateIsAcceptedForItsOwnName() {
        val tls = TestTls("localhost")
        val imap = FakeImap(tls)
        val socks = FakeSocks(relayPort = imap.port)
        ProxiedTlsSocketFactory("127.0.0.1", socks.port, "localhost", imap.port, tls.client, accept).createSocket().use { socket ->
            socket.soTimeout = 5_000
            socket.connect(InetSocketAddress("192.0.2.1", imap.port), 5_000)
            assertEquals("* OK ready", socket.getInputStream().bufferedReader(Charsets.US_ASCII).readLine())
        }
    }

    @Test fun withTheProxyOffNothingIsChanged() {
        val props = Properties()
        val target = NetworkPrivacy.applyToMail(props, "imap.example.test", 993, NetworkPrivacy.Route())
        assertEquals(NetworkPrivacy.MailTarget("imaps", "imap.example.test", proxied = false), target)
        assertTrue(props.isEmpty)
    }

    @Test fun withAProxyThereIsNoFallbackToADirectConnection() {
        val props = Properties()
        val target = NetworkPrivacy.applyToMail(props, "imap.example.test", 993, NetworkPrivacy.Route(NetworkPrivacy.TOR))
        assertEquals("imap", target.protocol)
        assertTrue(target.proxied)
        assertFalse("the real name must not be given to the mail library", target.host.contains("example"))
        assertEquals("false", props["mail.imap.socketFactory.fallback"])
        assertTrue(props["mail.imap.socketFactory"] is ProxiedTlsSocketFactory)
        assertFalse("the library's own SOCKS support resolves names on the phone", props.keys.any { it.toString().contains("socks") })
    }
}
