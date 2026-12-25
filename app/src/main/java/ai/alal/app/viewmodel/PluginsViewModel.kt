package ai.alal.app.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import ai.alal.app.data.AppDatabase
import ai.alal.app.data.PluginEntity
import ai.alal.app.mcp.McpArgException
import ai.alal.app.mcp.WsException
import ai.alal.app.mcp.WsPath
import ai.alal.app.plugins.PluginFormatException
import ai.alal.app.plugins.PluginPack
import ai.alal.app.plugins.PluginParser
import ai.alal.app.plugins.PluginStore
import ai.alal.app.repository.SafWorkspaceFs
import ai.alal.app.repository.WorkspaceStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

/**
 * Plugins screen state. A plugin is read from a folder or zip inside a folder the user granted,
 * stored as text in the encrypted database, and starts switched off. Nothing in it is executed.
 */
class PluginsViewModel(app: Application) : AndroidViewModel(app) {
    private val dao = AppDatabase.getInstance(app).pluginDao()
    private val workspace = WorkspaceStore.get(app)

    val plugins: StateFlow<List<PluginEntity>> =
        dao.plugins().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()

    /** Workspace paths that look like plugin bundles: a folder holding plugin.md, or a .zip. */
    private val _bundles = MutableStateFlow<List<String>?>(null)
    val bundles: StateFlow<List<String>?> = _bundles.asStateFlow()

    init { run { PluginStore.ensureBuiltIns(dao); PluginStore.active(dao) } }

    private fun run(block: suspend () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: PluginFormatException) {
                _notice.value = "Could not import: " + e.message
            } catch (e: WsException) {
                _notice.value = "Could not read the plugin: " + e.message
            } catch (e: McpArgException) {
                _notice.value = "Could not read the plugin: " + e.message
            } catch (e: Exception) {
                _notice.value = "That did not work. Nothing was changed."
            }
        }
    }

    fun setEnabled(plugin: PluginEntity, on: Boolean) = run { dao.setPluginEnabled(plugin.id, on); PluginStore.active(dao) }

    fun delete(plugin: PluginEntity) = run { dao.deletePlugin(plugin.id); PluginStore.active(dao) }

    fun findBundles() {
        _bundles.value = null
        run {
            workspace.refresh()
            val fs = SafWorkspaceFs(getApplication(), workspace)
            val found = ArrayList<String>()
            val queue = ArrayDeque<WsPath>()
            fs.roots().forEach { r -> WsPath.parse("").childOrNull(r)?.let { queue += it } }
            var visited = 0
            while (queue.isNotEmpty() && visited < 600 && found.size < 20) {
                val dir = queue.removeFirst()
                val entries = try { fs.list(dir) } catch (e: WsException) { continue }
                for (e in entries) {
                    visited++
                    val path = dir.childOrNull(e.name) ?: continue
                    when {
                        e.isDir -> if (!e.name.startsWith(".") && path.depth < 5) queue += path
                        e.name.equals(PluginParser.MANIFEST, ignoreCase = true) -> found += dir.toString()
                        e.name.lowercase().endsWith(".zip") && e.size in 1..PluginParser.MAX_ZIP_BYTES -> found += path.toString()
                    }
                }
            }
            _bundles.value = found
        }
    }

    /** Reads the bundle at a workspace path and stores it, switched off. */
    fun import(path: String) = run {
        workspace.refresh()
        val fs = SafWorkspaceFs(getApplication(), workspace)
        val at = WsPath.parse(path)
        val pack = if (path.lowercase().endsWith(".zip")) readZip(fs, at) else readFolder(fs, at)
        val name = PluginStore.install(dao, pack)
        PluginStore.active(dao)
        _notice.value = "Imported \"$name\". It is off. Check what is in it, then turn it on."
    }

    private suspend fun readZip(fs: SafWorkspaceFs, at: WsPath): PluginPack {
        val size = fs.stat(at)?.size ?: throw PluginFormatException("the file is no longer there.")
        if (size > PluginParser.MAX_ZIP_BYTES) throw PluginFormatException("the zip is too big for a plugin.")
        // The zip is copied into the app's private cache only to be read, and removed straight after.
        val temp = File.createTempFile("plugin", ".zip", getApplication<Application>().cacheDir)
        try {
            fs.copyOut(at, temp) { _, _ -> }
            if (temp.length() > PluginParser.MAX_ZIP_BYTES) throw PluginFormatException("the zip is too big for a plugin.")
            return temp.inputStream().use { PluginParser.parseZip(it) }
        } catch (e: java.util.zip.ZipException) {
            throw PluginFormatException("the zip file could not be read.")
        } finally {
            temp.delete()
        }
    }

    private suspend fun readFolder(fs: SafWorkspaceFs, root: WsPath): PluginPack {
        val files = HashMap<String, String>()
        val ignored = ArrayList<String>()
        var count = 0
        suspend fun walk(dir: WsPath, prefix: String, depth: Int) {
            for (e in fs.list(dir)) {
                val path = dir.childOrNull(e.name) ?: continue
                val rel = prefix + e.name
                if (e.isDir) {
                    if (depth < 2) walk(path, "$rel/", depth + 1) else ignored += "$rel/"
                } else {
                    if (++count > PluginParser.MAX_ENTRIES) throw PluginFormatException("the plugin has too many files (max ${PluginParser.MAX_ENTRIES}).")
                    if (!e.name.lowercase().endsWith(".md")) { ignored += rel; continue }
                    val text = fs.readText(path, PluginParser.MAX_FILE_CHARS * 4)
                    if (text.truncated) throw PluginFormatException("$rel is too long.")
                    files[if (rel.equals(PluginParser.MANIFEST, ignoreCase = true)) PluginParser.MANIFEST else rel] = text.text
                }
            }
        }
        walk(root, "", 0)
        return PluginParser.parse(files, ignored)
    }

    fun clearNotice() { _notice.value = null }
    fun closeBundles() { _bundles.value = emptyList() }
}
