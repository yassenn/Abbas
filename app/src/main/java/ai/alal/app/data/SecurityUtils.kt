package ai.alal.app.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import androidx.security.crypto.MasterKeys
import java.util.UUID

object SecurityUtils {
    private const val PREFS_FILE = "alal_secure_prefs"
    private const val DB_PASSPHRASE_KEY = "db_passphrase"

    /**
     * Keystore-backed AES-256-GCM master key shared by all encrypted storage
     * (EncryptedSharedPreferences, EncryptedFile). Hardware-backed where the
     * device supports it.
     */
    fun getMasterKey(context: Context): MasterKey =
        MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()

    @Volatile
    private var cachedPrefs: SharedPreferences? = null

    /**
     * One shared instance per process. Building EncryptedSharedPreferences costs a Keystore
     * round trip plus Tink keyset decryption (tens to hundreds of ms on low-end phones), and
     * this is called from start-up, composition and per-event service callbacks.
     */
    fun getEncryptedPrefs(context: Context): SharedPreferences {
        cachedPrefs?.let { return it }
        return synchronized(this) {
            cachedPrefs ?: run {
                val masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
                EncryptedSharedPreferences.create(
                    PREFS_FILE,
                    masterKeyAlias,
                    context.applicationContext,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                ).also { cachedPrefs = it }
            }
        }
    }

    @Synchronized
    fun getDatabasePassphrase(context: Context): ByteArray {
        val prefs = getEncryptedPrefs(context)
        var passphrase = prefs.getString(DB_PASSPHRASE_KEY, null)
        if (passphrase == null) {
            passphrase = UUID.randomUUID().toString()
            // commit(), not apply(): the key must be on disk before a database is created with
            // it. If the process died between the two, the next start would mint a new key and
            // the existing database would be unreadable.
            check(prefs.edit().putString(DB_PASSPHRASE_KEY, passphrase).commit()) { "Could not store the database key" }
        }
        return passphrase.toByteArray()
    }
}
