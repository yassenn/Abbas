package ai.alal.desktop

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import ai.alal.app.inference.ModelCatalog
import ai.alal.desktop.chat.LlamaChatEngine
import ai.alal.desktop.data.DataDir
import ai.alal.desktop.data.SecretServiceKeyring
import ai.alal.desktop.data.Vault
import ai.alal.desktop.nativelib.NativeLibs
import ai.alal.desktop.ui.AlalDesktopApp
import ai.alal.desktop.ui.AppModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.swing.Swing
import java.awt.Dimension
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    NativeLibs.cleanSearchPath()
    NativeLibs.prepareDatabase()
    NativeLibs.prepareCore()
    ModelCatalog.loadBundled()
    when (args.firstOrNull()) {
        "--self-test" -> exitProcess(SelfTest.run(args.getOrNull(1)))
        "--self-test-store" -> exitProcess(SelfTest.store(args.getOrNull(1)))
        "--self-test-docs" -> exitProcess(SelfTest.documents(args.getOrNull(1)))
        "--self-test-agent-probe" -> exitProcess(SelfTest.agentProbe(args.getOrNull(1), args.getOrNull(2)?.toIntOrNull() ?: 4))
        "--self-test-agent" -> exitProcess(SelfTest.agent(args.getOrNull(1)))
        "--self-test-images" -> exitProcess(SelfTest.images(args.getOrNull(1), args.getOrNull(2)))
        "--self-test-voice-import" -> exitProcess(SelfTest.voiceImport(args.getOrNull(1)))
        "--self-test-voice" -> exitProcess(SelfTest.voice())
        "--self-test-desktop-agent" -> exitProcess(SelfTest.desktopAgent(args.getOrNull(1), args.getOrNull(2)))
        "--self-test-computer" -> exitProcess(SelfTest.computer(args.getOrNull(1), args.drop(2)))
        "--self-test-list" -> exitProcess(SelfTest.list())
        "--self-test-get" -> exitProcess(SelfTest.get(args.drop(1)))
        "--self-test-dead-proxy" -> exitProcess(SelfTest.deadProxy())
        "--self-test-download" -> exitProcess(SelfTest.download(args.getOrNull(1) == "tor"))
        "--button-sweep" -> exitProcess(ButtonSweep.run(args.getOrNull(1)))
        "--screen-check" -> exitProcess(ScreenCheck.run(args.getOrNull(1)))
    }

    val model = AppModel(
        // ALAL_KEYRING=off: no keyring, a passphrase instead. The build's start check uses it, so that
        // starting the app on a scratch folder never leaves a key in the person's keyring.
        vault = Vault(DataDir.default(), if (System.getenv("ALAL_KEYRING") == "off") ai.alal.desktop.data.NoKeyring else SecretServiceKeyring()),
        engine = LlamaChatEngine(),
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing),
        // `Alal --model <file.gguf>` opens with that model loading.
        startModel = args.indexOf("--model").takeIf { it >= 0 }?.let { args.getOrNull(it + 1) },
    )
    model.start()
    application {
        val state = rememberWindowState(size = DpSize(1180.dp, 760.dp))
        Window(onCloseRequest = ::exitApplication, title = AppInfo.NAME, state = state, icon = AppInfo.icon) {
            window.minimumSize = Dimension(860, 520)
            AlalDesktopApp(model, window)
        }
    }
}
