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
