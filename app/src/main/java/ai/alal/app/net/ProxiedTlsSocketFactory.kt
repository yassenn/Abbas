package ai.alal.app.net

import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketException
import javax.net.SocketFactory
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Sockets for a mail session that goes through a SOCKS proxy (Tor or the user's own).
 *
 * The mail library looks a server's name up on the phone before it connects, even when it
 * is told to use a SOCKS proxy, so the phone's DNS resolver learns which mail server the
 * user has. These sockets ignore the address they are asked to connect to: they hand
 * [serverHost] to the proxy as a name, so the proxy looks it up, and then speak TLS from the
 * first byte with the certificate checked against that name. There is no direct path: if
 * the proxy cannot be reached, connecting fails.
 */
internal class ProxiedTlsSocketFactory(
    private val proxyHost: String,
    private val proxyPort: Int,
    private val serverHost: String,
    private val serverPort: Int,
    private val tls: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory,
    private val names: HostnameVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
) : SocketFactory() {

    override fun createSocket(): Socket = Tunnel()
    override fun createSocket(host: String?, port: Int): Socket = connected()
    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = connected()
    override fun createSocket(host: InetAddress?, port: Int): Socket = connected()
    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket = connected()

    private fun connected(): Socket = Tunnel().apply { connect(null, 0) }

    /** Looks like a plain socket to the mail library; inside it is TLS to the server, through the proxy. */
    private inner class Tunnel : Socket() {
        @Volatile private var secure: SSLSocket? = null
        @Volatile private var readTimeout = 0
        @Volatile private var shut = false

        override fun connect(endpoint: SocketAddress?) = connect(endpoint, 0)

        /** [endpoint] is ignored on purpose: it is a placeholder, never the server (see the class comment). */
        override fun connect(endpoint: SocketAddress?, timeout: Int) {
            if (shut) throw SocketException("Socket is closed")
            if (secure != null) throw SocketException("Already connected")
            // Unresolved on both sides: the proxy's own name is looked up when connecting to
            // it (as for every other connection Alal makes), the server's name only by the proxy.
            val raw = Socket(Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved(proxyHost, proxyPort)))
            try {
                raw.soTimeout = readTimeout
                raw.connect(InetSocketAddress.createUnresolved(serverHost, serverPort), timeout)
                val session = tls.createSocket(raw, serverHost, serverPort, true) as SSLSocket
                // The certificate must be valid for the server's name, checked during the handshake.
                session.sslParameters = session.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                session.startHandshake()
                // Checked a second time by the platform's own verifier, so the name check does
                // not rest on the handshake setting alone.
                if (!names.verify(serverHost, session.session)) {
                    throw SSLPeerUnverifiedException("The certificate is not valid for the mail server")
                }
                secure = session
            } catch (e: Exception) {
                try { raw.close() } catch (_: Exception) { }
                throw e
            }
        }

        private fun session(): SSLSocket = secure ?: throw SocketException("Socket is not connected")

        override fun getInputStream(): InputStream = session().inputStream
        override fun getOutputStream(): OutputStream = session().outputStream

        override fun setSoTimeout(timeout: Int) {
            readTimeout = timeout
            secure?.soTimeout = timeout
        }

        override fun getSoTimeout(): Int = secure?.soTimeout ?: readTimeout
        override fun setTcpNoDelay(on: Boolean) { secure?.tcpNoDelay = on }
        override fun getTcpNoDelay(): Boolean = secure?.tcpNoDelay ?: false
        override fun setKeepAlive(on: Boolean) { secure?.keepAlive = on }
        override fun getKeepAlive(): Boolean = secure?.keepAlive ?: false
        override fun isConnected(): Boolean = secure?.isConnected == true
        override fun isBound(): Boolean = secure?.isBound == true
        override fun isClosed(): Boolean = shut || secure?.isClosed == true
        override fun isInputShutdown(): Boolean = secure?.isInputShutdown ?: false
        override fun isOutputShutdown(): Boolean = secure?.isOutputShutdown ?: false
        override fun getInetAddress(): InetAddress? = secure?.inetAddress
        override fun getPort(): Int = secure?.port ?: 0
        override fun getLocalAddress(): InetAddress? = secure?.localAddress
        override fun getLocalPort(): Int = secure?.localPort ?: -1
        override fun getRemoteSocketAddress(): SocketAddress? = secure?.remoteSocketAddress
        override fun getLocalSocketAddress(): SocketAddress? = secure?.localSocketAddress
        override fun shutdownInput() { session().shutdownInput() }
        override fun shutdownOutput() { session().shutdownOutput() }

        override fun close() {
            shut = true
            try {
                secure?.close()
            } finally {
                super.close()
            }
        }

        // No address, name or content: this text can end up in a log.
        override fun toString(): String = "ProxiedTlsSocket"
    }
}
