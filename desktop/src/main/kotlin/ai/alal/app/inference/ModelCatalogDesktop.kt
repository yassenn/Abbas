package ai.alal.app.inference

import ai.alal.app.data.ModelConfig
import ai.alal.app.data.builtInModels
import ai.alal.app.data.retiredBuiltIn
import ai.alal.app.data.validateCustomModel
import org.json.JSONObject
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Properties

/**
 * The desktop's model catalogue. It takes the place of the Android object of the same
 * name, whose file cannot be compiled here (it downloads updates and uses Android's
 * background work). This one never touches the network: it reads the signed catalogue
 * bundled with the app.
 *
 * Signature scheme, public key and content checks are the Android app's: ECDSA P-256 over
 * the file's bytes, verified with the JDK. The key is not copied into this file; the
 * build reads it from the Android source into `alal-catalog.properties`.
 */
object ModelCatalog {
    private val TIERS = setOf("HIGH", "MID", "LOW")
    private val STRENGTHS = setOf("CHAT", "REASONING", "CODING", "SUMMARIES", "DOCUMENTS", "LANGUAGES", "FAST")
    private val SHA256 = Regex("^[0-9a-f]{64}$")

    @Volatile
    var models: List<ModelConfig> = builtInModels
        private set

    /** Version of the bundled catalogue (YYYYMMDDHH), or 0 when it was not accepted. */
    @Volatile
    var version: Int = 0
        private set

    /** True when [models] is the bundled catalogue and its signature was verified. */
    val verified: Boolean get() = version != 0

    val retired: List<ModelConfig> get() = retiredBuiltIn

    private val publicKey: String by lazy {
        Properties().apply {
            ModelCatalog::class.java.getResourceAsStream("/alal-catalog.properties")?.use { load(it) }
        }.getProperty("publicKey", "")
    }

    /** Reads and verifies the catalogue bundled with the app. Keeps the built-in list when it fails. */
    fun loadBundled(): Boolean {
        val bytes = resource("/catalog/models.json") ?: return false
        val signature = resource("/catalog/models.json.sig")?.toString(Charsets.UTF_8)?.trim() ?: return false
        val (v, list) = parseVerified(bytes, signature) ?: return false
        models = list
        version = v
        return true
    }

    /** Signature + content checks. Null when anything is off. */
    internal fun parseVerified(bytes: ByteArray, sigBase64: String): Pair<Int, List<ModelConfig>>? {
        if (!verify(bytes, sigBase64)) return null
        return runCatching {
            val doc = JSONObject(bytes.toString(Charsets.UTF_8))
            val v = doc.getInt("version")
            val arr = doc.getJSONArray("models")
            val list = (0 until arr.length()).mapNotNull { i -> toModel(arr.getJSONObject(i)) }
            if (list.isEmpty() || list.size != arr.length()) null else v to list
        }.getOrNull()
    }

    private fun toModel(o: JSONObject): ModelConfig? {
        val strengths = o.optJSONArray("strengths")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
        val m = ModelConfig(
            id = o.getString("id"),
            name = o.getString("name").take(60),
            ggufFile = o.getString("ggufFile"),
            baseUrl = o.getString("baseUrl"),
            estimatedRamBytes = o.getLong("estimatedRamBytes"),
            contextSize = o.optInt("contextSize", 4096),
            tier = o.optString("tier").takeIf { it in TIERS },
            note = o.optString("note").take(160).ifBlank { null },
            strengths = strengths.filter { it in STRENGTHS },
            sha256 = o.optString("sha256").lowercase(),
        )
        val sha = m.sha256
        val ok = validateCustomModel(m) == null &&
            m.baseUrl.startsWith("https://huggingface.co/") &&
            sha != null && SHA256.matches(sha) &&
            m.estimatedRamBytes in 100_000_000L..64_000_000_000L &&
            m.contextSize in 1024..32768
        return m.takeIf { ok }
    }

    private fun verify(bytes: ByteArray, sigBase64: String): Boolean = runCatching {
        if (publicKey.isEmpty()) return false
        val decoder = Base64.getMimeDecoder()
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(decoder.decode(publicKey)))
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(key)
            update(bytes)
            verify(decoder.decode(sigBase64))
        }
    }.getOrDefault(false)

    private fun resource(path: String): ByteArray? =
        ModelCatalog::class.java.getResourceAsStream(path)?.use { it.readBytes() }
}
