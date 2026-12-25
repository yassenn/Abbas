package ai.alal.app

/**
 * The desktop stand-in for the class the Android build generates. Shared code reads its
 * switches from here; only the ones that shared code uses are present.
 */
object BuildConfig {
    /** The Rust core is built for the desktop and bundled with the app. */
    const val RUST_CORE: Boolean = true
}
