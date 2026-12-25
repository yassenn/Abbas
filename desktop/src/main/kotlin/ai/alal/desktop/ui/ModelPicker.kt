package ai.alal.desktop.ui

import java.awt.FileDialog
import java.awt.Frame
import java.io.File

/**
 * Opens the system's file dialog for a model file. Returns the chosen path, or null when
 * the dialog was closed without a choice.
 */
fun pickModelFile(parent: Frame?): String? {
    val dialog = FileDialog(parent, "Choose a model file", FileDialog.LOAD)
    dialog.file = "*.gguf"
    dialog.setFilenameFilter { _, name -> name.endsWith(".gguf", ignoreCase = true) }
    dialog.isVisible = true
    val name = dialog.file ?: return null
    return File(dialog.directory, name).absolutePath
}
