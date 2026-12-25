package ai.alal.desktop

import java.util.Properties

/** Facts about this build. The version is written once, in desktop/gradle.properties. */
object AppInfo {
    const val NAME = "Alal"

    val version: String by lazy {
        val props = Properties()
        AppInfo::class.java.getResourceAsStream("/alal-desktop.properties")?.use { props.load(it) }
        props.getProperty("version") ?: "unknown"
    }
}
