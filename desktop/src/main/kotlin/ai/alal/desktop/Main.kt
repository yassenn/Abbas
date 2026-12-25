package ai.alal.desktop

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import ai.alal.desktop.ui.AlalDesktopApp
import java.awt.Dimension

fun main() = application {
    val state = rememberWindowState(size = DpSize(1100.dp, 720.dp))
    Window(onCloseRequest = ::exitApplication, title = AppInfo.NAME, state = state) {
        window.minimumSize = Dimension(720, 480)
        AlalDesktopApp()
    }
}
