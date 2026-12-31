package ai.alal.desktop.computer

import ai.alal.app.mcp.ComputerUsePolicy
import java.io.File

/** A program the desktop's menu lists: what its .desktop file says. */
data class DesktopApp(
    /** The file's name without ".desktop", e.g. org.gnome.Calculator. This is what Alal stores. */
    val id: String,
    val name: String,
    /** The command that starts it, without the menu's placeholders. */
    val exec: List<String>,
    val wmClass: String?,
) {
    /** The program's own name, e.g. gnome-calculator: one way to tell which window is its. */
    val command: String = exec.dropWhile { it == "env" || ('=' in it && !it.startsWith("/")) }.firstOrNull()?.substringAfterLast('/').orEmpty()
}

/** The programs installed on this computer, read from the menu's files. Nothing is started here. */
object DesktopApps {
    private const val MAX_FILE_BYTES = 200_000L

    fun folders(home: File = File(System.getProperty("user.home")), dataDirs: String? = System.getenv("XDG_DATA_DIRS")): List<File> =
        (
            listOf(File(home, ".local/share/applications")) +
                (dataDirs?.takeIf { it.isNotBlank() } ?: "/usr/local/share:/usr/share").split(':').filter { it.startsWith("/") }.map { File(it, "applications") } +
                listOf(File("/var/lib/snapd/desktop/applications"), File("/var/lib/flatpak/exports/share/applications"), File(home, ".local/share/flatpak/exports/share/applications"))
            ).distinct()

    /** Every program of [folders], the first folder that names one winning, sorted by name. */
    fun scan(folders: List<File> = folders()): List<DesktopApp> {
        val found = LinkedHashMap<String, DesktopApp>()
        for (folder in folders) {
            val files = folder.listFiles { f -> f.isFile && f.name.endsWith(".desktop") && f.length() <= MAX_FILE_BYTES } ?: continue
            for (file in files.sortedBy { it.name }) {
                val id = file.name.removeSuffix(".desktop")
                if (id in found) continue
                val app = try {
                    parse(id, file.readText())
                } catch (_: Exception) {
                    null
                }
                if (app != null) found[id] = app
            }
        }
        return found.values.sortedBy { it.name.lowercase() }
    }

    /** Null for what is not a program with a window of its own: hidden entries, terminal programs, links. */
    fun parse(id: String, text: String): DesktopApp? {
        val keys = HashMap<String, String>()
        var inEntry = false
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.startsWith("[")) {
                inEntry = line == "[Desktop Entry]"
                continue
            }
            if (!inEntry || line.startsWith("#")) continue
            val at = line.indexOf('=')
            if (at > 0) keys.putIfAbsent(line.substring(0, at).trim(), line.substring(at + 1).trim())
        }
        if (keys["Type"] != "Application") return null
        if (keys["NoDisplay"] == "true" || keys["Hidden"] == "true" || keys["Terminal"] == "true") return null
        val name = keys["Name"]?.takeIf { it.isNotBlank() } ?: return null
        val exec = words(keys["Exec"] ?: return null).filterNot { it.length == 2 && it[0] == '%' }
        if (exec.isEmpty()) return null
        return DesktopApp(id, name.take(80), exec, keys["StartupWMClass"]?.takeIf { it.isNotBlank() })
    }

    /** Splits a command line the way the menu's file format says: spaces, with double quotes around a part. */
    fun words(command: String): List<String> {
        val out = ArrayList<String>()
        val now = StringBuilder()
        var quoted = false
        var any = false
        var i = 0
        while (i < command.length) {
            val c = command[i]
            when {
                c == '\\' && i + 1 < command.length -> { now.append(command[++i]); any = true }
                c == '"' -> { quoted = !quoted; any = true }
                c.isWhitespace() && !quoted -> { if (any) out.add(now.toString()); now.setLength(0); any = false }
                else -> { now.append(c); any = true }
            }
            i++
        }
        if (any) out.add(now.toString())
        return out
    }

    /**
     * Which program a window belongs to: [names] are the window's class names and the name
     * of the program that owns it. Null when no installed program fits.
     */
    fun owner(apps: List<DesktopApp>, names: List<String>): DesktopApp? {
        val have = names.map { it.lowercase() }.filter { it.isNotBlank() }.toSet()
        if (have.isEmpty()) return null
        return apps.firstOrNull { it.wmClass?.lowercase() in have }
            ?: apps.firstOrNull { it.id.lowercase() in have }
            ?: apps.firstOrNull { it.id.substringAfterLast('.').lowercase() in have }
            ?: apps.firstOrNull { it.command.isNotEmpty() && it.command.lowercase() in have }
    }
}

/**
 * Programs the agent may never operate on a computer, whatever the person ticks: the ones
 * the phone's list names (banks, payments, passwords), and here also terminals (typing
 * into one runs commands), system settings, software installers and disk tools.
 */
object DesktopComputerPolicy {
    private val WORDS = listOf(
        "terminal", "console", "konsole", "xterm", "kitty", "alacritty", "tilix", "ptyxis", "wezterm", "guake", "yakuake", "terminator",
        "settings", "control-center", "controlcenter", "systemsettings", "polkit", "seahorse", "kwallet", "keyring", "bitwarden", "1password",
        "software", "update-manager", "synaptic", "gdebi", "discover", "gparted", "disks", "disk-utility", "dconf", "tweaks", "nm-connection",
        "users", "firewall", "timeshift", "sudo", "pkexec", "grub", "boot-repair", "usb-creator", "authenticator", "otp",
    )

    fun blocked(app: DesktopApp): Boolean = blocked(app.id) || (app.command.isNotEmpty() && blocked(app.command))

    fun blocked(name: String): Boolean {
        val n = name.lowercase()
        return ComputerUsePolicy.blocked(n) || WORDS.any { it in n }
    }
}
