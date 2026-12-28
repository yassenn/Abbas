package ai.alal.app.core

/**
 * The first [n] UTF-16 units of this text, or one less when the cut would fall inside an emoji or
 * another character made of two units. Half a character is not valid text: it reaches the model as
 * garbage. Same rule as `take_u16` in the Rust core.
 */
fun String.takeWhole(n: Int): String = when {
    length <= n -> this
    n <= 0 -> ""
    this[n - 1].isHighSurrogate() && this[n].isLowSurrogate() -> substring(0, n - 1)
    else -> substring(0, n)
}
