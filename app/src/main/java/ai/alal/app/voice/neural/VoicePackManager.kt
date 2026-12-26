package ai.alal.app.voice.neural

import ai.alal.app.inference.DownloadProgress
import ai.alal.app.inference.ModelDownloader
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

/**
 * Downloads, verifies, extracts and deletes voice packs in app-private storage. Downloading uses the
 * app's existing [ModelDownloader] (and thus NetworkPrivacy's client: Tor/proxy, HTTPS-only).
 */
class VoicePackManager(context: Context) {
    private val root = File(context.applicationContext.filesDir, "voice-packs")
    private val downloader = ModelDownloader()

    fun packDir(pack: VoicePack): File = File(root, pack.id)

    fun isInstalled(pack: VoicePack): Boolean = File(packDir(pack), COMPLETE_MARKER).isFile

    fun installed(): List<VoicePack> = VoicePacks.all.filter { isInstalled(it) }

    /** Installs the high quality Darija voice from a folder on this phone. */
    fun installNeuTts(context: Context, folder: android.net.Uri): Flow<DownloadProgress> =
        NeuTtsPack.installFrom(context.applicationContext, folder, packDir(NeuTtsPack.pack))

    fun delete(pack: VoicePack) {
        packDir(pack).deleteRecursively()
        if (pack.archiveName.isNotEmpty()) File(root, pack.archiveName).delete()
    }

    /** Download (0..0.8), verify, extract (..1.0). Cancel by cancelling the collector. */
    fun install(pack: VoicePack): Flow<DownloadProgress> =
        if (pack.files.isNotEmpty()) installFiles(pack) else installArchive(pack)

    /** A Piper voice published as plain files: each is checked, then the pack is put together here. */
    private fun installFiles(pack: VoicePack): Flow<DownloadProgress> = flow {
        if (!pack.downloadable) throw IOException("Voice pack has no pinned checksum; refusing to install")
        root.mkdirs()
        val tmp = File(root, pack.id + ".tmp")
        try {
            tmp.deleteRecursively()
            tmp.mkdirs()
            val total = pack.files.sumOf { it.sizeBytes }.coerceAtLeast(1L).toFloat()
            var before = 0L
            for (file in pack.files) {
                val share = file.sizeBytes / total
                val start = before / total
                downloader.downloadModel(tmp, file.baseUrl, file.remoteName).collect {
                    emit(DownloadProgress((start + it.progress * share) * 0.8f, it.status))
                }
                val downloaded = File(tmp, file.remoteName)
                if (!Sha256Verify.matches(downloaded, file.sha256)) throw IOException("Checksum mismatch; download discarded")
                if (file.remoteName != file.name && !downloaded.renameTo(File(tmp, file.name))) {
                    throw IOException("Could not install voice pack")
                }
                before += file.sizeBytes
            }
            emit(DownloadProgress(0.85f, "Preparing…"))
            PiperVoiceAssembler.assemble(tmp)
            val target = packDir(pack)
            target.deleteRecursively()
            if (!tmp.renameTo(target)) throw IOException("Could not install voice pack")
            File(target, COMPLETE_MARKER).writeText("ok")
            emit(DownloadProgress(1f, "Installed"))
        } finally {
            tmp.deleteRecursively()
        }
    }.flowOn(Dispatchers.IO)

    private fun installArchive(pack: VoicePack): Flow<DownloadProgress> = flow {
        if (pack.sha256.isBlank()) throw IOException("Voice pack has no pinned checksum; refusing to install")
        root.mkdirs()
        val archive = File(root, pack.archiveName)
        val tmp = File(root, pack.id + ".tmp")
        try {
            downloader.downloadModel(root, pack.baseUrl, pack.archiveName).collect {
                emit(DownloadProgress(it.progress * 0.8f, it.status))
            }
            emit(DownloadProgress(0.8f, "Verifying…"))
            if (!Sha256Verify.matches(archive, pack.sha256)) {
                throw IOException("Checksum mismatch; download discarded")
            }
            emit(DownloadProgress(0.85f, "Extracting…"))
            tmp.deleteRecursively()
            extractTarBz2(archive, tmp)
            // Files published apart from the archive: each has its own pinned checksum.
            for (extra in pack.extraFiles) {
                emit(DownloadProgress(0.9f, "Downloading ${extra.fileName}…"))
                val file = File(root, extra.fileName)
                try {
                    downloader.downloadModel(root, extra.baseUrl, extra.fileName).collect { }
                    if (!Sha256Verify.matches(file, extra.sha256)) throw IOException("Checksum mismatch; download discarded")
                    if (!file.renameTo(File(tmp, extra.fileName))) throw IOException("Could not install voice pack")
                } finally {
                    file.delete()
                }
            }
            val target = packDir(pack)
            target.deleteRecursively()
            if (!tmp.renameTo(target)) throw IOException("Could not install voice pack")
            File(target, COMPLETE_MARKER).writeText("ok")
            emit(DownloadProgress(1f, "Installed"))
        } finally {
            archive.delete()
            tmp.deleteRecursively()
        }
    }.flowOn(Dispatchers.IO)

    companion object {
        const val COMPLETE_MARKER = ".complete"

        /** Extracts into [dest], stripping the archive's single top-level folder. Rejects path traversal. */
        fun extractTarBz2(archive: File, dest: File) {
            dest.mkdirs()
            val destCanon = dest.canonicalFile
            TarArchiveInputStream(
                BZip2CompressorInputStream(BufferedInputStream(FileInputStream(archive)))
            ).use { tar ->
                while (true) {
                    val entry = tar.nextTarEntry ?: break
                    val rel = entry.name.replace('\\', '/').substringAfter('/', "")
                    if (rel.isEmpty()) continue
                    val out = File(destCanon, rel).canonicalFile
                    if (!out.path.startsWith(destCanon.path + File.separator)) {
                        throw IOException("Unsafe path in archive")
                    }
                    if (entry.isDirectory) {
                        out.mkdirs()
                    } else if (entry.isFile) {
                        out.parentFile?.mkdirs()
                        FileOutputStream(out).use { tar.copyTo(it) }
                    }
                }
            }
        }
    }
}
