package ai.alal.desktop.net

import ai.alal.desktop.data.DataDir
import ai.alal.desktop.models.ModelFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap

/** One file to download: where from, what it must be, and where it goes once it has been checked. */
data class Remote(
    val feature: NetFeature,
    val url: String,
    /** Lowercase hex SHA-256 the finished file must have. A file without one is never downloaded. */
    val sha256: String,
    /** The file's size when it is known beforehand, 0 when it is not. */
    val sizeBytes: Long,
    val target: File,
)

/**
 * Downloads a file through the [gate]. What arrives is kept beside the target as
 * `<name>.part` and only becomes the target after its SHA-256 matched; a file that does not
 * match is deleted. A download that stopped (cancelled, connection lost) keeps its part and
 * continues from there next time. Nothing is logged.
 */
class Downloader(private val gate: NetworkGate, private val space: (File) -> Long = { it.usableSpace }) {
    private enum class Outcome { Done, NothingAfter }

    /** @throws IOException with a message for the person */
    suspend fun fetch(item: Remote, progress: (read: Long, total: Long) -> Unit): Unit = withContext(Dispatchers.IO) {
        if (!SHA256.matches(item.sha256)) throw IOException(NO_CHECKSUM)
        val target = item.target.absoluteFile
        val dir = DataDir.prepare(target.parentFile)
        val part = File(dir, target.name + PART)
        var restarted = false
        while (true) {
            var have = if (part.isFile) part.length() else 0L
            if (item.sizeBytes in 1 until have) {
                part.delete()
                have = 0L
            }
            if (item.sizeBytes > 0 && have == item.sizeBytes) break
            if (item.sizeBytes > 0) needSpace(dir, item.sizeBytes - have)
            val from = have
            val call = gate.client(item.feature).newCall(gate.request(item.url) { if (from > 0) header("Range", "bytes=$from-") })
            val outcome = coroutineScope {
                // Cancelling the download ends the connection at once, not at the next read.
                val watcher = launch { try { awaitCancellation() } finally { call.cancel() } }
                try {
                    receive(call, item, dir, part, from, progress)
                } catch (e: IOException) {
                    ensureActive()
                    throw e
                } finally {
                    watcher.cancel()
                }
            }
            if (outcome == Outcome.Done) break
            // The server has nothing after what is already here: it is the whole file, or it is wrong.
            if (matches(part, item)) break
            part.delete()
            if (restarted) throw IOException(FAILED)
            restarted = true
        }
        ensureActive()
        if (!matches(part, item)) {
            part.delete()
            throw IOException(MISMATCH)
        }
        Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        progress(target.length(), target.length())
    }

    private fun receive(call: Call, item: Remote, dir: File, part: File, have: Long, progress: (Long, Long) -> Unit): Outcome {
        call.execute().use { response ->
            if (response.code == 416 && have > 0) return Outcome.NothingAfter
            if (!response.isSuccessful) throw IOException(httpMessage(response.code))
            val body = response.body ?: throw IOException("The server sent nothing.")
            // A server that ignores the request to continue sends the whole file again.
            val append = response.code == 206 && have > 0
            val start = if (append) have else 0L
            val coming = body.contentLength()
            if (item.sizeBytes > 0 && coming >= 0 && start + coming != item.sizeBytes) throw IOException(WRONG_SIZE)
            if (coming > 0) needSpace(dir, coming)
            val total = when {
                item.sizeBytes > 0 -> item.sizeBytes
                coming >= 0 -> start + coming
                else -> 0L
            }
            var read = start
            var mark = start
            progress(read, total)
            FileOutputStream(part, append).use { out ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(BUFFER_BYTES)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        read += n
                        if (total in 1 until read) throw IOException(WRONG_SIZE)
                        if (read - mark >= PROGRESS_STEP_BYTES) {
                            mark = read
                            progress(read, total)
                        }
                    }
                }
            }
            return Outcome.Done
        }
    }

    private fun matches(part: File, item: Remote): Boolean =
        part.isFile && (item.sizeBytes <= 0 || part.length() == item.sizeBytes) && ModelFiles.sha256(part).equals(item.sha256, ignoreCase = true)

    private fun needSpace(dir: File, bytes: Long) {
        val free = space(dir)
        if (free < bytes + SPACE_MARGIN_BYTES) {
            throw IOException("Not enough free space: this download needs ${megabytes(bytes + SPACE_MARGIN_BYTES)} and ${megabytes(free)} is free.")
        }
    }

    private fun megabytes(bytes: Long) = "%,d MB".format(bytes / 1_000_000)

    private fun httpMessage(code: Int): String = when (code) {
        401, 403 -> "The server refused this download. The file may need an account or a licence accepted on its site."
        404 -> "The file is no longer at its address."
        in 500..599 -> "The server is having trouble. Try again later."
        else -> "The download failed (the server answered $code)."
    }

    companion object {
        const val PART = ".part"
        const val MISMATCH = "The downloaded file does not match its checksum, so it was deleted. Try again."
        const val NO_CHECKSUM = "Alal has no checksum for this file, so it does not download it."
        const val WRONG_SIZE = "The file on the server is not the size Alal expects, so it was not kept."
        const val FAILED = "The download failed."
        /** Kept free on top of the file itself. */
        const val SPACE_MARGIN_BYTES = 300L shl 20
        private const val BUFFER_BYTES = 256 * 1024
        private const val PROGRESS_STEP_BYTES = 1L shl 20
        private val SHA256 = Regex("^[0-9a-fA-F]{64}$")
    }
}

/** A download as the screens show it. */
data class DownloadState(
    val label: String,
    val read: Long = 0L,
    val total: Long = 0L,
    /** Set when it failed; the download is then over and waits to be dismissed. */
    val problem: String? = null,
)

/** The downloads under way, by id, for the screens. */
class Downloads(
    private val scope: CoroutineScope,
    private val fetch: suspend (Remote, (Long, Long) -> Unit) -> Unit,
) {
    private val _state = MutableStateFlow<Map<String, DownloadState>>(emptyMap())
    val state: StateFlow<Map<String, DownloadState>> = _state.asStateFlow()
    private val jobs = ConcurrentHashMap<String, Job>()

    /** Downloads [items] one after the other, then runs [then] (for example, to start using the file). */
    fun start(id: String, label: String, items: List<Remote>, then: suspend () -> Unit = {}) {
        if (jobs[id]?.isActive == true) return
        _state.update { it + (id to DownloadState(label)) }
        jobs[id] = scope.launch {
            try {
                for (item in items) {
                    fetch(item) { read, total -> _state.update { all -> all[id]?.let { all + (id to it.copy(read = read, total = total)) } ?: all } }
                }
                then()
                _state.update { it - id }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                fail(id, e.message ?: Downloader.FAILED)
            } catch (e: Exception) {
                fail(id, Downloader.FAILED)
            }
        }
    }

    /** Stops the download, or dismisses its problem. What has arrived is kept, to continue from later. */
    fun cancel(id: String) {
        jobs.remove(id)?.cancel()
        _state.update { it - id }
    }

    private fun fail(id: String, problem: String) = _state.update { all -> all[id]?.let { all + (id to it.copy(problem = problem)) } ?: all }
}
