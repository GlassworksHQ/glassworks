/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

/**
 * `*emphasis*`, `**strong**` and `~~struck~~` as `marked` 18.2.1 finds them (`Tokenizer.emStrong` and `del`): which run of
 * marks can open and which can close depends on the letters, spaces and punctuation beside it, and a run is paired by its
 * length, so `***both***` is one inside the other and `**„x“**y` stays text.
 *
 * One for each stretch of [text], with what it has read of it kept: a long text with many marks is asked about each. Its
 * expressions are written out here: Android copies the whole text for each match it's asked for at one place.
 * [tagEnd]: where a tag or `<url>` at an index ends.
 */
internal class MarkdownEmphasis(private val text: String, private val tagEnd: (String, Int) -> Int?) {
    /** What's between [from] and [to] goes in a [tag] (`strong`, `em` or `del`), and its marks end at [end]. */
    class Span(val from: Int, val to: Int, val end: Int, val tag: String)

    /** The runs of one mark that open, close or do either: where the character before each is, which of the six groups it is, its length. */
    private class Runs(val before: IntArray, val kind: IntArray, val length: IntArray) {
        /** The first whose character before it is at [from] or later. */
        fun after(from: Int): Int = before.binarySearch(from).let { if (it < 0) -it - 1 else it }
    }

    /** [text] at its own length, with the marks no emphasis may use covered. */
    private val masked by lazy(LazyThreadSafetyMode.NONE) { mask() }
    private val stars by lazy(LazyThreadSafetyMode.NONE) { runs('*') }
    private val lines by lazy(LazyThreadSafetyMode.NONE) { runs('_') }
    private val tildes by lazy(LazyThreadSafetyMode.NONE) { runs('~') }

    /** For each of [MARKS], its last run with no space before it: nothing closes after it (`lastPossibleCloser`). */
    private val lastClosers by lazy(LazyThreadSafetyMode.NONE) {
        val last = IntArray(MARKS.length) { -1 }
        for (i in 1 until masked.length) {
            val mark = MARKS.indexOf(masked[i])
            if (mark >= 0 && masked[i - 1] != masked[i] && masked[i - 1] !in " \t\n\r\u000C") last[mark] = i
        }
        last
    }

    /** The run of one mark last asked about, for its next marks: where that was, its start in [masked] and its end in [text]. */
    private var runAsked = 0
    private var runStart = 0
    private var runEnd = 0

