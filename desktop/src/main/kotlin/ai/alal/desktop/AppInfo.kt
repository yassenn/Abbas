package ai.alal.desktop

import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import java.util.Properties

/** Facts about this build. The version is written once, in desktop/gradle.properties. */
object AppInfo {
    const val NAME = "Alal"

    /** The owl, for the window's title bar and the task bar. */
    val icon: Painter? by lazy {
        AppInfo::class.java.getResourceAsStream("/alal.png")?.use {
            BitmapPainter(org.jetbrains.skia.Image.makeFromEncoded(it.readBytes()).toComposeImageBitmap())
        }
    }

    val version: String by lazy {
        val props = Properties()
        AppInfo::class.java.getResourceAsStream("/alal-desktop.properties")?.use { props.load(it) }
        props.getProperty("version") ?: "unknown"
    }
}
