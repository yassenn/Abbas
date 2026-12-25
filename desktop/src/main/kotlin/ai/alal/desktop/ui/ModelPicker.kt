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

/** Asks for the files to add to the documents. Empty when the dialog is cancelled. */
fun pickDocumentFiles(parent: Frame?): List<java.io.File> {
    val dialog = FileDialog(parent, "Add documents", FileDialog.LOAD)
    dialog.isMultipleMode = true
    dialog.setFilenameFilter { _, name -> name.substringAfterLast('.', "").lowercase() in ai.alal.desktop.docs.DocumentText.EXTENSIONS }
    dialog.isVisible = true
    return dialog.files?.toList().orEmpty()
}
