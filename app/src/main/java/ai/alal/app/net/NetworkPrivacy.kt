package ai.alal.app.net

import android.content.Context
import ai.alal.app.data.SecurityUtils
import okhttp3.OkHttpClient
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.Properties
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocketFactory

/**
 * Optional anonymising route for every connection Alal makes (web search, page
 * fetches, model downloads, mail, sign-in).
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

    /** What a mail session must be opened with: [protocol], and [host] as the address to connect to. */
    data class MailTarget(val protocol: String, val host: String, val proxied: Boolean)

    /**
     * Routes a JavaMail session (IMAP over TLS to [host]:[port]) through the same proxy, and
     * says how the session must then be opened.
     *
     * OFF: nothing changes, the library connects by itself ("imaps").
     *
     * TOR or SOCKS: the library's own SOCKS support is NOT used, because it looks the mail
     * server's name up on the phone first. The connection is made by [ProxiedTlsSocketFactory]
     * instead (the proxy resolves the name; TLS with the certificate checked against it), so
     * the library is given the "imap" protocol and a placeholder address that is never used.
     * Fail-closed: there is no fallback to a direct connection.
     */
    fun applyToMail(
        props: Properties,
        host: String,
        port: Int,
        r: Route = route,
        tls: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory,
        names: HostnameVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
    ): MailTarget {
        if (r.mode == OFF) return MailTarget("imaps", host, proxied = false)
        props["mail.imap.socketFactory"] = ProxiedTlsSocketFactory(r.host, r.port, host, port, tls, names)
        props["mail.imap.socketFactory.fallback"] = "false"
        return MailTarget("imap", MAIL_PLACEHOLDER, proxied = true)
    }

    /**
     * An address literal from the range reserved for documentation (RFC 5737): it needs no
     * DNS lookup and leads nowhere. The proxied mail socket ignores it.
     */
    private const val MAIL_PLACEHOLDER = "192.0.2.1"
}
