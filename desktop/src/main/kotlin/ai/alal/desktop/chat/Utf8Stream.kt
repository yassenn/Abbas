package ai.alal.desktop.chat

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

/**
 * Turns the model's raw UTF-8 pieces into text. A character can be split across two
 * pieces; the unfinished bytes wait here for the rest instead of showing as broken text.
 */
class Utf8Stream {
    private val decoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)
    private var carry = ByteArray(0)

    /** The complete characters available after adding [bytes]. May be empty. */
    fun feed(bytes: ByteArray): String {
        val input = ByteBuffer.wrap(if (carry.isEmpty()) bytes else carry + bytes)
        val out = CharBuffer.allocate(input.remaining() + 2)
        decoder.decode(input, out, false)
        carry = ByteArray(input.remaining()).also { input.get(it) }
        out.flip()
        return out.toString()
    }

    /** Whatever is left when the reply ends. */
    fun finish(): String {
        if (carry.isEmpty()) return ""
        val rest = String(carry, Charsets.UTF_8)
        carry = ByteArray(0)
        return rest
    }
}
