package ai.alal.app.data

/**
 * Whether a model fits a phone's memory. Pure, so it is unit tested directly.
 *
 * Total RAM alone is not the budget: Android and other apps keep a share, and a model that
 * only just "fits" gets paged in and out (under one token per second) or gets the app
 * killed. The reserve is a quarter of the RAM, at least 1 GB.
 */
object ModelFit {
    const val GIB = 1024L * 1024 * 1024
    const val MIN_RESERVE_BYTES = GIB

    /** Largest model (estimated RAM) this device should load; 0 when RAM is unknown or tiny. */
    fun maxModelBytes(totalRamBytes: Long): Long =
        (totalRamBytes - maxOf(MIN_RESERVE_BYTES, totalRamBytes / 4)).coerceAtLeast(0)

    /** An unknown RAM size (0 or less) never blocks a model. */
    fun fits(modelRamBytes: Long, totalRamBytes: Long): Boolean =
        totalRamBytes <= 0 || modelRamBytes <= maxModelBytes(totalRamBytes)

    fun gb(bytes: Long): String = String.format(java.util.Locale.US, "%.1f", bytes / GIB.toDouble())

    /** Short reason shown on a greyed-out model. */
    fun reason(modelRamBytes: Long, totalRamBytes: Long): String =
        "Needs about ${gb(modelRamBytes)} GB of RAM; this phone can spare about ${gb(maxModelBytes(totalRamBytes))} GB"
}
