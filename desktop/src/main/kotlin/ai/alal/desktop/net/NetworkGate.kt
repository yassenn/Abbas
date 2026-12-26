package ai.alal.desktop.net

import ai.alal.desktop.data.AppSettings
import okhttp3.ConnectionSpec
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.UnknownHostException
import java.util.Properties
import java.util.concurrent.TimeUnit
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
) {
    val proxied: Boolean get() = mode != NetRoute.OFF

    companion object {
        fun from(s: AppSettings) = NetConfig(s.networkAllowed, s.proxyMode, s.proxyHost, s.proxyPort)
    }
}

/** Everything in Alal that may connect, and the only hosts each may start a connection to. */
enum class NetFeature(val label: String, val hosts: List<String>) {
    ModelDownloads("Chat model downloads", listOf("huggingface.co")),
    VoiceDownloads("Voice and speech recognition pack downloads", listOf("github.com", "huggingface.co")),
    ImageDownload("Image model download", listOf("huggingface.co")),
    CatalogueUpdate("Model list updates", listOf("raw.githubusercontent.com")),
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

    /** A client for [feature] that follows the route chosen now. Build one per use, so changes apply at once. */
    fun client(feature: NetFeature, configure: OkHttpClient.Builder.() -> Unit = {}): OkHttpClient {
        val now = config()
        if (!now.allowed) throw NetworkRefusedException(OFF_MESSAGE)
        return OkHttpClient.Builder().apply {
            connectTimeout(30, TimeUnit.SECONDS)
            readTimeout(60, TimeUnit.SECONDS)
            configure()
            // After configure(), so that no caller can loosen these.
            connectionSpecs(listOf(ConnectionSpec.MODERN_TLS))
            followRedirects(true)
            followSslRedirects(false)
            if (now.proxied) {
                // Unresolved: the proxy does the lookup, not this computer.
                proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved(now.host, now.port)))
                dns(object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> =
                        throw UnknownHostException("Host names are looked up by the proxy.")
                })
            }
            testTrust?.let { sslSocketFactory(it.first, it.second) }
            addInterceptor { chain ->
                check(feature, chain.request().url)
                chain.proceed(chain.request())
            }
            // Runs for every hop of a redirect.
            addNetworkInterceptor { chain ->
                if (!chain.request().url.isHttps) throw NetworkRefusedException(HTTPS_MESSAGE)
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

    private fun check(feature: NetFeature, url: HttpUrl) {
        if (!config().allowed) throw NetworkRefusedException(OFF_MESSAGE)
        if (!url.isHttps) throw NetworkRefusedException(HTTPS_MESSAGE)
        if (url.host !in feature.hosts && url.host !in testHosts) {
            throw NetworkRefusedException("${feature.label} may not connect to that address.")
        }
    }

    companion object {
        const val OFF_MESSAGE = "The network is off. Turn on “Allow network” in Settings first."
        const val HTTPS_MESSAGE = "Only https addresses are allowed."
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
