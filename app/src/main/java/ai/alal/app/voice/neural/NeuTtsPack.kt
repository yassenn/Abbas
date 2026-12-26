package ai.alal.app.voice.neural

import ai.alal.app.inference.DownloadProgress
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * The optional high quality Darija voice. Its files (about 0.9 GB) are not downloaded by the
 * app: they are copied from a folder on the phone, and each one has to match its checksum.
 */
object NeuTtsPack {
    const val MODEL = "neutts-air-darija-v1.Q4_K_M.gguf"
    const val DECODER = "neucodec-decoder-int8.onnx"
    /** Turns a recording into codec tokens, for voices the person adds. */
    const val ENCODER = "neucodec-encoder-int8.onnx"
    const val VOICES = "neutts-voices.json"
    const val ESPEAK_ZIP = "espeak-ng-data-ar.zip"
    const val ESPEAK_DIR = "espeak-ng-data"

    class Item(val name: String, val sizeBytes: Long, val sha256: String)

    val items = listOf(
        Item(MODEL, 596_268_288L, "98e7a35d509e7efaa36c7c6ea003f284549ca49ae8be91359eb2e079982420bc"),
        Item(DECODER, 312_292_102L, "3ddd9e56396e6029e0e948ac0255c89c803f981f23dcf4c154f50820bd74a6b3"),
        Item(ENCODER, 125_641_338L, "e5943e359f980e0445e301eb6ee33dedfb99785fe810385f8a04c46a766f5e6d"),
        Item(VOICES, 9_932L, "ac4b90630789dedd1f310e475712968e84a097d730db5dae45f5781209187736"),
        Item(ESPEAK_ZIP, 734_263L, "3ae2f501c69707efce9e051fc36f654d94fecefd42b2f100bd093ba9ad896d23"),
    )

    val totalMb: Int = (items.sumOf { it.sizeBytes } / 1_000_000).toInt()

    /** Not in [VoicePacks.all]: it is never downloaded, and never chosen unless switched on. */
    val pack = VoicePack(
        id = "neutts-air-darija-v1-q4",
        displayName = "NeuTTS Darija (high quality)",
        engine = NeuralEngineType.NEUTTS,
        language = "ary-MA",
        approxSizeMb = totalMb,
        url = "",
        sha256 = "",
        sizeBytes = items.sumOf { it.sizeBytes },
        speakers = listOf(
            VoiceSpeaker(0, "F1", "MA F"), VoiceSpeaker(1, "F3", "MA F"),
            VoiceSpeaker(2, "M1", "MA M"), VoiceSpeaker(3, "M2", "MA M"),
            // Added in 2.0.18. New voices go at the end: settings remember the number.
            VoiceSpeaker(4, "F2", "MA F"), VoiceSpeaker(5, "F4", "MA F"), VoiceSpeaker(6, "M3", "MA M"),
        ),
    )

    /** "Woman 1", "Man 2": numbered among their own, in the order of the pack. */
    fun label(s: VoiceSpeaker): String {
        val same = pack.speakers.filter { it.tag == s.tag }
        return (if (s.tag.endsWith("F")) "Woman " else "Man ") + (same.indexOfFirst { it.id == s.id } + 1)
    }

    /** Names from [items] that [present] lacks. */
    fun missing(present: Collection<String>): List<String> = items.map { it.name }.filter { it !in present }

    /** Copies [input] to [out] and returns the SHA-256 of what was copied. */
    suspend fun copyHashed(input: InputStream, out: File, onBytes: suspend (Long) -> Unit): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(1 shl 20)
        out.outputStream().use { sink ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
                sink.write(buffer, 0, n)
                onBytes(n.toLong())
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Unpacks the phoneme data into [dest]. Rejects entries that would land outside it. */
    fun unzip(archive: File, dest: File) {
        dest.mkdirs()
        val root = dest.canonicalFile
        ZipInputStream(archive.inputStream().buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val out = File(root, entry.name).canonicalFile
                if (!out.path.startsWith(root.path + File.separator)) throw IOException("Unsafe path in archive")
                if (entry.isDirectory) out.mkdirs()
                else {
                    out.parentFile?.mkdirs()
                    out.outputStream().use { zip.copyTo(it) }
                }
            }
        }
    }

    /** Copies the files out of [folder] (picked by the person) into [target], checked, all or nothing. */
    fun installFrom(context: Context, folder: Uri, target: File): Flow<DownloadProgress> = flow {
        val resolver = context.contentResolver
        val found = HashMap<String, Uri>()
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder))
        resolver.query(
            children,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) found[c.getString(1)] = DocumentsContract.buildDocumentUriUsingTree(folder, c.getString(0))
        }
        val missing = missing(found.keys)
        if (missing.isNotEmpty()) throw IOException("Not in that folder: ${missing.joinToString(", ")}")
        val parent = target.parentFile ?: throw IOException("No room for the voice")
        parent.mkdirs()
        val total = items.sumOf { it.sizeBytes }
        if (parent.usableSpace < total + SPARE_BYTES) throw IOException("Not enough free space: it needs ${(total + SPARE_BYTES) / 1_000_000} MB")
        val tmp = File(parent, target.name + ".tmp")
        try {
            tmp.deleteRecursively()
            tmp.mkdirs()
            var done = 0L
            var shown = -1
            for (item in items) {
                val input = resolver.openInputStream(found.getValue(item.name)) ?: throw IOException("Could not open ${item.name}")
                val sha = input.use {
                    copyHashed(it, File(tmp, item.name)) { n ->
                        done += n
                        val percent = (done * 100 / total).toInt()
                        if (percent != shown) {
                            shown = percent
                            emit(DownloadProgress((done.toFloat() / total).coerceAtMost(0.99f), "Copying…"))
                        }
                    }
                }
                if (sha != item.sha256) throw IOException("${item.name} is not the expected file (checksum mismatch)")
            }
            val zip = File(tmp, ESPEAK_ZIP)
            unzip(zip, File(tmp, ESPEAK_DIR))
            zip.delete()
            target.deleteRecursively()
            if (!tmp.renameTo(target)) throw IOException("Could not install the voice")
            File(target, VoicePackManager.COMPLETE_MARKER).writeText("ok")
            emit(DownloadProgress(1f, "Installed"))
        } finally {
            tmp.deleteRecursively()
        }
    }.flowOn(Dispatchers.IO)

    private const val SPARE_BYTES = 200_000_000L
}
