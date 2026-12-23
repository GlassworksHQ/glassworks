/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

/**
 * `*emphasis*` and `**strong**` as `marked` 18.2.1 finds them (`Tokenizer.emStrong`): which run of `*` or `_` can open and
 * which can close depends on the letters, spaces and punctuation beside it, and a run is paired by its length, so
 * `***both***` is one inside the other and `**„x“**y` stays text.
 *
 * One for each stretch of [text], with what it has read of it kept: a long text with many marks is asked about each.
 * [tagEnd]: where a tag or `<url>` at an index ends.
 */
internal class MarkdownEmphasis(private val text: String, private val tagEnd: (String, Int) -> Int?) {
    /** What's between [from] and [to] goes in a [tag] (`strong`, `em` or `del`), and its marks end at [end]. */
    class Span(val from: Int, val to: Int, val end: Int, val tag: String)

    /** The runs of one mark that open, close or do either: where the character before each is, which it is, its length. */
    private class Runs(val before: IntArray, val kind: IntArray, val length: IntArray, val lastCloser: Int)

    /** [text] at its own length, with the marks no emphasis may use covered. */
    private val masked by lazy(LazyThreadSafetyMode.NONE) { mask() }
    private val stars by lazy(LazyThreadSafetyMode.NONE) { runs('*', STARS) }
    private val lines by lazy(LazyThreadSafetyMode.NONE) { runs('_', UNDERSCORES) }

    /** Where the run of one mark that a search is in starts in [masked] and ends in [text]: each of its marks is asked about. */
    private var runStart = 0
    private var runEnd = 0

    /** No `~` (0) or `~~` (1) closes after here. */
    private val unstruck = intArrayOf(Int.MAX_VALUE, Int.MAX_VALUE)

    private fun mask(): String {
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
        while (at < escaped.length) {
            val end = skipped(escaped, at)
            if (end < 0) { at++; continue }
            out.append(escaped, done, at).append('[').append("a".repeat(end - at - 2)).append(']')
            done = end
            at = end
        }
        return out.append(escaped, done, escaped.length).toString()
    }

    /**
     * `blockSkip`: where the link, code or tag at [at] ends, whose marks aren't emphasis, or -1. By hand: as an expression
     * its nested repeats need a stack as deep as the text is long.
     */
    private fun skipped(s: String, at: Int): Int = when (s[at]) {
        '[' -> linkEnd(s, at)
        '`' -> if (at > 0 && s[at - 1] == '`') -1 else codeEnd(s, at)
        '<' -> {
            val close = s.indexOfAny(ANGLES, at + 1)
            if (close < 0 || s[close] == '<' || s[at + 1] == ' ') -1 else tagEnd(s, at) ?: -1
        }
        else -> -1
    }

    /** Where the code at [at] ends: at the next run of backticks, when it's as long as this one. */
    private fun codeEnd(s: String, at: Int): Int {
        val ticks = runFrom(s, at)
        val close = s.indexOf('`', at + ticks)
        return if (close >= 0 && runFrom(s, close) == ticks) close + ticks else -1
    }

    private fun linkEnd(s: String, open: Int): Int {
        var i = open + 1
        while (i < s.length && s[i] != ']') {
            i = when (s[i]) {
                '[' -> return -1
                '`' -> codeEnd(s, i).also { if (it < 0) return -1 }
                else -> i + 1
            }
        }
        return if (s.getOrNull(i + 1) == '(') parenEnd(s, i + 1, nested = false) else -1
    }

    /** Where the `(` at [open] is closed, with one more level of them inside, or -1. */
    private fun parenEnd(s: String, open: Int, nested: Boolean): Int {
        var i = open + 1
        while (i < s.length) {
            i = when (s[i]) {
                ')' -> return i + 1
                '\\' -> i + 2
                '(' -> if (nested) return -1 else parenEnd(s, i, nested = true).also { if (it < 0) return -1 }
                else -> i + 1
            }
        }
        return -1
    }

    private fun runFrom(s: String, at: Int): Int {
        var end = at + 1
        while (end < s.length && s[end] == s[at]) end++
        return end - at
    }

    private fun runs(mark: Char, closers: Regex): Runs {
        val before = ArrayList<Int>()
        val kind = ArrayList<Int>()
        val length = ArrayList<Int>()
        for (m in closers.findAll(masked)) {
            val g = m.groupValues
            val run = (1 until g.size).firstOrNull { g[it].isNotEmpty() } ?: continue
            before += m.range.first
            kind += run
            length += g[run].length
        }
        // The last run with no space before it: nothing closes after it.
        var last = masked.length - 1
        while (last > 0 && !(masked[last] == mark && masked[last - 1] != mark && masked[last - 1] !in " \t\n\r\u000C")) last--
        return Runs(before.toIntArray(), kind.toIntArray(), length.toIntArray(), if (last > 0) last else -1)
    }

    private fun beside(s: String) = s == "*" || s == "_" || BESIDE.matches(s)

