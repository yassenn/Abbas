package ai.alal.desktop.models

import ai.alal.app.data.ModelConfig
import ai.alal.app.inference.ModelCatalog
import org.json.JSONArray
import org.json.JSONObject

/** What the desktop knows about one exact model file, besides what the signed list says. */
data class ModelFacts(
    val sizeBytes: Long,
    val licence: String,
    /** What to choose it for. */
    val purpose: String = "",
    val note: String = "",
    /** Why it is in the list, with a figure, and the page the figure is from. */
    val claim: String = "",
    val claimSource: String = "",
    /** Outdone by a newer or smaller model: no longer offered, still used by those who have it. */
    val legacy: Boolean = false,
)

/**
 * The chat models the desktop offers: the signed list, plus a list compiled into this app
 * (`models/desktop-models.json`). The signed list, its key and its signature are not touched:
 * an entry of the signed list always wins, and the added ones pass the same content checks.
 */
object ChatModels {
    const val RECOMMENDED = "Qwen3.5-4B-Q4_K_M"

    /** The compiled list as it is in the app, for the checks. */
    internal val document: JSONObject by lazy {
        JSONObject(ChatModels::class.java.getResourceAsStream("/models/desktop-models.json")!!.use { it.readBytes().toString(Charsets.UTF_8) })
    }

    /** The added models. An entry that fails a content check is left out. */
    val extra: List<ModelConfig> by lazy { document.getJSONArray("models").objects().mapNotNull(::toModel) }

    // Tied to the checksum, not the name: a changed file in an updated signed list has no known facts.
    private val facts: Map<String, ModelFacts> by lazy {
        (document.getJSONArray("models").objects() + document.getJSONArray("signed").objects()).associate {
            it.getString("sha256") to ModelFacts(
                it.getLong("sizeBytes"), it.getString("licence"), it.optString("purpose"), it.optString("note"),
                it.optString("claim"), it.optString("claimSource"), it.optBoolean("legacy"),
            )
        }
    }

    fun facts(entry: ModelConfig): ModelFacts? = facts[entry.sha256.orEmpty()]

    /** Every model Alal has a checksum for: what a local file is checked against. */
    val all: List<ModelConfig>
        get() {
            val signed = ModelCatalog.models
            val taken = signed.flatMap { listOf(it.id.lowercase(), it.ggufFile.lowercase()) }.toSet()
            return signed + extra.filter { it.id.lowercase() !in taken && it.ggufFile.lowercase() !in taken }
        }

    /** The models offered: the recommended one first, then from small to large. */
    val offered: List<ModelConfig>
        get() = all.filter { facts(it)?.legacy != true }.sortedWith(compareBy({ it.id != RECOMMENDED }, { facts(it)?.sizeBytes ?: Long.MAX_VALUE }))

    val legacy: List<ModelConfig> get() = all.filter { facts(it)?.legacy == true }

    /** The page of the repository a file comes from. */
    fun page(entry: ModelConfig): String = entry.baseUrl.substringBefore("/resolve/")

    internal fun toModel(o: JSONObject): ModelConfig? = ModelConfig(
        id = o.getString("id"),
        name = o.getString("name"),
        ggufFile = o.getString("file"),
        baseUrl = "https://huggingface.co/${o.getString("repo")}/resolve/${o.getString("revision")}/",
        estimatedRamBytes = o.getLong("ram"),
        contextSize = o.getInt("context"),
        note = o.getString("note"),
        strengths = o.getJSONArray("strengths").let { a -> (0 until a.length()).map(a::getString) },
        sha256 = o.getString("sha256"),
    ).takeIf(ModelCatalog::acceptable)
}

internal fun JSONArray.objects(): List<JSONObject> = (0 until length()).map(::getJSONObject)
