package ai.alal.app.cloud

import ai.alal.app.net.NetworkPrivacy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * A cloud service Alal can send a chat to, with the user's own key. Only official,
 * OpenAI-compatible HTTPS endpoints of established providers: no scraping, no other
 * app's screen, no unofficial relays.
 */
data class CloudProvider(
    val id: String,
    val name: String,
    /** HTTPS base; "/chat/completions" and "/models" are appended. */
    val baseUrl: String,
    /** Where the user creates a key. Shown as text, never opened automatically. */
    val keyPage: String,
    /** Free or paid, in a few words. */
    val pricing: String
)

object CloudProviders {
    val all: List<CloudProvider> = listOf(
        CloudProvider("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", "openrouter.ai/keys", "Credits, plus free models"),
        CloudProvider("deepseek", "DeepSeek", "https://api.deepseek.com", "platform.deepseek.com", "Credits"),
        CloudProvider("groq", "Groq", "https://api.groq.com/openai/v1", "console.groq.com/keys", "Free tier"),
        CloudProvider("gemini", "Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "aistudio.google.com/apikey", "Free tier"),
        CloudProvider("mistral", "Mistral", "https://api.mistral.ai/v1", "console.mistral.ai", "Free tier"),
        CloudProvider("cerebras", "Cerebras", "https://api.cerebras.ai/v1", "cloud.cerebras.ai", "Free tier")
    )

    fun byId(id: String?): CloudProvider? = all.firstOrNull { it.id == id }
}

/** Everything one cloud request needs. Held in memory only for the length of a reply. */
class CloudTarget(val provider: CloudProvider, val model: String, internal val apiKey: String) {
    /** Shown next to cloud replies, e.g. "OpenRouter · some/model". Never contains the key. */
    val label: String get() = "${provider.name} · $model"
    override fun toString(): String = "CloudTarget(${provider.id}, $model)"
}

/** Pure request/response handling (no Android, no network), so it is unit tested directly. */
object CloudProtocol {
    const val MAX_HISTORY = 20

    fun requestBody(
        model: String,
        system: String,
        history: List<Pair<String, String>>,
        prompt: String,
        temperature: Float,
        topP: Float,
        maxTokens: Int
    ): String {
        val messages = JSONArray()
        if (system.isNotBlank()) messages.put(JSONObject().put("role", "system").put("content", system))
        history.takeLast(MAX_HISTORY).forEach { (role, content) ->
            if (content.isNotBlank()) messages.put(JSONObject().put("role", role).put("content", content))
        }
        messages.put(JSONObject().put("role", "user").put("content", prompt))
        return JSONObject()
            .put("model", model)
            .put("messages", messages)
            .put("stream", true)
            .put("temperature", temperature.toDouble())
            .put("top_p", topP.toDouble())
            .put("max_tokens", maxTokens)
            .toString()
    }

    sealed interface Event {
        data class Text(val text: String) : Event
        object Done : Event
        data class Failure(val message: String) : Event
    }

    /** One line of a server-sent-event stream; null for lines that carry nothing to show. */
    fun parseLine(line: String): Event? {
        if (!line.startsWith("data:")) return null
        val data = line.substring(5).trim()
        if (data.isEmpty()) return null
        if (data == "[DONE]") return Event.Done
        return try {
            val json = JSONObject(data)
            json.optJSONObject("error")?.let { return Event.Failure(cleanMessage(it.optString("message"))) }
            val delta = json.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta") ?: return null
            if (delta.isNull("content")) return null
            delta.optString("content").takeIf { it.isNotEmpty() }?.let { Event.Text(it) }
        } catch (_: Exception) {
            null
        }
    }

    /** A short, plain reason for a failed request. Never echoes the request or the key. */
    fun errorMessage(provider: String, code: Int, body: String): String {
        val detail = try {
            val json = JSONObject(body)
            val err = json.opt("error")
            when (err) {
                is JSONObject -> err.optString("message")
                is String -> err
                else -> json.optString("message")
            }
        } catch (_: Exception) {
            ""
        }
        val reason = when (code) {
            401, 403 -> "the key was refused"
            402 -> "the account is out of credit"
            404 -> "the model was not found"
            429 -> "the rate limit or free quota is used up"
            in 500..599 -> "the service is having trouble"
            else -> "the request failed"
        }
        val tail = cleanMessage(detail)
        return "$provider: $reason ($code)" + if (tail.isNotBlank()) ". $tail" else ""
    }

