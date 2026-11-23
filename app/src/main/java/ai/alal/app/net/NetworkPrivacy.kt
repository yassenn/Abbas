package ai.alal.app.net

import android.content.Context
import ai.alal.app.data.SecurityUtils
import okhttp3.OkHttpClient
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.Properties

/**
 * Optional anonymising route for every connection Alal makes (web search, page
 * fetches, model downloads, mail, sign-in, donations).
 *
 *  - OFF:   direct connections (sites see the phone's IP).
 *  - TOR:   SOCKS5 to Orbot on 127.0.0.1:9050. Hostnames are resolved by Tor, so
 *           DNS doesn't leak either.
 *  - SOCKS: a user-provided SOCKS5 proxy.
 *
 * Fail-closed: when a proxy is selected and unreachable, requests fail instead
 * of silently going direct.
 */
object NetworkPrivacy {
    const val OFF = "OFF"
    const val TOR = "TOR"
    const val SOCKS = "SOCKS"

    data class Route(val mode: String = OFF, val host: String = "127.0.0.1", val port: Int = 9050)

    @Volatile var route: Route = Route()
        private set

    private const val KEY_MODE = "net_proxy_mode"
    private const val KEY_HOST = "net_proxy_host"
    private const val KEY_PORT = "net_proxy_port"

    fun init(context: Context) {
        val p = SecurityUtils.getEncryptedPrefs(context)
        route = Route(
            mode = p.getString(KEY_MODE, OFF) ?: OFF,
            host = p.getString(KEY_HOST, "127.0.0.1") ?: "127.0.0.1",
            port = p.getInt(KEY_PORT, 9050)
        )
    }

    fun save(context: Context, newRoute: Route) {
        val r = if (newRoute.mode == TOR) newRoute.copy(host = "127.0.0.1", port = 9050) else newRoute
        SecurityUtils.getEncryptedPrefs(context).edit()
            .putString(KEY_MODE, r.mode).putString(KEY_HOST, r.host).putInt(KEY_PORT, r.port).apply()
        route = r
    }

    private fun proxy(): Proxy? = route.takeIf { it.mode != OFF }?.let {
        // Unresolved: the proxy (Tor) does the DNS lookup, not the phone.
        Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved(it.host, it.port))
    }

    /** An OkHttp client that honours the current route. Build per use so changes apply at once. */
    fun client(configure: OkHttpClient.Builder.() -> Unit = {}): OkHttpClient =
        OkHttpClient.Builder().apply {
            proxy()?.let { proxy(it) }
            configure()
        }.build()

    /**
     * TCP-connects to the configured proxy with a short timeout. Blocking: call
     * off the main thread. Returns true when mode is OFF (nothing to reach).
     */
    fun isProxyReachable(timeoutMs: Int = 1500): Boolean {
        val r = route
        if (r.mode == OFF) return true
        return try {
            java.net.Socket().use { it.connect(InetSocketAddress(r.host, r.port), timeoutMs) }
            true
        } catch (_: Exception) {
            false
        }
    }

    /** The user-facing text for "the proxy can't be reached" in the current mode. */
    fun proxyDownMessage(): String {
        val r = route
        return if (r.mode == TOR) {
            "Orbot isn't connected. Open Orbot and wait until it says Connected, or turn off Tor in Alal's network privacy settings."
        } else {
            "Can't reach your SOCKS proxy at ${r.host}:${r.port}. Check it's running or turn it off in network privacy settings."
        }
    }

    /**
     * Pure, message-based check: a clear message when [e] looks like the proxy
     * itself is unreachable (and a proxy is in use), else null. Never touches
     * the network. See [explain] for the version that confirms with a TCP probe.
     */
    fun describeFailure(e: Throwable): String? = if (looksLikeProxyFailure(e)) proxyDownMessage() else null

    /**
     * [describeFailure] plus a confirmation: if the error looks proxy-related
     * but the proxy actually accepts connections, the proxy isn't the cause
     * (e.g. Tor reporting "SOCKS: Host unreachable" for the target) and null is
     * returned so the original message is kept. Blocking; call off the main thread.
     */
    fun explain(e: Throwable): String? {
        if (!looksLikeProxyFailure(e)) return null
        return if (isProxyReachable()) null else proxyDownMessage()
    }

    private fun looksLikeProxyFailure(e: Throwable): Boolean {
        val r = route
        if (r.mode == OFF) return false
        val hostPort = "${r.host}:${r.port}"
        var t: Throwable? = e
        var depth = 0
        while (t != null && depth++ < 8) {
            val msg = t.message.orEmpty()
            val mentionsProxy = msg.contains(hostPort) || msg.contains(r.host) && msg.contains(r.port.toString())
            when {
                t is java.net.UnknownHostException && (mentionsProxy || msg.contains(r.host)) -> return true
                t is java.net.ConnectException && (mentionsProxy || msg.contains("refused", true)) -> return true
                t is java.net.SocketException && (mentionsProxy || msg.contains("SOCKS", true) ||
                    msg.contains("refused", true)) -> return true
            }
            t = t.cause?.takeIf { it !== t }
        }
        return false
    }

    /** Route a JavaMail session (IMAP) through the same proxy. */
    fun applyToMail(props: Properties, protocol: String = "imaps") {
        val r = route
        if (r.mode == OFF) return
        props["mail.$protocol.socks.host"] = r.host
        props["mail.$protocol.socks.port"] = r.port.toString()
    }
}