    private fun mask(): String {
        val escaped = escaped()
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

    /** `anyPunctuationOutsideCode`: [text] with its escapes, and the backticks inside code, as `+`. */
    private fun escaped(): String {
        val out = StringBuilder(text)
        var i = 0
        while (i < text.length) {
            if (text[i] == '`') {
                val ticks = runFrom(text, i)
                var close = text.indexOf('`', i + ticks)
                while (close >= 0 && runFrom(text, close) != ticks) close = text.indexOf('`', close + runFrom(text, close))
                if (close >= 0) for (k in i + ticks until close) if (text[k] == '`') out[k] = '+'
                i = (if (close >= 0) close else i) + ticks
            } else if (text[i] == '\\' && kindAt(text, i + 1) == Beside.MARK) {
                val end = i + 1 + Character.charCount(text.codePointAt(i + 1))
                for (k in i until end) out[k] = '+'
                i = end
            } else {
                i++
            }
        }
        return out.toString()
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

    /** `emStrongRDelimAst`, `emStrongRDelimUnd` and `delRDelim`: which of their groups each run of [mark] is, 1 to 6. */
    private fun runs(mark: Char): Runs {
        val before = ArrayList<Int>()
        val kind = ArrayList<Int>()
        val length = ArrayList<Int>()
        var i = masked.indexOf(mark)
        while (i >= 0) {
            val size = runFrom(masked, i)
            // A `~` counts as a letter beside a `*`.
            val left = if (i == 0) null else kindOf(masked.codePointBefore(i), mark == '*')
            val right = kindAt(masked, i + size, mark == '*')
            val group = when (left) {
                null -> 0
                Beside.MARK -> if (right == Beside.SPACE) 1 else if (right == Beside.LETTER) 3 else 5
                // Between letters a `_` neither opens nor closes (`snake_case_name`).
                Beside.LETTER -> if (right != Beside.LETTER) 2 else if (mark == '_') 0 else 6
                Beside.SPACE -> if (right == Beside.LETTER) 3 else if (right == Beside.MARK) 4 else 0
            }
            if (group > 0 && (mark != '~' || size <= 2)) {
                before += masked.offsetByCodePoints(i, -1)
                kind += group
                length += size
            }
            i = masked.indexOf(mark, i + size)
        }
        return Runs(before.toIntArray(), kind.toIntArray(), length.toIntArray())
    }

    /**
     * Where their first alternative ends, right after an opening run at [from], or [from]: in `__a*b__`, a [mark] between
     * two pairs of the [other] one isn't a closer.
     */
    private fun pastPair(from: Int, mark: Char, other: Char): Int {
        val open = masked.nextMark(from)
        if (!masked.startsWith(pairOf(other), open)) return from
        val inside = masked.nextMark(open + 2)
        if (masked.getOrNull(inside) != mark) return from
        val close = masked.nextMark(inside + 1)
        return if (masked.startsWith(pairOf(other), close)) close else from
    }

    private fun pairOf(mark: Char) = if (mark == '*') "**" else "__"

    private fun String.nextMark(from: Int): Int {
        var i = from
        while (i < length && this[i] != '*' && this[i] != '_') i++
        return i
    }

    private fun lastCloser(mark: Char) = lastClosers[MARKS.indexOf(mark)]

    /** How many marks from the one at [at] on are text, because nothing after them can close them; 0 when something may. */
    fun unclosed(at: Int): Int = if (lastCloser(text[at]) <= at) runFrom(text, at) else 0

    private fun beside(s: String) = s.isNotEmpty() && kindAt(s, 0) != Beside.LETTER

    /**
     * The emphasis that opens at [at], or null. [previous]: the character before it, empty at the start and after
     * anything but text (a link, code, other emphasis).
     */
    fun at(at: Int, previous: String): Span? {
        val mark = text[at]
        if (at !in runAsked + 1 until runEnd || masked[at - 1] != mark) {
            runAsked = at
            runEnd = at + runFrom(text, at)
            runStart = at
            while (runStart > 0 && masked[runStart - 1] == mark) runStart--
        }
        // `emStrongLDelim`: what follows the opening run.
        val next = kindAt(text, runEnd, tildeIsLetter = true)
        if (next == Beside.SPACE) return null
        val nextIsMark = next == Beside.MARK
        val before = if (runStart == 0) "" else masked.substring(masked.offsetByCodePoints(runStart, -1), runStart)
        val afterMark = beside(before)
        val prior = if (runStart < at) before else previous
        if (mark == '_' && !nextIsMark && prior.isNotEmpty() && isLetterOrNumber(prior.codePointAt(0))) return null
        if (nextIsMark && prior.isNotEmpty() && !(if (runStart < at) afterMark else beside(prior))) return null

        val length = runEnd - at
        val runs = if (mark == '*') stars else lines
        val lastCloser = lastCloser(mark)
        if (lastCloser < runEnd) return null
        // CommonMark's "multiple of 3": a run that could both open and close pairs only with a length that fits.
        val whole = runEnd - runStart
        val opensAndCloses = before.isNotBlank() && (nextIsMark || mark == '*' && !afterMark)
        val sameBefore = previous == mark.toString()
        var i = runs.after(pastPair(runEnd, mark, if (mark == '*') '_' else '*'))
        var unclosed = length
        var skipped = 0
        while (i < runs.before.size && runs.before[i] <= lastCloser) {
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

    /** `~~struck~~` or `~struck~` at [at], or null: only a run as long as the one that opens closes it. [previous] as in [at]. */
    fun struck(at: Int, previous: String): Span? {
        val width = runFrom(text, at)
        val next = kindAt(text, at + width)
        if (width > 2 || text.getOrNull(at - 1) == '~' || next == Beside.SPACE) return null
        if (next == Beside.MARK && previous.isNotEmpty() && (previous in "*_" || !beside(previous))) return null
        val last = lastCloser('~')
        var i = tildes.after(at + width)
        var unclosed = width
        while (i < tildes.before.size && tildes.before[i] <= last) {
            val run = tildes.kind[i]
            val start = tildes.before[i]
            if (tildes.length[i++] != width) continue
            if (run == 3 || run == 4) { unclosed += width; continue }
            unclosed -= width
            if (unclosed > 0) continue
            val close = start + Character.charCount(masked.codePointAt(start))
            return Span(at + width, close, close + width, "del")
        }
        return null
    }

    /** What stands beside a mark: a space or the end of the text, punctuation or a symbol, or anything else. */
    private enum class Beside { SPACE, MARK, LETTER }

    private fun kindAt(s: String, at: Int, tildeIsLetter: Boolean = false) =
        if (at >= s.length) Beside.SPACE else kindOf(s.codePointAt(at), tildeIsLetter)

    private fun kindOf(c: Int, tildeIsLetter: Boolean): Beside = when {
        c == '~'.code -> if (tildeIsLetter) Beside.LETTER else Beside.MARK
        c < 0x80 -> if (c in 0x09..0x0D || c == 0x20) Beside.SPACE else if (c > 0x20 && c != 0x7F && !isLetterOrNumber(c)) Beside.MARK else Beside.LETTER
        c == 0xA0 || c == 0x1680 || c in 0x2000..0x200A || c == 0x2028 || c == 0x2029 || c == 0x202F || c == 0x205F || c == 0x3000 || c == 0xFEFF -> Beside.SPACE
        Character.getType(c).toByte() in MARK_TYPES -> Beside.MARK
        else -> Beside.LETTER
    }

    /** `[\p{L}\p{N}]`. */
    private fun isLetterOrNumber(c: Int) = Character.isLetterOrDigit(c) || Character.getType(c).toByte().let { it == Character.LETTER_NUMBER || it == Character.OTHER_NUMBER }

    private companion object {
        const val MARKS = "*_~"
        val ANGLES = charArrayOf('<', '>')

        /** `[\p{P}\p{S}]`. */
        val MARK_TYPES = setOf(
            Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION, Character.END_PUNCTUATION,
            Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION, Character.OTHER_PUNCTUATION,
            Character.MATH_SYMBOL, Character.CURRENCY_SYMBOL, Character.MODIFIER_SYMBOL, Character.OTHER_SYMBOL,
        )
    }
}