    private fun cleanMessage(raw: String): String =
        raw.replace(Regex("\\s+"), " ").replace(KEY_LIKE, "[key]").trim().take(200)

    /** Providers sometimes repeat part of the key in an error; never show it. */
    private val KEY_LIKE = Regex("\\b(sk|gsk|csk|AIza)[-_A-Za-z0-9]{8,}")

    /** Model ids from a "/models" reply, shortest path form ("models/x" becomes "x"). */
    fun parseModels(body: String): List<String> = try {
        val data = JSONObject(body).optJSONArray("data") ?: JSONArray()
        (0 until data.length())
            .mapNotNull { data.optJSONObject(it)?.optString("id")?.removePrefix("models/")?.takeIf { id -> id.isNotBlank() } }
            .distinct()
            .sorted()
    } catch (_: Exception) {
        emptyList()
    }
}

/**
 * Sends a chat to a cloud provider. TLS only (every base URL is https and the app's
 * network config refuses cleartext), through the route chosen in Network privacy
 * (direct, Tor or proxy). Prompts, replies and keys are never logged.
 */
object CloudLlm {
    private val JSON = "application/json; charset=utf-8".toMediaType()

    private fun client(readSeconds: Long) = NetworkPrivacy.client {
        connectTimeout(20, TimeUnit.SECONDS)
        readTimeout(readSeconds, TimeUnit.SECONDS)
        // The key is only ever sent to the provider's own host.
        followRedirects(false)
        followSslRedirects(false)
    }

    private fun Request.Builder.auth(target: CloudTarget) = apply {
        header("Authorization", "Bearer ${target.apiKey}")
    }

    /** Streams the reply piece by piece. Cancelling the collector closes the connection. */
    fun chat(
        target: CloudTarget,
        system: String,
        history: List<Pair<String, String>>,
        prompt: String,
        temperature: Float,
        topP: Float,
        maxTokens: Int
    ): Flow<String> = callbackFlow {
        require(target.provider.baseUrl.startsWith("https://"))
        val body = CloudProtocol.requestBody(target.model, system, history, prompt, temperature, topP, maxTokens)
        val request = Request.Builder()
            .url(target.provider.baseUrl + "/chat/completions")
            .auth(target)
            .header("Accept", "text/event-stream")
            .post(body.toRequestBody(JSON))
            .build()
        val call = client(readSeconds = 90).newCall(request)
        launch(Dispatchers.IO) {
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        val text = runCatching { response.peekBody(8_192).string() }.getOrDefault("")
                        throw IOException(CloudProtocol.errorMessage(target.provider.name, response.code, text))
                    }
                    val source = response.body?.source() ?: throw IOException("${target.provider.name}: empty reply")
                    while (true) {
                        val line = source.readUtf8Line() ?: break
                        when (val event = CloudProtocol.parseLine(line)) {
                            is CloudProtocol.Event.Text -> send(event.text)
                            is CloudProtocol.Event.Failure -> throw IOException("${target.provider.name}: ${event.message}")
                            CloudProtocol.Event.Done -> break
                            null -> Unit
                        }
                    }
                }
                close()
            } catch (e: Exception) {
                close(if (e is IOException && call.isCanceled()) null else friendly(target, e))
            }
        }
        awaitClose { call.cancel() }
    }.buffer(64)

    private fun friendly(target: CloudTarget, e: Exception): Exception = when (e) {
        is java.net.UnknownHostException, is java.net.ConnectException, is java.net.SocketTimeoutException ->
            IOException("Could not reach ${target.provider.name}. Check the connection" +
                if (NetworkPrivacy.route.mode != NetworkPrivacy.OFF) " and that your Tor or proxy route is up." else ".")
        else -> e
    }

    /** The models this key can use, for the picker in Settings. */
    suspend fun listModels(target: CloudTarget): List<String> = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(target.provider.baseUrl + "/models").auth(target).get().build()
        try {
            client(readSeconds = 30).newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) throw IOException(CloudProtocol.errorMessage(target.provider.name, response.code, text.take(8_192)))
                CloudProtocol.parseModels(text)
            }
        } catch (e: IOException) {
            throw friendly(target, e)
        }
    }
}
