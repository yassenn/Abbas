package ai.alal.desktop.online

import ai.alal.app.cloud.CloudProviders
import ai.alal.app.cloud.CloudTarget
import ai.alal.desktop.data.SettingsDao

/**
 * The person's cloud choices, the Android app's CloudSettings over the encrypted database.
 * A stored key is never shown again, only replaced or removed. [enabled] is the switch in Settings.
 */
class CloudAccounts(private val store: SettingsDao, private val enabled: () -> Boolean) {
    private fun read(key: String): String? = store.all()[key]?.takeIf { it.isNotBlank() }

    var providerId: String
        get() = read(KEY_PROVIDER)?.takeIf { CloudProviders.byId(it) != null } ?: CloudProviders.all.first().id
        set(v) = store.put(KEY_PROVIDER, v)

    /** Whether excerpts of documents may be sent along with a cloud chat. */
    var shareDocuments: Boolean
        get() = read(KEY_SHARE_DOCS) == "true"
        set(v) = store.put(KEY_SHARE_DOCS, v.toString())

    fun hasKey(providerId: String): Boolean = read(KEY_KEY + providerId) != null

    fun setKey(providerId: String, key: String) {
        val clean = key.trim()
        if (clean.isEmpty()) store.remove(KEY_KEY + providerId) else store.put(KEY_KEY + providerId, clean)
    }

    fun model(providerId: String): String = read(KEY_MODEL + providerId).orEmpty()

    fun setModel(providerId: String, model: String) = store.put(KEY_MODEL + providerId, model.trim())

    /** The provider, model and key to use, or null while cloud is off or not fully set up. */
    fun target(): CloudTarget? = if (enabled()) targetFor(providerId, requireModel = true) else null

    /** For listing models before one is chosen. */
    fun targetFor(providerId: String, requireModel: Boolean): CloudTarget? {
        val provider = CloudProviders.byId(providerId) ?: return null
        val key = read(KEY_KEY + providerId) ?: return null
        val model = model(providerId)
        if (requireModel && model.isBlank()) return null
        return CloudTarget(provider, model, key)
    }

    /** Removes every stored key and model choice. */
    fun forgetAll() {
        CloudProviders.all.forEach { store.remove(KEY_KEY + it.id); store.remove(KEY_MODEL + it.id) }
        store.remove(KEY_SHARE_DOCS)
    }

    private companion object {
        const val KEY_PROVIDER = "cloud_provider"
        const val KEY_SHARE_DOCS = "cloud_share_documents"
        const val KEY_KEY = "cloud_key_"
        const val KEY_MODEL = "cloud_model_"
    }
}
