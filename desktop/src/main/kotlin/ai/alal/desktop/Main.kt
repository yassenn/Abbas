package ai.alal.desktop

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import ai.alal.desktop.chat.ChatController
import ai.alal.desktop.chat.LlamaChatEngine
import ai.alal.desktop.nativelib.NativeLibs
import ai.alal.desktop.ui.AlalDesktopApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.Dispatchers
import java.awt.Dimension
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    NativeLibs.prepareCore()
    if (args.firstOrNull() == "--self-test") {
        exitProcess(SelfTest.run(args.getOrNull(1)))
    }

    val controller = ChatController(LlamaChatEngine(), CoroutineScope(SupervisorJob() + Dispatchers.Swing))
    // `Alal --model <file.gguf>` opens with that model loading.
    args.indexOf("--model").takeIf { it >= 0 }?.let { args.getOrNull(it + 1) }?.let(controller::loadModel)
    application {
        val state = rememberWindowState(size = DpSize(1100.dp, 720.dp))
        Window(onCloseRequest = ::exitApplication, title = AppInfo.NAME, state = state) {
            window.minimumSize = Dimension(720, 480)
            AlalDesktopApp(controller, window)
        }
    }
}
