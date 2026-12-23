/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

/**
 * `*emphasis*` and `**strong**` as `marked` 18.2.1 finds them (`Tokenizer.emStrong`): which run of `*` or `_` can open and
 * which can close depends on the letters, spaces and punctuation beside it, and a run is paired by its length, so
 * `***both***` is one inside the other and `**„x“**y` stays text.
 */
internal object MarkdownEmphasis {
    /** What's between [from] and [to] goes in a [tag] (`strong`, `em` or `del`), and its marks end at [end]. */
    class Span(val from: Int, val to: Int, val end: Int, val tag: String)

    /** JavaScript's `\s`, inside a character class. */
    private const val WS = """\s\u00A0\u1680\u2000-\u200A\u2028\u2029\u202F\u205F\u3000\uFEFF"""

    /** Punctuation and symbols, as `marked`'s GFM rules take them beside a `*`: not a `~`. */
    private const val P = """(?!~)[\p{P}\p{S}]"""

    /** `emStrongLDelim`: the opening run, and what follows it (a mark in groups 1 and 3, anything else in 2 and 4). */
    private val OPENS = Regex("""^(?:\*+(?:((?!\*)$P)|([^$WS*]))?|_+(?:((?!_)$P)|([^${WS}_]))?)""")

    /** `emStrongRDelimAst` and `emStrongRDelimUnd`: runs that close (1, 2), open (3, 4) or do either (5, 6). */
    private val STARS = Regex(
        """^[^_*]*?__[^_*]*?\*[^_*]*?(?=__)|[^*]+(?=[^*])|(?!\*)$P(\*+)(?=[$WS]|$)|(?:[^$WS\p{P}\p{S}]|~)(\*+)(?!\*)(?=(?!~)[$WS\p{P}\p{S}]|$)|""" +
            """(?!\*)(?!~)[$WS\p{P}\p{S}](\*+)(?=(?:[^$WS\p{P}\p{S}]|~))|[$WS](\*+)(?!\*)(?=$P)|(?!\*)$P(\*+)(?!\*)(?=$P)|""" +
            """(?:[^$WS\p{P}\p{S}]|~)(\*+)(?=(?:[^$WS\p{P}\p{S}]|~))""",
    )
    private val UNDERSCORES = Regex(
        """^[^_*]*?\*\*[^_*]*?_[^_*]*?(?=\*\*)|[^_]+(?=[^_])|(?!_)[\p{P}\p{S}](_+)(?=[$WS]|$)|[^$WS\p{P}\p{S}](_+)(?!_)(?=[$WS\p{P}\p{S}]|$)|""" +
            """(?!_)[$WS\p{P}\p{S}](_+)(?=[^$WS\p{P}\p{S}])|[$WS](_+)(?!_)(?=[\p{P}\p{S}])|(?!_)[\p{P}\p{S}](_+)(?!_)(?=[\p{P}\p{S}])""",
    )
    private val BESIDE = Regex("""[$WS\p{P}\p{S}]""")
    private val LETTER_OR_DIGIT = Regex("""[\p{L}\p{N}]""")

    /** `anyPunctuationOutsideCode` and `blockSkip`: escapes, then links, code and tags, whose marks aren't emphasis. */
    private val ESCAPES = Regex("""(`+)(?:[^`]|[^`][\s\S]*?[^`])\1(?!`)|`+|\\([\p{P}\p{S}])""")
    private val SKIPPED = Regex(
        """\[(?:[^\[\]`]|(`+)[^`]+\1(?!`))*?\]\((?:\\[\s\S]|[^\\()]|\((?:\\[\s\S]|[^\\()])*\))*\)|(?<!`)(`+)[^`]+\2(?!`)|<(?! )[^<>]*?>""",
    )

    /** [text] at its own length, with the marks no emphasis may use covered. [tagEnd]: where a tag or `<url>` at an index ends. */
    fun mask(text: String, tagEnd: (String, Int) -> Int?): String {
        val escaped = ESCAPES.replace(text) { m ->
            val ticks = m.groupValues[1]
            when {
                m.groupValues[2].isNotEmpty() -> "+".repeat(m.value.length)
                ticks.isNotEmpty() -> ticks + m.value.substring(ticks.length, m.value.length - ticks.length).replace('`', '+') + ticks
                else -> m.value
            }
        }
        val out = StringBuilder()
        var done = 0
        var at = 0
        while (at <= escaped.length) {
            val m = SKIPPED.find(escaped, at) ?: break
            var end = m.range.last + 1
            if (escaped[m.range.first] == '<') {
                end = tagEnd(escaped, m.range.first) ?: run { at = m.range.first + 1; -1 }
                if (end < 0) continue
            }
            out.append(escaped, done, m.range.first).append('[').append("a".repeat(end - m.range.first - 2)).append(']')
            done = end
            at = end
        }
        return out.append(escaped, done, escaped.length).toString()
    }

