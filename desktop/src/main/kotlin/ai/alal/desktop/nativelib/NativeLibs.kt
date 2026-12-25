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

    /** Set before the image engine is first used: load its graphics card build, when this copy has one. */
    @Volatile
    var imagesOnGpu = false

    /** True once the image engine in use is the graphics card build. */
    @Volatile
    var sdOnGpu = false
        private set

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
        val cpu = dir?.resolve(System.mapLibraryName("alal-sd"))
        // Only one build of the image engine can be in the process. The graphics card build is
        // tried first when asked for; without a working driver it does not load, and the CPU build is used.
        val gpu = if (imagesOnGpu) sdGpuLib() else null
        val onGpu = gpu != null && try {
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
        sdOnGpu = onGpu
        val lib = if (onGpu) gpu else cpu
        val ok = lib != null && lib.isFile && try {
            if (!onGpu) System.load(lib.absolutePath)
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
