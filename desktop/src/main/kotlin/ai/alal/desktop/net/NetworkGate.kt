package ai.alal.desktop.net

import ai.alal.app.cloud.CloudProviders
import ai.alal.desktop.data.AppSettings
import okhttp3.ConnectionSpec
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketAddress
import java.net.UnknownHostException
import java.util.Properties
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/**
 * How Alal's connections are routed. The names and meaning are the Android app's
 * (its NetworkPrivacy): OFF is direct, TOR is the Tor service on this computer, SOCKS is a
 * SOCKS5 proxy the person names. With TOR or SOCKS the proxy looks host names up, and a
 * proxy that cannot be reached fails the request: nothing falls back to a direct connection.
 */
object NetRoute {
    const val OFF = "OFF"
    const val TOR = "TOR"
    const val SOCKS = "SOCKS"
    const val TOR_HOST = "127.0.0.1"
    const val TOR_PORT = 9050
    val ALL = listOf(OFF, TOR, SOCKS)
}

data class NetConfig(
    /** The master switch. Off until the person turns it on. */
    val allowed: Boolean = false,
    val mode: String = NetRoute.OFF,
    val host: String = NetRoute.TOR_HOST,
    val port: Int = NetRoute.TOR_PORT,
    /** The opt-in features (see [NetFeature.optIn]) the person turned on. None until then. */
    val on: Set<NetFeature> = emptySet(),
) {
    val proxied: Boolean get() = mode != NetRoute.OFF

    companion object {
        fun from(s: AppSettings) = NetConfig(
            s.networkAllowed, s.proxyMode, s.proxyHost, s.proxyPort,
            setOfNotNull(
                NetFeature.CloudModels.takeIf { s.cloudEnabled },
                NetFeature.WebSearch.takeIf { s.webSearchEnabled },
                NetFeature.Email.takeIf { s.emailEnabled },
            ),
        )
    }
}

/** Everything in Alal that may connect, and the only hosts each may start a connection to. */
enum class NetFeature(
    val label: String,
    val hosts: List<String>,
    /** Has a switch of its own, off by default, besides the master switch. */
    val optIn: Boolean = false,
    /** What else it connects to, in words for the person. */
    val also: String? = null,
) {
    ModelDownloads("Chat model downloads", listOf("huggingface.co")),
    VoiceDownloads("Voice and speech recognition pack downloads", listOf("github.com", "huggingface.co")),
    ImageDownload("Image model download", listOf("huggingface.co")),
    CatalogueUpdate("Model list updates", listOf("raw.githubusercontent.com")),
    CloudModels("Cloud models", CloudProviders.all.mapNotNull { it.baseUrl.toHttpUrlOrNull()?.host }, optIn = true),

    /** The only feature that may open pages it was not told of beforehand: the ones a search found. */
    WebSearch("Web search", listOf("lite.duckduckgo.com"), optIn = true, also = "the pages a search finds"),
    Email("Email", listOf("login.microsoftonline.com"), optIn = true, also = "the mail server of each account you add"),
}

/** The gate refused a connection before anything left this computer. */
class NetworkRefusedException(message: String) : IOException(message)

/**
 * The one place Alal opens network connections. Every request is HTTPS, checked against the
 * system's certificate authorities, and starts at a host its feature lists; a redirect may
 * lead to another HTTPS host (the file servers of those sites) and never to plain HTTP.
 * With the master switch off the gate refuses everything. Nothing here is logged.
 *
 * The HTTP client is OkHttp, as in the Android app, and nothing is added to what it sends.
 */
