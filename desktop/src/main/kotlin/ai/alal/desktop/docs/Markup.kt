package ai.alal.desktop.docs

/**
 * Takes the text out of marked-up files and mail. Each character is looked at a fixed number of
 * times: what is read here was written by strangers, and a search that starts over at every "<"
 * can be made to run for hours by a small file.
 */
object Markup {
    /** [text] with every tag replaced by what [with] says for it (given what is between "<" and ">"). A "<" that is never closed stays. */
    fun replaceTags(text: String, with: (String) -> String): String {
        val out = StringBuilder(text.length)
        var at = 0
        while (true) {
            val open = text.indexOf('<', at)
            val close = if (open < 0) -1 else text.indexOf('>', open + 2)
            if (open < 0 || close < 0) return out.append(text, at, text.length).toString()
            out.append(text, at, open).append(with(text.substring(open + 1, close)))
            at = close + 1
        }
    }

    /** [html] without the elements called [name], contents included. One that is never closed ends the text, as in a browser. */
    fun dropElement(html: String, name: String): String {
        val out = StringBuilder(html.length)
        var at = 0
        while (true) {
            val open = html.indexOf("<$name", at, ignoreCase = true)
            if (open < 0) return out.append(html, at, html.length).toString()
            out.append(html, at, open)
            val close = html.indexOf("</$name", open, ignoreCase = true)
            val end = if (close < 0) -1 else html.indexOf('>', close)
            if (end < 0) return out.toString()
            out.append(' ')
            at = end + 1
        }
    }
}