    /**
     * The emphasis that opens at [at], or null. [previous]: the character before it, empty at the start and after
     * anything but text (a link, code, other emphasis).
     */
    fun at(at: Int, previous: String): Span? {
        val open = OPENS.matchAt(text, at) ?: return null
        val (starMark, starOther, lineMark, lineOther) = open.destructured
        if (starMark.isEmpty() && starOther.isEmpty() && lineMark.isEmpty() && lineOther.isEmpty()) return null
        val mark = text[at]
        if (at >= runEnd) {
            runEnd = at + runFrom(text, at)
            runStart = at
            while (runStart > 0 && masked[runStart - 1] == mark) runStart--
        }
        val before = if (runStart == 0) "" else masked.substring(masked.offsetByCodePoints(runStart, -1), runStart)
        val afterMark = beside(before)
        val prior = if (runStart < at) before else previous
        if (lineOther.isNotEmpty() && LETTER_OR_DIGIT.containsMatchIn(prior)) return null
        val nextIsMark = starMark.isNotEmpty() || lineMark.isNotEmpty()
        if (nextIsMark && prior.isNotEmpty() && !(if (runStart < at) afterMark else beside(prior))) return null

        val length = runEnd - at
        val runs = if (mark == '*') stars else lines
        if (runs.lastCloser < runEnd) return null
        // CommonMark's "multiple of 3": a run that could both open and close pairs only with a length that fits.
        val whole = runEnd - runStart
        val opensAndCloses = before.isNotBlank() && (nextIsMark || mark == '*' && !afterMark)
        val sameBefore = previous == mark.toString()
        val from = (if (mark == '*') STAR_IN_LINES else LINE_IN_STARS).matchAt(masked, runEnd)?.let { it.range.last + 1 } ?: runEnd
        var i = runs.before.binarySearch(from).let { if (it < 0) -it - 1 else it }
        var unclosed = length
        var skipped = 0
        while (i < runs.before.size && runs.before[i] <= runs.lastCloser) {
            val run = runs.kind[i]
            var n = runs.length[i]
            val start = runs.before[i++]
            if (run == 3 || run == 4) { unclosed += n; continue }
            if ((run >= 5 || opensAndCloses) && whole % 3 != 0 && (whole + n) % 3 == 0) {
                if (sameBefore && run >= 5) break
                skipped += n
                continue
            }
            unclosed -= n
            if (unclosed > 0) continue
            n = minOf(n, n + unclosed + skipped)
            val end = start + Character.charCount(masked.codePointAt(start)) + n
            val width = if (minOf(length, n) % 2 == 0) 2 else 1
            return Span(at + width, end - width, end, if (width == 2) "strong" else "em")
        }
        return null
    }

    /** `~~struck~~` or `~struck~` at [at], or null. */
    fun struck(at: Int): Span? {
        var width = 0
        while (at + width < text.length && text[at + width] == '~') width++
        val after = text.getOrNull(at + width)
        if (width > 2 || text.getOrNull(at - 1) == '~' || after == null || after.isWhitespace()) return null
        if (at >= unstruck[width - 1]) return null
        val marks = if (width == 1) "~" else "~~"
        var from = at + width
        while (true) {
            val close = text.indexOf(marks, from)
            if (close < 0) { unstruck[width - 1] = at; return null }
            val longer = text.getOrNull(close + width) == '~'
            if (!text[close - 1].isWhitespace() && !(longer && width == 1)) return Span(at + width, close, close + width, "del")
            from = close + (if (longer) 2 else 1)
        }
    }

    private companion object {
        /** JavaScript's `\s`, inside a character class. */
        const val WS = """\s\u00A0\u1680\u2000-\u200A\u2028\u2029\u202F\u205F\u3000\uFEFF"""

        /** Punctuation and symbols, as `marked`'s GFM rules take them beside a `*`: not a `~`. */
        const val P = """(?!~)[\p{P}\p{S}]"""

        /** `emStrongLDelim`: the opening run, and what follows it (a mark in groups 1 and 3, anything else in 2 and 4). */
        val OPENS = Regex("""(?:\*+(?:((?!\*)$P)|([^$WS*]))?|_+(?:((?!_)$P)|([^${WS}_]))?)""")

        /** `emStrongRDelimAst` and `emStrongRDelimUnd`: runs that close (1, 2), open (3, 4) or do either (5, 6). */
        val STARS = Regex(
            """[^*]+(?=[^*])|(?!\*)$P(\*+)(?=[$WS]|$)|(?:[^$WS\p{P}\p{S}]|~)(\*+)(?!\*)(?=(?!~)[$WS\p{P}\p{S}]|$)|""" +
                """(?!\*)(?!~)[$WS\p{P}\p{S}](\*+)(?=(?:[^$WS\p{P}\p{S}]|~))|[$WS](\*+)(?!\*)(?=$P)|(?!\*)$P(\*+)(?!\*)(?=$P)|""" +
                """(?:[^$WS\p{P}\p{S}]|~)(\*+)(?=(?:[^$WS\p{P}\p{S}]|~))""",
        )
        val UNDERSCORES = Regex(
            """[^_]+(?=[^_])|(?!_)[\p{P}\p{S}](_+)(?=[$WS]|$)|[^$WS\p{P}\p{S}](_+)(?!_)(?=[$WS\p{P}\p{S}]|$)|""" +
                """(?!_)[$WS\p{P}\p{S}](_+)(?=[^$WS\p{P}\p{S}])|[$WS](_+)(?!_)(?=[\p{P}\p{S}])|(?!_)[\p{P}\p{S}](_+)(?!_)(?=[\p{P}\p{S}])""",
        )

        /** Their first alternative, right after the opening run only: a mark of the other kind's pair that isn't a closer. */
        val STAR_IN_LINES = Regex("""[^_*]*?__[^_*]*?\*[^_*]*?(?=__)""")
        val LINE_IN_STARS = Regex("""[^_*]*?\*\*[^_*]*?_[^_*]*?(?=\*\*)""")
        val BESIDE = Regex("""[$WS\p{P}\p{S}]""")
        val LETTER_OR_DIGIT = Regex("""[\p{L}\p{N}]""")

        /** `anyPunctuationOutsideCode`: code, and escapes. */
        val ESCAPES = Regex("""(`+)(?:[^`]|[^`][\s\S]*?[^`])\1(?!`)|`+|\\([\p{P}\p{S}])""")

        val ANGLES = charArrayOf('<', '>')
    }
}
