package ai.alal.app.voice.neural

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

/**
 * The desktop's stand-in for the Android app's VoicePackManager, which downloads packs and
 * needs an Android Context. This one only knows the folders and how to unpack an archive:
 * the desktop never downloads a pack. The shared PiperVoiceAssembler calls [extractTarBz2].
 */
class VoicePackManager(private val root: File) {
    fun packDir(pack: VoicePack): File = File(root, pack.id)
    fun isInstalled(pack: VoicePack): Boolean = File(packDir(pack), COMPLETE_MARKER).isFile
    fun installed(): List<VoicePack> = VoicePacks.all.filter { isInstalled(it) }
    fun delete(pack: VoicePack) {
        packDir(pack).deleteRecursively()
    }

    companion object {
        const val COMPLETE_MARKER = ".complete"

        /** More than any voice pack unpacks to: a guard against an archive made to fill the disk. */
        private const val MAX_UNPACKED_BYTES = 4L * 1024 * 1024 * 1024

        /**
         * Unpacks [archive] into [dest] without the archive's top folder, as the Android
         * app does. An entry that would land outside [dest] stops the whole thing.
         */
        fun extractTarBz2(archive: File, dest: File) {
            dest.mkdirs()
            val destCanon = dest.canonicalFile
            var written = 0L
            TarArchiveInputStream(BZip2CompressorInputStream(BufferedInputStream(FileInputStream(archive)))).use { tar ->
                while (true) {
                    val entry = tar.nextEntry ?: break
                    val rel = entry.name.replace('\\', '/').substringAfter('/', "")
                    if (rel.isEmpty()) continue
                    val out = File(destCanon, rel).canonicalFile
                    if (!out.path.startsWith(destCanon.path + File.separator)) throw IOException("Unsafe path in archive")
                    if (entry.isDirectory) {
                        out.mkdirs()
                    } else if (entry.isFile) {
                        out.parentFile?.mkdirs()
                        FileOutputStream(out).use { target ->
                            val buffer = ByteArray(1 shl 16)
                            while (true) {
                                val n = tar.read(buffer)
                                if (n < 0) break
                                written += n
                                if (written > MAX_UNPACKED_BYTES) throw IOException("Archive is too large to be a voice pack")
                                target.write(buffer, 0, n)
                            }
                        }
                    }
                }
            }
        }
    }
}
