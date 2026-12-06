/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

/**
 * Kotlin (and Java) source with its comments blanked out, line breaks kept so lines keep their numbers. It reads strings
 * as the compiler does, so a comment opener (slash-star) or a URL's `//` inside one opens nothing: plain strings with
 * their escapes and `${…}` templates (code again, strings inside them included), raw `"""` strings, char literals and
 * backticked names.
 * Block comments nest, as Kotlin's do. [code] also blanks what strings hold, for a scan of names the code uses
 * (VitroLayerBoundariesTest, VitroGodFileRatchetTest): their quotes and templates' code (`${'$'}{…}` and `${'$'}name`) stay.
 */
internal object KotlinComments {
    private enum class Mode { CODE, STRING, RAW }

    /** A template's code inside a string: the string it returns to, and the braces opened since. */
    private class Template(val back: Mode, var depth: Int = 0)

    fun strip(src: String): String = scan(src, blankStrings = false)

    /** [src] with its comments and the text of its strings blanked: only code is left, at its lines and columns. */
    fun code(src: String): String = scan(src, blankStrings = true)

    private fun scan(src: String, blankStrings: Boolean): String {
        val out = StringBuilder(src.length)
        val templates = ArrayDeque<Template>()
        var mode = Mode.CODE
        var i = 0
        fun blank(to: Int) {
            for (k in i until to) out.append(if (src[k] == '\n') '\n' else ' ')
            i = to
        }
        fun copy(to: Int) {
            out.append(src, i, to)
            i = to
        }
        // A string's own text: kept, or blanked for [code].
        fun text(to: Int) = if (blankStrings) blank(to) else copy(to)
        // The end of a `${'$'}name` template's name: code, kept like a `${'$'}{…}` template's.
        fun identifierEnd(from: Int): Int {
            var j = from
            while (j < src.length && (src[j].isLetterOrDigit() || src[j] == '_')) j++
            return j
        }
        while (i < src.length) {
            val c = src[i]
            when (mode) {
                Mode.CODE -> when {
                    src.startsWith("//", i) -> blank(src.indexOf('\n', i).let { if (it < 0) src.length else it })
                    src.startsWith("/*", i) -> {
                        var open = 0
                        var j = i
                        while (j < src.length) {
                            if (src.startsWith("/*", j)) { open++; j += 2 } else if (src.startsWith("*/", j)) { open--; j += 2; if (open == 0) break } else j++
                        }
                        blank(j.coerceAtMost(src.length))
                    }
                    src.startsWith("\"\"\"", i) -> { copy(i + 3); mode = Mode.RAW }
                    c == '"' -> { copy(i + 1); mode = Mode.STRING }
                    c == '\'' -> {
                        val close = src.indexOf('\'', if (src.getOrNull(i + 1) == '\\') i + 3 else i + 2)
                        copy(if (close < 0) i + 1 else close + 1)
                    }
                    c == '`' -> copy(src.indexOf('`', i + 1).let { if (it < 0) i + 1 else it + 1 })
                    c == '{' && templates.isNotEmpty() -> { templates.last().depth++; copy(i + 1) }
                    c == '}' && templates.isNotEmpty() -> {
                        copy(i + 1)
                        val t = templates.last()
                        if (t.depth == 0) { templates.removeLast(); mode = t.back } else t.depth--
                    }
                    else -> copy(i + 1)
                }
                Mode.STRING -> when {
                    c == '\\' -> text((i + 2).coerceAtMost(src.length))
                    c == '"' || c == '\n' -> { copy(i + 1); mode = Mode.CODE }
                    src.startsWith("${'$'}{", i) -> { copy(i + 2); templates.addLast(Template(Mode.STRING)); mode = Mode.CODE }
                    c == '$' && src.getOrNull(i + 1)?.let { it.isLetter() || it == '_' } == true -> copy(identifierEnd(i + 1))
                    else -> text(i + 1)
                }
                Mode.RAW -> when {
                    src.startsWith("\"\"\"", i) -> {
                        var j = i + 3
                        while (j < src.length && src[j] == '"') j++
                        copy(j)
                        mode = Mode.CODE
                    }
                    src.startsWith("${'$'}{", i) -> { copy(i + 2); templates.addLast(Template(Mode.RAW)); mode = Mode.CODE }
                    c == '$' && src.getOrNull(i + 1)?.let { it.isLetter() || it == '_' } == true -> copy(identifierEnd(i + 1))
                    else -> text(i + 1)
                }
            }
        }
        return out.toString()
    }
}
