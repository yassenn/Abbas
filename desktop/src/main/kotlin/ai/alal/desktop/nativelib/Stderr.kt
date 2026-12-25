package ai.alal.desktop.nativelib

/**
 * Silences what native code prints while [quiet] runs. The speech engine prints its
 * settings when it starts and has no switch for that; nothing an engine prints belongs
 * on the terminal. Used only around such start-up calls, which take a moment.
 */
object Stderr {
    private external fun mute(): Int
    private external fun restore(saved: Int)

    private val loaded: Boolean by lazy {
        val lib = NativeLibs.dir?.resolve(System.mapLibraryName("alal-quiet"))
        lib != null && lib.isFile && try {
            System.load(lib.absolutePath)
            true
        } catch (e: LinkageError) {
            false
        }
    }

    @Synchronized
    fun <T> quiet(block: () -> T): T {
        if (!loaded) return block()
        val saved = mute()
        try {
            return block()
        } finally {
            restore(saved)
        }
    }
}
