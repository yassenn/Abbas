package ai.alal.app.cloud

import android.content.Context
import ai.alal.app.data.SecurityUtils

/**
 * The user's cloud choices. Everything, keys included, lives in the app's
 * Keystore-backed encrypted preferences and is excluded from backups with them.
 * Cloud is off until the user turns it on.
 */
class CloudSettings(context: Context) {
    private val prefs = SecurityUtils.getEncryptedPrefs(context)

    /** Master switch. While off, nothing in the app can reach a cloud model. */
    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(v) = prefs.edit().putBoolean(KEY_ENABLED, v).apply()

    var providerId: String
        get() = prefs.getString(KEY_PROVIDER, null)?.takeIf { CloudProviders.byId(it) != null } ?: CloudProviders.all.first().id
        set(v) = prefs.edit().putString(KEY_PROVIDER, v).apply()

    /** Whether excerpts of files attached to a chat may be sent along with a cloud chat. */
    var shareDocuments: Boolean
        get() = prefs.getBoolean(KEY_SHARE_DOCS, false)
        set(v) = prefs.edit().putBoolean(KEY_SHARE_DOCS, v).apply()

    fun hasKey(providerId: String): Boolean = !prefs.getString(KEY_KEY + providerId, null).isNullOrBlank()

    fun setKey(providerId: String, key: String) {
        val clean = key.trim()
        prefs.edit().apply { if (clean.isEmpty()) remove(KEY_KEY + providerId) else putString(KEY_KEY + providerId, clean) }.apply()
    }

    fun model(providerId: String): String = prefs.getString(KEY_MODEL + providerId, "") ?: ""

    fun setModel(providerId: String, model: String) =
        prefs.edit().putString(KEY_MODEL + providerId, model.trim()).apply()

    /** The provider, model and key to use, or null while cloud is off or not fully set up. */
    fun target(): CloudTarget? {
        if (!enabled) return null
        return targetFor(providerId, requireModel = true)
    }

    /** For listing models before one is chosen. */
    fun targetFor(providerId: String, requireModel: Boolean): CloudTarget? {
        val provider = CloudProviders.byId(providerId) ?: return null
        val key = prefs.getString(KEY_KEY + providerId, null)?.takeIf { it.isNotBlank() } ?: return null
        val model = model(providerId)
        if (requireModel && model.isBlank()) return null
        return CloudTarget(provider, model, key)
    }

    /** Removes every stored key and switches cloud off. */
    fun forgetAll() {
        prefs.edit().apply {
            CloudProviders.all.forEach { remove(KEY_KEY + it.id); remove(KEY_MODEL + it.id) }
            putBoolean(KEY_ENABLED, false)
            putBoolean(KEY_SHARE_DOCS, false)
        }.apply()
    }

    private companion object {
        const val KEY_ENABLED = "cloud_enabled"
        const val KEY_PROVIDER = "cloud_provider"
        const val KEY_SHARE_DOCS = "cloud_share_documents"
        const val KEY_KEY = "cloud_key_"
        const val KEY_MODEL = "cloud_model_"
    }
}
