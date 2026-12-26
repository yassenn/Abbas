package ai.alal.app.voice.neural

import ai.alal.app.data.SecurityUtils
import android.content.Context
import androidx.security.crypto.EncryptedFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A voice the person added. [id] is what settings remember; it is never used again after a delete. */
class CustomVoice(val id: Int, val voice: NeuTtsVoice)

/**
 * The voices people add themselves, one encrypted file each in the app's private storage.
 * Only the phonemes and codec tokens are kept, never the recording.
 */
class CustomVoices(context: Context) {
    private val app = context.applicationContext
    private val dir = File(app.filesDir, "darija-voices")
    private val prefs = app.getSharedPreferences("voice_prefs", Context.MODE_PRIVATE)

    private fun file(id: Int) = File(dir, "$id.voice")

    private fun encrypted(file: File) = EncryptedFile.Builder(
        app, file, SecurityUtils.getMasterKey(app), EncryptedFile.FileEncryptionScheme.AES256_GCM_HKDF_4KB,
    ).build()

    /** All added voices, oldest first. One that cannot be read is left out, not deleted. */
    fun list(): List<CustomVoice> = dir.listFiles().orEmpty()
        .mapNotNull { f -> f.name.removeSuffix(".voice").toIntOrNull()?.takeIf { it >= FIRST_ID && f.name.endsWith(".voice") } }
        .sorted()
        .mapNotNull { id -> load(id)?.let { CustomVoice(id, it) } }

    fun load(id: Int): NeuTtsVoice? {
        if (id == DRAFT_ID) return draft
        if (!file(id).isFile) return null
        return try {
            decode(encrypted(file(id)).openFileInput().use { it.readBytes().toString(Charsets.UTF_8) })
        } catch (_: Exception) {
            null
        }
    }

    fun save(voice: NeuTtsVoice): Int {
        dir.mkdirs()
        val id = prefs.getInt(KEY_NEXT, FIRST_ID)
        prefs.edit().putInt(KEY_NEXT, id + 1).apply()
        val target = file(id)
        target.delete() // EncryptedFile refuses to overwrite
        encrypted(target).openFileOutput().use { it.write(encode(voice).toByteArray(Charsets.UTF_8)) }
        return id
    }

    fun delete(id: Int) {
        file(id).delete()
    }

    companion object {
        /** Built-in voices use 0 and up. */
        const val FIRST_ID = 100

        /** The voice being tried out, before it is saved. Memory only. */
        const val DRAFT_ID = 99
        @Volatile var draft: NeuTtsVoice? = null

        private const val KEY_NEXT = "darija_custom_voice_next"
        const val MAX_NAME = 24

        fun encode(v: NeuTtsVoice): String =
            JSONObject().put("name", v.name).put("tag", v.tag).put("phonemes", v.phonemes).put("codes", JSONArray(v.codes.toList())).toString()

        fun decode(json: String): NeuTtsVoice = NeuTtsVoices.parse("""{"voices":[$json]}""").single()

        fun cleanName(raw: String): String = raw.trim().replace(Regex("\\s+"), " ").take(MAX_NAME)
    }
}
