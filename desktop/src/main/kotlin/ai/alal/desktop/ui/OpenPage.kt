package ai.alal.desktop.ui

import java.awt.Desktop
import java.net.URI

/** Opens an https page in the person's browser. Alal itself connects to nothing. False when that is not possible. */
internal fun openInBrowser(url: String): Boolean {
    if (!url.startsWith("https://") || Outside.closed) return false
    return try {
        val page = URI(url)
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) Desktop.getDesktop().browse(page)
        else ProcessBuilder("xdg-open", page.toString()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        true
    } catch (_: Exception) {
        false
    }
}