    /** The last run of [mark] in [masked] with no space before it: nothing closes after it. */
    private fun lastCloser(masked: String, mark: Char): Int {
        var last = -1
        var i = 0
        while (i < masked.length) {
            val c = masked[i]
            var end = i + 1
            if (c == '*' || c == '_' || c == '~') {
                while (end < masked.length && masked[end] == c) end++
                if (c == mark && i > 0 && masked[i - 1] !in " \t\n\r\u000C") last = i
            }
            i = end
        }
        return last
    }

    private fun beside(s: String) = s == "*" || s == "_" || BESIDE.matches(s)

    /**
     * The emphasis that opens at [at] in [text], or null. [masked] is [text]'s [mask]; [previous] the character before it,
     * empty at the start and after anything but text (a link, code, other emphasis).
     */
    fun at(text: String, masked: String, at: Int, previous: String): Span? {
        val rest = text.substring(at)
        val open = OPENS.find(rest) ?: return null
        val (starMark, starOther, lineMark, lineOther) = open.destructured
        if (starMark.isEmpty() && starOther.isEmpty() && lineMark.isEmpty() && lineOther.isEmpty()) return null
        val mark = rest[0]
        var runStart = at
        while (runStart > 0 && masked[runStart - 1] == mark) runStart--
        val before = if (runStart == 0) "" else masked.substring(masked.offsetByCodePoints(runStart, -1), runStart)
        val afterMark = beside(before)
        val prior = if (runStart < at) before else previous
        if (lineOther.isNotEmpty() && LETTER_OR_DIGIT.containsMatchIn(prior)) return null
        val nextIsMark = starMark.isNotEmpty() || lineMark.isNotEmpty()
        if (nextIsMark && prior.isNotEmpty() && !(if (runStart < at) afterMark else beside(prior))) return null

        var length = 0
        while (length < rest.length && rest[length] == mark) length++
        val limit = lastCloser(masked, mark) - (at + length)
        if (limit < 0) return null
        // CommonMark's "multiple of 3": a run that could both open and close pairs only with a length that fits.
        val whole = at - runStart + length
        val opensAndCloses = before.isNotBlank() && (nextIsMark || mark == '*' && !afterMark)
        val sameBefore = previous == mark.toString()
        val tail = masked.substring(at + length)
        var unclosed = length
        var skipped = 0
        for (m in (if (mark == '*') STARS else UNDERSCORES).findAll(tail)) {
            if (m.range.first > limit) break
            val g = m.groupValues
            val run = (1 until g.size).firstOrNull { g[it].isNotEmpty() } ?: continue
            var n = g[run].length
            if (run == 3 || run == 4) { unclosed += n; continue }
            if ((run >= 5 || opensAndCloses) && whole % 3 != 0 && (whole + n) % 3 == 0) {
                if (sameBefore && run >= 5) break
                skipped += n
                continue
            }
            unclosed -= n
            if (unclosed > 0) continue
            n = minOf(n, n + unclosed + skipped)
            val end = at + length + m.range.first + Character.charCount(m.value.codePointAt(0)) + n
            val width = if (minOf(length, n) % 2 == 0) 2 else 1
            return Span(at + width, end - width, end, if (width == 2) "strong" else "em")
        }
        return null
    }

    /** `~~struck~~` or `~struck~` at [at] in [text], or null. */
    fun struck(text: String, at: Int): Span? {
        var width = 0
        while (at + width < text.length && text[at + width] == '~') width++
        val after = text.getOrNull(at + width)
        if (width > 2 || text.getOrNull(at - 1) == '~' || after == null || after.isWhitespace()) return null
        var from = at + width
        while (true) {
            val close = text.indexOf("~".repeat(width), from).takeIf { it >= 0 } ?: return null
            val longer = text.getOrNull(close + width) == '~'
            if (!text[close - 1].isWhitespace() && !(longer && width == 1)) return Span(at + width, close, close + width, "del")
            from = close + (if (longer) 2 else 1)
        }
    }
}
