package ai.alal.desktop.ui

import java.awt.FileDialog
import java.awt.Frame
import java.io.File

/**
 * What the app opens outside its own window: the system's file dialog and the browser. The
 * button sweep closes both, so that pressing every button opens neither.
 */
object Outside {
    @Volatile
    var closed = false
}

/**
 * Opens the system's file dialog for a model file. Returns the chosen path, or null when
 * the dialog was closed without a choice.
 */
fun pickModelFile(parent: Frame?): String? {
    if (Outside.closed) return null
    val dialog = FileDialog(parent, "Choose a model file", FileDialog.LOAD)
    dialog.file = "*.gguf"
    dialog.setFilenameFilter { _, name -> name.endsWith(".gguf", ignoreCase = true) }
    dialog.isVisible = true
    val name = dialog.file ?: return null
    return File(dialog.directory, name).absolutePath
}

/** Asks for a skill file (SKILL.md). Null when the dialog is cancelled. */
fun pickSkillFile(parent: Frame?): File? {
    if (Outside.closed) return null
    val dialog = FileDialog(parent, "Choose a skill file", FileDialog.LOAD)
    dialog.setFilenameFilter { _, name -> name.lowercase().endsWith(".md") }
    dialog.isVisible = true
    val name = dialog.file ?: return null
    return File(dialog.directory, name)
}

/** Asks for an image model file. Null when the dialog is cancelled. */
fun pickImageModelFile(parent: Frame?): File? {
    if (Outside.closed) return null
    val dialog = FileDialog(parent, "Choose an image model file", FileDialog.LOAD)
    dialog.setFilenameFilter { _, name -> name.substringAfterLast('.', "").lowercase() in ai.alal.app.mcp.ImageLimits.MODEL_EXTENSIONS }
    dialog.isVisible = true
    val name = dialog.file ?: return null
    return File(dialog.directory, name)
}

/** Asks where to write an exported image. Null when the dialog is cancelled. */
fun pickExportFile(parent: Frame?, suggested: String): File? {
    if (Outside.closed) return null
    val dialog = FileDialog(parent, "Export image", FileDialog.SAVE)
    dialog.file = suggested
    dialog.isVisible = true
    val name = dialog.file ?: return null
    return File(dialog.directory, if (name.endsWith(".png", ignoreCase = true)) name else "$name.png")
}

/** Asks for a voice or speech recognition pack archive. Null when the dialog is cancelled. */
fun pickPackArchive(parent: Frame?): File? {
    if (Outside.closed) return null
    val dialog = FileDialog(parent, "Import a pack archive", FileDialog.LOAD)
    dialog.file = "*.tar.bz2"
    dialog.setFilenameFilter { _, name -> name.endsWith(".tar.bz2", ignoreCase = true) }
    dialog.isVisible = true
    val name = dialog.file ?: return null
    return File(dialog.directory, name)
}

/** Asks for a folder that holds a voice or speech recognition pack. Null when cancelled. */
fun pickPackFolder(parent: Frame?): File? {
    if (Outside.closed) return null
    val chooser = javax.swing.JFileChooser()
    chooser.dialogTitle = "Import a pack folder"
    chooser.fileSelectionMode = javax.swing.JFileChooser.DIRECTORIES_ONLY
    return if (chooser.showOpenDialog(parent) == javax.swing.JFileChooser.APPROVE_OPTION) chooser.selectedFile else null
}

/** Asks for the files to add to the documents. Empty when the dialog is cancelled. */
fun pickDocumentFiles(parent: Frame?): List<java.io.File> {
    if (Outside.closed) return emptyList()
    val dialog = FileDialog(parent, "Add documents", FileDialog.LOAD)
    dialog.isMultipleMode = true
    dialog.setFilenameFilter { _, name -> name.substringAfterLast('.', "").lowercase() in ai.alal.desktop.docs.DocumentText.EXTENSIONS }
    dialog.isVisible = true
    return dialog.files?.toList().orEmpty()
}
