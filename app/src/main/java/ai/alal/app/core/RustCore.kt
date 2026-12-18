package ai.alal.app.core

import ai.alal.app.BuildConfig

/**
 * Switch between the Rust core and the original Kotlin implementations.
 *
 * The Kotlin code stays as the fallback: it runs when the build has the core turned off
 * (`-PrustCore=false`), when the library is missing or the wrong version, when [setEnabled]
 * turned it off, and after any native failure (which turns the Rust path off for the rest of
 * the process). Nothing here logs.
 */
object RustCore {
    const val ABI_VERSION = 1

    /** The library is loaded and its ABI matches. */
    val available: Boolean = BuildConfig.RUST_CORE && load()

    @Volatile
    var enabled: Boolean = available
        private set

    /** Number of native failures that forced a fallback (0 in a healthy process). */
    @Volatile
    var failures: Int = 0
        private set

    fun setEnabled(on: Boolean) {
        enabled = on && available
    }

    private fun load(): Boolean = try {
        // JVM unit tests pass the host build's path; on a device the library is in the APK.
        val path = System.getProperty("alal.core.lib")
        if (path.isNullOrEmpty()) System.loadLibrary("alal_core") else System.load(path)
        NativeCore.abiVersion() == ABI_VERSION
    } catch (_: Throwable) {
        false
    }

    @PublishedApi
    internal fun failed() {
        failures++
        enabled = false
    }

    /**
     * Runs [block] on the Rust core. Returns null when the core is off or failed, in which
     * case the caller runs its Kotlin implementation.
     */
    inline fun <T : Any> call(block: () -> T?): T? {
        if (!enabled) return null
        return try {
            block() ?: run { failed(); null }
        } catch (_: LinkageError) {
            failed(); null
        } catch (_: RuntimeException) {
            failed(); null
        }
    }
}
