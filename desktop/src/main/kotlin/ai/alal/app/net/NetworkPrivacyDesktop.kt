package ai.alal.app.net

import ai.alal.desktop.net.Net
import ai.alal.desktop.net.NetFeature
import ai.alal.desktop.net.NetworkGate
import ai.alal.desktop.net.NetworkRefusedException
import kotlinx.coroutines.asContextElement
import okhttp3.OkHttpClient
import kotlin.coroutines.CoroutineContext

/**
 * The desktop's NetworkPrivacy, under the Android class name that the shared cloud, web search
 * and Outlook code asks for its HTTP client. It has none of its own: every client is the
 * desktop's [NetworkGate]'s, for the feature the calling coroutine was started for with [on].
 * Code that did not say which feature it is gets no client.
 */
object NetworkPrivacy {
    const val OFF = "OFF"

    data class Route(val mode: String)

    val route: Route get() = Route(gate.mode)

    /** The app's gate. Tests put one here that trusts their local server. */
    @Volatile
    internal var gate: NetworkGate = Net.gate

    private val feature = ThreadLocal<NetFeature?>()

    /** The coroutine context in which the shared code connects as [what]. */
    fun on(what: NetFeature): CoroutineContext = feature.asContextElement(what)

    fun client(configure: OkHttpClient.Builder.() -> Unit = {}): OkHttpClient =
        gate.client(feature.get() ?: throw NetworkRefusedException("Nothing said what this connection is for."), configure)
}
