package ai.alal.desktop.models

import ai.alal.app.data.ModelConfig
import java.io.File
import java.security.MessageDigest

/** What checking a local model file against the model list found. */
sealed interface ImportCheck {
    /** The file is in the list and its checksum matches. */
    data class Verified(val entry: ModelConfig) : ImportCheck

    /** The file has a listed name but different contents: damaged, cut short or changed. */
    data class Mismatch(val entry: ModelConfig) : ImportCheck

    /** The file is not in the list, so there is nothing to check it against. */
    data object NotListed : ImportCheck
}

object ModelFiles {
    /** The list entry a file with this name claims to be, if any. */
    fun entryFor(file: File, catalogue: List<ModelConfig>): ModelConfig? =
        catalogue.firstOrNull { it.ggufFile.equals(file.name, ignoreCase = true) && !it.sha256.isNullOrEmpty() }

    /** Reads the whole file to compare its SHA-256 with the list's; slow for large files. */
    fun check(file: File, catalogue: List<ModelConfig>): ImportCheck {
        val entry = entryFor(file, catalogue) ?: return ImportCheck.NotListed
        return if (sha256(file).equals(entry.sha256, ignoreCase = true)) ImportCheck.Verified(entry) else ImportCheck.Mismatch(entry)
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 20)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

/** How much memory this computer has, to say which models fit. */
object Memory {
    // Left for the system and other programs when judging whether a model fits.
    private const val HEADROOM_BYTES = 2_000_000_000L

    /** Total RAM in bytes from the text of /proc/meminfo, or 0 when it cannot tell. */
    fun totalBytes(meminfo: String): Long =
        Regex("""^MemTotal:\s+(\d+)\s*kB""", RegexOption.MULTILINE).find(meminfo)?.groupValues?.get(1)?.toLongOrNull()?.times(1024) ?: 0L

    /** The memory that can be used right now without swapping, 0 when it is not known. */
    fun availableBytes(meminfo: String): Long =
        Regex("""^MemAvailable:\s+(\d+)\s*kB""", RegexOption.MULTILINE).find(meminfo)?.groupValues?.get(1)?.toLongOrNull()?.times(1024) ?: 0L

    fun availableBytes(): Long = try { availableBytes(File("/proc/meminfo").readText()) } catch (_: Exception) { 0L }

    fun totalBytes(): Long = try { totalBytes(File("/proc/meminfo").readText()) } catch (_: Exception) { 0L }

    /** What a chat model takes while it runs: the file, plus its context and working memory. */
    fun chatNeed(fileBytes: Long): Long = fileBytes + fileBytes / 10 + 600_000_000L

    /** True, false, or null when this computer's memory is unknown. */
    fun fits(model: ModelConfig, totalRam: Long): Boolean? =
        if (totalRam <= 0) null else model.estimatedRamBytes + HEADROOM_BYTES <= totalRam
}

/**
 * Remembers a model file's checksum, so the whole file (several gigabytes) is not read
 * again at every start. The checksum is read again when the file's size or the time it was
 * last changed differ from what was remembered. It is kept in the encrypted settings.
 */
class ModelCheckCache(
    private val read: (String) -> String?,
    private val write: (String, String) -> Unit,
    private val sha256: (File) -> String = ModelFiles::sha256,
) {
    fun check(file: File, catalogue: List<ModelConfig>): ImportCheck {
        val entry = ModelFiles.entryFor(file, catalogue) ?: return ImportCheck.NotListed
        val stamp = "${file.length()}:${file.lastModified()}"
        val key = KEY + file.absolutePath
        val saved = read(key)?.split('|')
        val sum = if (saved != null && saved.size == 2 && saved[0] == stamp) saved[1] else sha256(file).also { write(key, "$stamp|$it") }
        return if (sum.equals(entry.sha256, ignoreCase = true)) ImportCheck.Verified(entry) else ImportCheck.Mismatch(entry)
    }

    private companion object {
        const val KEY = "model_sha256:"
    }
}
