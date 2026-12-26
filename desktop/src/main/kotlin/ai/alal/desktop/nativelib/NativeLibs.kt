package ai.alal.desktop.nativelib

import java.io.File

/**
 * Finds the native libraries that ship inside the app (the llama.cpp engine and the Rust
 * core) and loads them from there. Nothing is installed system-wide and nothing is read
 * from the system's library folders.
 */
object NativeLibs {
    private const val LLAMA = "alal-llama"
    private const val CORE = "alal_core"

    /** The folder inside the app that holds the libraries, or null when they are missing. */
    val dir: File? by lazy {
        // Tests pass the build folder; the packaged app and `gradle run` get Compose's resources folder.
        listOfNotNull(
            System.getProperty("alal.native.dir"),
            System.getProperty("compose.application.resources.dir"),
        ).map(::File).firstOrNull { folder ->
            File(folder, System.mapLibraryName(LLAMA)).isFile || File(folder, System.mapLibraryName(CORE)).isFile
        }
    }

    private var llamaLoaded = false
    private var sdLoaded: Boolean? = null

    /** The person's choice in Settings: draw images on the graphics card when this copy can. */
    @Volatile
    var imagesOnGpu = false

    private var sdGpuLoaded: Boolean? = null

    /** Loads the image engine's graphics card build, once. False when this copy has none or the driver is missing. */
    @Synchronized
    fun loadSdGpu(): Boolean {
        sdGpuLoaded?.let { return it }
        val gpu = sdGpuLib()
        val ok = gpu != null && try {
            // The image engine takes the first card the driver lists, which on a laptop is the
            // processor's built-in graphics. It is told which one to use before it is loaded.
            val folder = loadLlama()
            ai.alal.llama.LlamaJni.init(folder.absolutePath)
            val card = if (ai.alal.desktop.chat.Gpu.start() == null) GpuJni.deviceIndex() else -1
            if (card < 0 || !Stderr.env("GGML_VK_VISIBLE_DEVICES", card.toString())) {
                false
            } else {
                System.load(gpu.absolutePath)
                true
            }
        } catch (_: Throwable) {
            false
        }
        sdGpuLoaded = ok
        return ok
    }

    /** The chat engine's graphics backend, when this copy of Alal was built with one. */
    fun gpuBackend(): File? = dir?.resolve("libalal-gpu-vulkan.so")?.takeIf { it.isFile }

    /** The image engine's graphics card build, when this copy of Alal has one. */
    fun sdGpuLib(): File? = dir?.resolve(System.mapLibraryName("alal-sd-vulkan"))?.takeIf { it.isFile }

    /**
     * Loads the image engine from inside the app. The Android JNI class (SdJni) looks for its
     * library on the system's library path, where the app's is not: so it is loaded here by
     * its full path, and SdJni is told that it is there. False when it is missing or does
     * not load on this computer.
     */
    @Synchronized
    fun loadSd(): Boolean {
        sdLoaded?.let { return it }
        val lib = dir?.resolve(System.mapLibraryName("alal-sd"))
        val ok = lib != null && lib.isFile && try {
            System.load(lib.absolutePath)
            val known = ai.alal.imagegen.SdJni::class.java.getDeclaredField("loaded")
            known.isAccessible = true
            known.set(ai.alal.imagegen.SdJni, java.lang.Boolean.TRUE)
            ai.alal.imagegen.SdJni.available()
        } catch (e: Throwable) {
            false
        }
        sdLoaded = ok
        return ok
    }

    /**
     * The launcher jpackage makes puts a library path with an empty first part into the environment,
     * and for every program started from here an empty part means the folder Alal was opened in: a
     * file there with a library's name would run as that program. Call first of all, before
     * anything reads the environment.
     */
    fun cleanSearchPath() {
        val folder = dir ?: return
        val given = try {
            File("/proc/self/environ").readText().split('\u0000').firstOrNull { it.startsWith(PATH_VARIABLE) }.orEmpty().removePrefix(PATH_VARIABLE)
        } catch (_: java.io.IOException) {
            ""
        }
        Stderr.env(PATH_VARIABLE.dropLast(1), searchPath(given, folder))
    }

    /** [given] without the parts that depend on the current folder, then the app's own [folder]. Never empty. */
    internal fun searchPath(given: String, folder: File): String =
        (given.split(':').filter { it.startsWith("/") } + folder.absolutePath).distinct().joinToString(":")

    private const val PATH_VARIABLE = "LD_LIBRARY_PATH="

    /** Points the database driver at its native code inside the app. Without this it unpacks a copy into the shared temp folder and runs that. */
    fun prepareDatabase() {
        val folder = dir ?: return
        if (folder.resolve(System.mapLibraryName("sqlitejdbc")).isFile) System.setProperty("org.sqlite.lib.path", folder.absolutePath)
    }

    /**
     * Tells the shared RustCore class where the bundled Rust library is. Call once at start,
     * before any shared code runs. Without the library, shared code uses its Kotlin versions.
     */
    fun prepareCore() {
        val lib = dir?.resolve(System.mapLibraryName(CORE)) ?: return
        if (lib.isFile && System.getProperty("alal.core.lib").isNullOrEmpty()) {
            System.setProperty("alal.core.lib", lib.absolutePath)
        }
    }

    /** Loads the model engine and returns the folder with its CPU backends. */
    @Synchronized
    fun loadLlama(): File {
        val folder = dir
        val lib = folder?.resolve(System.mapLibraryName(LLAMA))
        if (folder == null || lib == null || !lib.isFile) {
            throw IllegalStateException("The model engine is missing from this copy of Alal. Install Alal again.")
        }
        if (!llamaLoaded) {
            try {
                System.load(lib.absolutePath)
            } catch (e: LinkageError) {
                throw IllegalStateException("The model engine could not start on this computer.", e)
            }
            llamaLoaded = true
        }
        return folder
    }
}
