package ai.alal.desktop.net

import ai.alal.desktop.data.DataDir
import ai.alal.desktop.models.ModelFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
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
        // Already here and whole: one file of several, from before a pause.
        if (matches(target, item)) {
            progress(target.length(), target.length())
            return@withContext
        }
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
    /** Set when it failed; the download then waits to be tried again or cancelled. */
    val problem: String? = null,
    val paused: Boolean = false,
)

/** The downloads under way, by id, for the screens. */
class Downloads(
    private val scope: CoroutineScope,
    private val fetch: suspend (Remote, (Long, Long) -> Unit) -> Unit,
) {
    private class Task(val label: String, val items: List<Remote>, val then: suspend () -> Unit, val job: Job)

    private val _state = MutableStateFlow<Map<String, DownloadState>>(emptyMap())
    val state: StateFlow<Map<String, DownloadState>> = _state.asStateFlow()
    private val tasks = HashMap<String, Task>()

    /** What is still ending or being cleaned up after a cancel. A new start waits for it. */
    private val ending = HashMap<String, Job>()

    /** Downloads [items] one after the other, then runs [then] (for example, to start using the file). */
    @Synchronized
    fun start(id: String, label: String, items: List<Remote>, then: suspend () -> Unit = {}) {
        if (tasks[id]?.job?.isActive == true) return
        val before = ending.remove(id)
        _state.update { it + (id to (it[id]?.copy(problem = null, paused = false) ?: DownloadState(label))) }
        lateinit var own: Job
        own = scope.launch(start = CoroutineStart.LAZY) {
            // A job that was paused or cancelled may still report for a moment: it no longer counts.
            fun mine(change: (DownloadState) -> DownloadState?) = update(id, own, change)
            try {
                before?.join()
                val total = if (items.any { it.sizeBytes <= 0 }) 0L else items.sumOf { it.sizeBytes }
                var done = 0L
                for (item in items) {
                    fetch(item) { read, size -> mine { it.copy(read = done + read, total = if (total > 0) total else if (items.size == 1) size else 0L) } }
                    done += item.sizeBytes
                }
                then()
                mine { null }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                mine { it.copy(problem = e.message ?: Downloader.FAILED) }
            } catch (e: Exception) {
                mine { it.copy(problem = Downloader.FAILED) }
            }
        }
        tasks[id] = Task(label, items, then, own)
        own.start()
    }

    /** Stops for now. What has arrived is kept, and [resume] goes on from there. */
    @Synchronized
    fun pause(id: String) {
        val task = tasks[id] ?: return
        if (!task.job.isActive) return
        task.job.cancel()
        ending[id] = task.job
        _state.update { all -> all[id]?.let { all + (id to it.copy(paused = true)) } ?: all }
    }

    /** Goes on after a pause, or tries again after a problem. */
    @Synchronized
    fun resume(id: String) {
        val task = tasks[id] ?: return
        val now = _state.value[id] ?: return
        if (now.paused || now.problem != null) {
            // Its job has ended or is ending; the new one waits for it.
            if (task.job.isActive || !task.job.isCompleted) ending[id] = task.job
            tasks.remove(id)
            start(id, task.label, task.items, task.then)
        }
    }

    /** Gives the download up and deletes the part that has arrived. */
    @Synchronized
    fun cancel(id: String) {
        val task = tasks.remove(id)
        _state.update { it - id }
        if (task == null) return
        task.job.cancel()
        ending[id] = scope.launch(Dispatchers.IO) {
            task.job.join()
            for (item in task.items) File(item.target.absoluteFile.parentFile, item.target.name + Downloader.PART).delete()
        }
    }

    @Synchronized
    private fun update(id: String, own: Job, change: (DownloadState) -> DownloadState?) {
        if (tasks[id]?.job !== own || !own.isActive) return
        _state.update { all ->
            val next = all[id]?.let(change)
            if (next == null) all - id else all + (id to next)
        }
        if (_state.value[id] == null) tasks.remove(id)
    }
}
