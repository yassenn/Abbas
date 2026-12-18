package ai.alal.app.core

/**
 * JNI declarations for the Rust core (`core-rs`, `libalal_core.so`). Call these only through
 * [RustCore.call], which handles a missing library and failures.
 *
 * Every function is pure: no I/O, no network, no logging, no state between calls. A `null`
 * (or -1) result means the native side failed and the caller must use its Kotlin path.
 * Result layouts are documented in `core-rs/src/jni_api.rs`.
 */
internal object NativeCore {
    /** Must equal [RustCore.ABI_VERSION]. */
    @JvmStatic external fun abiVersion(): Int

    @JvmStatic external fun chunk(text: String, targetWords: Int, overlapWords: Int): Array<String>?
    @JvmStatic external fun terms(text: String): Array<String>?

    /** `[index, score, ...]` */
    @JvmStatic external fun bm25Rank(query: String, texts: Array<String>, titles: Array<String>?, k: Int, relativeFloor: Double): DoubleArray?

    /** `[index, score, rawBm25, ...]` */
    @JvmStatic external fun personalRank(
        query: String, texts: Array<String>, timestamps: LongArray, k: Int, now: Long,
        recencyWeight: Double, halfLifeDays: Double, relativeFloor: Double
    ): DoubleArray?

    @JvmStatic external fun indexText(
        label: String, timestamp: Long, utcOffsetMs: Int, sender: String?, title: String?, app: String?, body: String
    ): String?

    /** `"<inject 0|1>;<hardSkip 0|1>;<score>;<reason>"`; [topBm25] is NaN when not searched. */
    @JvmStatic external fun contextDecide(message: String, mode: Int, knownContact: Boolean, topBm25: Double): String?

    /** Source name, or "" for none. */
    @JvmStatic external fun sourceHint(text: String): String?

    /** First line: kept ids, comma separated. Rest: the body. */
    @JvmStatic external fun contextPack(inventory: String, ids: LongArray, lines: Array<String>, scores: DoubleArray, budget: Int): String?
    @JvmStatic external fun contextWrap(body: String): String?

    /** `"N"`, `"M<reason>"` or `"C<name>\n<arguments json>"`. */
    @JvmStatic external fun toolParse(reply: String): String?
    @JvmStatic external fun toolStrip(reply: String): String?

    /** `[summaryCount, summary..., task, due, task, due, ...]` */
    @JvmStatic external fun digestParse(raw: String): Array<String>?

    /** 1 noise, 0 not noise, -1 failed. */
    @JvmStatic external fun isNoise(body: String): Int
    @JvmStatic external fun todoNormalize(text: String): String?
    @JvmStatic external fun summaryChunk(sections: Array<String>, budget: Int): Array<String>?
    @JvmStatic external fun buildPrompt(draft: String, categories: Array<String>, instructions: Array<String>): String?
}
