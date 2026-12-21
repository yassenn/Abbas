package ai.alal.app.voice.stt

import ai.alal.app.inference.DownloadProgress
import ai.alal.app.inference.ModelDownloader
import ai.alal.app.voice.neural.Sha256Verify
import ai.alal.app.voice.neural.VoicePackManager
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.File
import java.io.IOException

/** A downloadable on-device speech recognition model. */
data class SttPack(
    val id: String,
    val displayName: String,
    val language: String,
    val url: String,
    /** Lowercase hex sha256 of the archive. */
    val sha256: String,
    val sizeBytes: Long,
    /** Space the pack takes once installed (unused files are removed). */
    val installedMb: Int,
    val license: String,
) {
    val archiveName: String get() = url.substringAfterLast('/')
    val baseUrl: String get() = url.substringBeforeLast('/') + "/"
    val downloadMb: Int get() = (sizeBytes / 1_000_000L).toInt()
}

/** The files a streaming transducer needs. */
data class SttPackFiles(val encoder: String, val decoder: String, val joiner: String, val tokens: String) {
    companion object {
        /** Picks the quantised (int8) file where the pack ships both. Null when a file is missing. */
        fun pick(names: List<String>): SttPackFiles? {
            fun best(prefix: String): String? {
                val all = names.filter { it.startsWith(prefix) && it.endsWith(".onnx") }
                return all.firstOrNull { it.endsWith(".int8.onnx") } ?: all.firstOrNull()
            }
            // The decoder is tiny and is kept in full precision, as the pack's own notes recommend.
            val decoder = names.filter { it.startsWith("decoder") && it.endsWith(".onnx") }
                .let { all -> all.firstOrNull { !it.endsWith(".int8.onnx") } ?: all.firstOrNull() }
            return SttPackFiles(
                encoder = best("encoder") ?: return null,
                decoder = decoder ?: return null,
                joiner = best("joiner") ?: return null,
                tokens = names.firstOrNull { it == "tokens.txt" } ?: return null,
            )
        }

        fun discover(dir: File): SttPackFiles? {
            val p = pick(dir.list()?.toList().orEmpty()) ?: return null
            return SttPackFiles(
                File(dir, p.encoder).path, File(dir, p.decoder).path, File(dir, p.joiner).path, File(dir, p.tokens).path,
            )
        }
    }
}

object SttPacks {
    /**
     * Streaming Zipformer (English, 20M parameters), from the sherpa-onnx release page.
     * Apache-2.0 per the pack's README and its model card. Runs faster than real time on
     * two small cores. Output is upper-case without punctuation; see TranscriptText.
     */
    val english = SttPack(
        id = "streaming-zipformer-en-20M",
        displayName = "English speech recognition",
        language = "en",
        url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" +
            "sherpa-onnx-streaming-zipformer-en-20M-2023-02-17-mobile.tar.bz2",
        sha256 = "753a5362538539212442efbfb8dd5748db82e35e7deaec5330f49c56e81e40fd",
        sizeBytes = 107_569_151L,
        installedMb = 36,
        license = "Apache-2.0",
    )

    val default: SttPack get() = english
}

/**
 * Downloads, verifies and installs speech recognition packs in app-private storage, the
 * same way voice packs are: through [ModelDownloader] (the app's network privacy settings)
 * with a pinned checksum.
 */
class SttPackManager(context: Context) {
    private val root = File(context.applicationContext.filesDir, "stt-packs")
    private val downloader = ModelDownloader()

    fun packDir(pack: SttPack): File = File(root, pack.id)

    fun isInstalled(pack: SttPack): Boolean = File(packDir(pack), COMPLETE_MARKER).isFile

    fun delete(pack: SttPack) {
        packDir(pack).deleteRecursively()
        File(root, pack.archiveName).delete()
    }

    /** Download (0..0.8), verify, extract (..1.0). Cancel by cancelling the collector. */
    fun install(pack: SttPack): Flow<DownloadProgress> = flow {
        root.mkdirs()
        val archive = File(root, pack.archiveName)
        val tmp = File(root, pack.id + ".tmp")
        try {
            downloader.downloadModel(root, pack.baseUrl, pack.archiveName).collect {
                emit(DownloadProgress(it.progress * 0.8f, it.status))
            }
            emit(DownloadProgress(0.8f, "Verifying…"))
            if (!Sha256Verify.matches(archive, pack.sha256)) throw IOException("Checksum mismatch; download discarded")
            emit(DownloadProgress(0.85f, "Extracting…"))
            tmp.deleteRecursively()
            VoicePackManager.extractTarBz2(archive, tmp)
            prune(tmp)
            val target = packDir(pack)
            target.deleteRecursively()
            if (!tmp.renameTo(target)) throw IOException("Could not install speech recognition")
            File(target, COMPLETE_MARKER).writeText("ok")
            emit(DownloadProgress(1f, "Installed"))
        } finally {
            archive.delete()
            tmp.deleteRecursively()
        }
    }.flowOn(Dispatchers.IO)

    companion object {
        private const val COMPLETE_MARKER = ".complete"

        /** Keeps the four files the recognizer loads; the full-precision copies and test audio go. */
        fun prune(dir: File) {
            val keep = SttPackFiles.pick(dir.list()?.toList().orEmpty())
                ?: throw IOException("Speech recognition pack is incomplete")
            val names = setOf(keep.encoder, keep.decoder, keep.joiner, keep.tokens)
            dir.listFiles().orEmpty().forEach { if (it.name !in names) it.deleteRecursively() }
        }
    }
}