class NetworkGate internal constructor(
    private val config: () -> NetConfig,
    // Tests only: a certificate for the local test server, and that server's host names.
    private val testTrust: Pair<SSLSocketFactory, X509TrustManager>?,
    private val testHosts: Set<String>,
) {
    constructor(config: () -> NetConfig) : this(config, null, emptySet())

    /** The route chosen now, one of [NetRoute]. */
    val mode: String get() = config().mode

    /** A client for [feature] that follows the route chosen now. Build one per use, so changes apply at once. */
    fun client(feature: NetFeature, configure: OkHttpClient.Builder.() -> Unit = {}): OkHttpClient {
        val now = config()
        requireOn(feature, now)
        return OkHttpClient.Builder().apply {
            connectTimeout(30, TimeUnit.SECONDS)
            readTimeout(60, TimeUnit.SECONDS)
            configure()
            // After configure(), so that no caller can loosen these.
            connectionSpecs(listOf(ConnectionSpec.MODERN_TLS))
            followSslRedirects(false)
            if (now.proxied) {
                // Unresolved: the proxy does the lookup, not this computer.
                proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved(now.host, now.port)))
                dns(object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> =
                        throw UnknownHostException("Host names are looked up by the proxy.")
                })
            } else if (feature == NetFeature.WebSearch) {
                // A page on the web must not lead Alal to something on this computer or its network.
                dns(object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> =
                        Dns.SYSTEM.lookup(hostname).filterNot(::isPrivate).ifEmpty { throw UnknownHostException(PRIVATE_MESSAGE) }
                })
            }
            testTrust?.let { sslSocketFactory(it.first, it.second) }
            addInterceptor { chain ->
                check(feature, chain.request().url)
                chain.proceed(chain.request())
            }
            // Runs for every hop of a redirect.
            addNetworkInterceptor { chain ->
                val url = chain.request().url
                if (!url.isHttps) throw NetworkRefusedException(HTTPS_MESSAGE)
                if (feature == NetFeature.WebSearch && isLocalName(url.host) && url.host !in testHosts) throw NetworkRefusedException(PRIVATE_MESSAGE)
                chain.proceed(chain.request())
            }
        }.build()
    }

    /** A request for [url], or a refusal when it is not an address at all. */
    fun request(url: String, configure: Request.Builder.() -> Unit = {}): Request = try {
        Request.Builder().url(url).apply(configure).build()
    } catch (e: IllegalArgumentException) {
        throw NetworkRefusedException(HTTPS_MESSAGE)
    }

    /** The whole of a small file. @throws IOException when it is refused, fails or is larger than [maxBytes] */
    fun getBytes(feature: NetFeature, url: String, maxBytes: Int): ByteArray =
        client(feature) { callTimeout(30, TimeUnit.SECONDS) }.newCall(request(url)).execute().use { response ->
            if (!response.isSuccessful) throw IOException("The server answered ${response.code}.")
            val body = response.body ?: throw IOException("The server sent nothing.")
            if (body.contentLength() > maxBytes) throw IOException("The file is larger than expected.")
            val source = body.source()
            val buffer = Buffer()
            while (buffer.size <= maxBytes && source.read(buffer, 8192) != -1L) Unit
            if (buffer.size > maxBytes) throw IOException("The file is larger than expected.")
            buffer.readByteArray()
        }

    /**
     * True when the chosen proxy answers as a SOCKS5 proxy. Only the proxy is contacted,
     * no site. False when the network is off or no proxy is chosen.
     */
    fun proxyReachable(): Boolean {
        val now = config()
        if (!now.allowed || !now.proxied) return false
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(now.host, now.port), 5000)
                socket.soTimeout = 5000
                socket.getOutputStream().apply { write(byteArrayOf(5, 1, 0)); flush() }
                val input = socket.getInputStream()
                input.read() == 5 && input.read() == 0
            }
        } catch (e: IOException) {
            false
        } catch (e: IllegalArgumentException) {
            false
        }
    }

    /**
     * What a mail session needs to read [host] through this gate. The mail library never opens a
     * connection itself: it asks for a socket, and gets one that connects by the route chosen now,
     * is TLS with the server's name checked, and fails when the proxy does. The library is given
     * [MAIL_PLACEHOLDER] as the server's address, so it has no name to look up on this computer
     * and nowhere to go if it ever tried on its own.
     */
    fun mailProperties(host: String, port: Int): Properties {
        val now = config()
        requireOn(NetFeature.Email, now)
        if (host.isBlank() || host.any { it.isWhitespace() || it == '/' } || port !in 1..65535) {
            throw NetworkRefusedException("That is not the address of a mail server.")
        }
        return Properties().apply {
            put("mail.store.protocol", "imap")
            put("mail.imap.socketFactory", MailSockets(host, port))
            put("mail.imap.socketFactory.fallback", "false")
            // The socket is already TLS when the library gets it.
            put("mail.imap.ssl.enable", "false")
            put("mail.imap.starttls.enable", "false")
            put("mail.imap.connectiontimeout", if (now.proxied) "30000" else "15000")
            put("mail.imap.timeout", "30000")
        }
    }

    private inner class MailSockets(private val host: String, private val port: Int) : SocketFactory() {
        override fun createSocket(): Socket = MailSocket(host, port)
        override fun createSocket(host: String?, port: Int): Socket = refuse()
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = refuse()
        override fun createSocket(host: InetAddress?, port: Int): Socket = refuse()
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket = refuse()
        private fun refuse(): Nothing = throw NetworkRefusedException("Only the gate chooses where mail connects.")
    }

    /** A TLS connection to one mail server, whatever address [connect] is given. */
    private inner class MailSocket(private val host: String, private val port: Int) : Socket() {
        @Volatile private var tls: SSLSocket? = null
        @Volatile private var closed = false
        private var readTimeout = 0

        override fun connect(endpoint: SocketAddress?) = connect(endpoint, 0)

        override fun connect(endpoint: SocketAddress?, timeout: Int) {
            val now = config()
            requireOn(NetFeature.Email, now)
            val plain = if (now.proxied) Socket(Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved(now.host, now.port)))
            else Socket(Proxy.NO_PROXY)
            try {
                // With a proxy the name goes to it unresolved.
                plain.connect(if (now.proxied) InetSocketAddress.createUnresolved(host, port) else InetSocketAddress(host, port), timeout)
                plain.soTimeout = readTimeout
                val factory = testTrust?.first ?: SSLSocketFactory.getDefault() as SSLSocketFactory
                val secure = factory.createSocket(plain, host, port, true) as SSLSocket
                secure.sslParameters = secure.sslParameters.apply {
                    endpointIdentificationAlgorithm = "HTTPS"
                    protocols = arrayOf("TLSv1.3", "TLSv1.2")
                }
                secure.startHandshake()
                tls = secure
            } catch (e: Exception) {
                runCatching { plain.close() }
                throw e
            }
        }

        private fun open() = tls ?: throw IOException("The mail connection is not open.")
        override fun getInputStream(): InputStream = open().inputStream
        override fun getOutputStream(): OutputStream = open().outputStream
        override fun setSoTimeout(timeout: Int) { readTimeout = timeout; tls?.soTimeout = timeout }
        override fun getSoTimeout(): Int = readTimeout
        override fun isConnected() = tls != null
        override fun isClosed() = closed
        override fun close() { closed = true; tls?.close(); super.close() }
    }

    private fun requireOn(feature: NetFeature, now: NetConfig) {
        if (!now.allowed) throw NetworkRefusedException(OFF_MESSAGE)
        if (feature.optIn && feature !in now.on) throw NetworkRefusedException("${feature.label} is off. Turn it on in Settings first.")
    }

    private fun check(feature: NetFeature, url: HttpUrl) {
        requireOn(feature, config())
        if (!url.isHttps) throw NetworkRefusedException(HTTPS_MESSAGE)
        if (feature == NetFeature.WebSearch && url.host !in testHosts) {
            if (isLocalName(url.host)) throw NetworkRefusedException(PRIVATE_MESSAGE)
            return
        }
        if (url.host !in feature.hosts && url.host !in testHosts) {
            throw NetworkRefusedException("${feature.label} may not connect to that address.")
        }
    }

    companion object {
        const val OFF_MESSAGE = "The network is off. Turn on “Allow network” in Settings first."
        const val HTTPS_MESSAGE = "Only https addresses are allowed."
        private const val PRIVATE_MESSAGE = "That address is on this computer or its own network."

        /** The address the mail library is given in place of the server's. */
        const val MAIL_PLACEHOLDER = "127.0.0.1"

        /** Names and bare addresses that a page found on the web has no business pointing to. */
        internal fun isLocalName(host: String): Boolean =
            '.' !in host || ':' in host || host.all { it.isDigit() || it == '.' } ||
                listOf(".localhost", ".local", ".internal", ".lan", ".home.arpa").any(host::endsWith)

        internal fun isPrivate(a: InetAddress): Boolean =
            a.isLoopbackAddress || a.isAnyLocalAddress || a.isLinkLocalAddress || a.isSiteLocalAddress || a.isMulticastAddress ||
                (a.address.size == 16 && (a.address[0].toInt() and 0xfe) == 0xfc)
    }
}

/** The app's gate and the settings it follows. */
object Net {
    @Volatile
    var config: NetConfig = NetConfig()

    val gate = NetworkGate { config }
}

/** Addresses read at build time from the Android source, so there is one copy of each. */
object Sources {
    private val properties: Properties by lazy {
        Properties().apply { Sources::class.java.getResourceAsStream("/alal-catalog.properties")?.use { load(it) } }
    }
    val catalogueUrl: String get() = properties.getProperty("catalogUrl", "")
    val imageModelUrl: String get() = properties.getProperty("imageModelUrl", "")
}
