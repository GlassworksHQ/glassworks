/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import java.util.Locale

/** A Markdown link reference definition (`[id]: url "title"`). */
internal class LinkDef(val url: String, val title: String?)

/** A resolved inline or reference link/image span. */
internal class MdLink(val labelStart: Int, val labelEnd: Int, val url: String, val title: String?, val end: Int, val fromRef: Boolean = false)

/**
 * Linear-time parsers for CommonMark link reference definitions & reference links/images (#3868) and GFM email
 * autolinks (#3870), matching `marked` 18.2.1's rules without backtracking regexes.
 */
internal object MarkdownLinks {
    /** Per-document scan memory so unclosed multi-line definition titles never rescan quadratically before a blank line. */
    class DefScanState {
        // For each title delimiter (`"`, `'`, `(`), the blank line (or EOF) before which no unescaped closer exists.
        val noTitleCloseBefore = IntArray(3) { -1 }
    }
    private val WS = Regex("""[ \t\n]+""")
    private val ESCAPED_PUNCT = Regex("""\\([!-/:-@\[-`{-~])""")

    /** Unescapes backslash-escaped ASCII punctuation, as `marked` does on destinations and titles. */
    fun unescapePunct(s: String): String = if ('\\' in s) ESCAPED_PUNCT.replace(s, "$1") else s

    /** Normalizes a reference label the way `marked`'s `ae()` does (collapsed spaces + Unicode case-fold). */
    fun normalizeLabel(raw: String): String =
        WS.replace(raw.trim(), " ").lowercase(Locale.ROOT).uppercase(Locale.ROOT).lowercase(Locale.ROOT)

    /**
     * Parses a link reference definition starting at `lines[start]` and stores it in [defs] (first definition wins).
     * Returns the next line index after the definition, or -1 if `lines[start]` does not open a valid definition.
     */
    fun parseDef(lines: List<String>, start: Int, defs: MutableMap<String, LinkDef>, scan: DefScanState = DefScanState()): Int {
        val n = lines.size
        val first = lines[start]
        var col = 0
        while (col < first.length && col < 3 && first[col] == ' ') col++
        if (col >= first.length || first[col] != '[') return -1

        // 1. Label: `[...]:` (1..999 chars, non-blank, no unescaped `[` or `]`, no blank line inside).
        val labelBuf = StringBuilder()
        var row = start
        col++
        var closed = false
        while (row < n) {
            val l = lines[row]
            if (row > start && l.isBlank()) return -1
            while (col < l.length) {
                val c = l[col]
                if (c == '\\' && col + 1 < l.length) {
                    labelBuf.append(c).append(l[col + 1])
                    col += 2
                } else if (c == '[') {
                    return -1
                } else if (c == ']') {
                    col++
                    closed = true
                    break
                } else {
                    labelBuf.append(c)
                    col++
                }
                if (labelBuf.length > 999) return -1
            }
            if (closed) break
            labelBuf.append('\n')
            if (labelBuf.length > 999) return -1
            row++
            col = 0
        }
        if (!closed || labelBuf.isBlank()) return -1
        val defLine = lines[row]
        if (col >= defLine.length || defLine[col] != ':') return -1
        col++

        // 2. Optional spaces/tabs and at most one newline before the destination.
        while (col < defLine.length && (defLine[col] == ' ' || defLine[col] == '\t')) col++
        if (col >= defLine.length) {
            row++
            if (row >= n || lines[row].isBlank()) return -1
            col = 0
            while (col < lines[row].length && (lines[row][col] == ' ' || lines[row][col] == '\t')) col++
        }

        // 3. Destination: `<...>` or non-whitespace with balanced parentheses.
        val destLine = lines[row]
        if (col >= destLine.length) return -1
        val url: String
        if (destLine[col] == '<') {
            val destBuf = StringBuilder()
            col++
            var gt = false
            while (col < destLine.length) {
                val c = destLine[col]
                if (c == '\\' && col + 1 < destLine.length) {
                    destBuf.append(c).append(destLine[col + 1])
                    col += 2
                } else if (c == '<') {
                    return -1
                } else if (c == '>') {
                    col++
                    gt = true
                    break
                } else {
                    destBuf.append(c)
                    col++
                }
            }
            if (!gt) return -1
            url = unescapePunct(destBuf.toString())
        } else {
            val destStart = col
            var parens = 0
            while (col < destLine.length) {
                val c = destLine[col]
                if (c <= ' ' || c == '\u007f') break
                if (c == '\\' && col + 1 < destLine.length) {
                    col += 2
                    continue
                }
                if (c == '(') parens++
                else if (c == ')') {
                    parens--
                    if (parens < 0) return -1
                }
                col++
            }
            if (col == destStart || parens != 0) return -1
            url = unescapePunct(destLine.substring(destStart, col))
        }

        val afterDestCol = col
        while (col < destLine.length && (destLine[col] == ' ' || destLine[col] == '\t')) col++
        val destEndsLine = col >= destLine.length
        val afterDestRow = row + 1

        // 4. Optional title on the same line (after space/tab) or on the next non-blank line.
        var title: String? = null
        var endRow = afterDestRow
        val trySameLine = !destEndsLine && col > afterDestCol
        val tryNextLine = destEndsLine && afterDestRow < n && !lines[afterDestRow].isBlank()
        if (trySameLine || tryNextLine) {
            var tRow = if (trySameLine) row else afterDestRow
            var tCol = if (trySameLine) col else 0
            if (!trySameLine) {
                while (tCol < lines[tRow].length && (lines[tRow][tCol] == ' ' || lines[tRow][tCol] == '\t')) tCol++
            }
            val open = lines[tRow].getOrNull(tCol)
            val delimIdx = when (open) {
                '"' -> 0
                '\'' -> 1
                '(' -> 2
                else -> -1
            }
            val close = when (open) {
                '"' -> '"'
                '\'' -> '\''
                '(' -> ')'
                else -> null
            }
            if (close != null) {
                val startTRow = tRow
                val canScan = startTRow >= scan.noTitleCloseBefore[delimIdx]
                val titleBuf = StringBuilder()
                tCol++
                var tClosed = false
                var ok = canScan
                while (ok && tRow < n) {
                    val tl = lines[tRow]
                    if (tRow > startTRow && tl.isBlank()) { ok = false; break }
                    while (tCol < tl.length) {
                        val c = tl[tCol]
                        if (c == '\\' && tCol + 1 < tl.length) {
                            titleBuf.append(c).append(tl[tCol + 1])
                            tCol += 2
                        } else if (open == '(' && c == '(') {
                            ok = false; break
                        } else if (c == close) {
                            tCol++
                            tClosed = true
                            break
                        } else {
                            titleBuf.append(c)
                            tCol++
                        }
                    }
                    if (!ok || tClosed) break
                    titleBuf.append('\n')
                    tRow++
                    tCol = 0
                }
                // Reached a blank line or EOF with no closer: no later definition before `tRow` can close either.
                if (canScan && !tClosed && (tRow >= n || (tRow > startTRow && lines[tRow].isBlank()))) {
                    if (tRow > scan.noTitleCloseBefore[delimIdx]) scan.noTitleCloseBefore[delimIdx] = tRow
                }
                if (ok && tClosed) {
                    val tail = lines[tRow]
                    while (tCol < tail.length && (tail[tCol] == ' ' || tail[tCol] == '\t')) tCol++
                    if (tCol >= tail.length) {
                        title = unescapePunct(titleBuf.toString())
                        endRow = tRow + 1
                    } else if (trySameLine) {
                        return -1
                    }
                } else if (trySameLine) {
                    return -1
                }
            } else if (trySameLine) {
                return -1
            }
        } else if (!destEndsLine) {
            return -1
        }

        val key = normalizeLabel(labelBuf.toString())
        if (key !in defs) defs[key] = LinkDef(url, title)
        return endRow
    }

    /**
     * Pairs every `[` with its matching `]` in `s[from until to]` in one O(n) pass using a stack, respecting backslash
     * escapes and backtick code spans. Unclosed `[` leaves `-1` without affecting later balanced brackets.
     */
    fun pairBrackets(s: String, from: Int, to: Int): IntArray {
        val len = to - from
        val match = IntArray(len) { -1 }
        val stack = IntArray(len)
        var top = 0
        var noBacktickMask = 0L
        var noBacktickLarge: HashSet<Int>? = null
        var j = from
        while (j < to) {
            when (s[j]) {
                '\\' -> j += 2
                '`' -> {
                    var run = 0
                    while (j + run < to && s[j + run] == '`') run++
                    val hopeless = if (run < 64) (noBacktickMask and (1L shl run)) != 0L else noBacktickLarge?.contains(run) == true
                    var found = -1
                    if (!hopeless) {
                        var k = j + run
                        while (k < to) {
                            val p = s.indexOf('`', k)
                            if (p < 0 || p >= to) break
                            var runLen = 0
                            while (p + runLen < to && s[p + runLen] == '`') runLen++
                            if (runLen == run) { found = p + runLen; break }
                            k = p + runLen
                        }
                        if (found < 0) {
                            if (run < 64) noBacktickMask = noBacktickMask or (1L shl run)
                            else (noBacktickLarge ?: HashSet<Int>().also { noBacktickLarge = it }).add(run)
                        }
                    }
                    j = if (found > 0) found else j + run
                }
                '[' -> {
                    stack[top++] = j
                    j++
                }
                ']' -> {
                    if (top > 0) match[stack[--top] - from] = j
                    j++
                }
                else -> j++
            }
        }
        return match
    }

    /** Finds the closing `]` of a reference label `[ref]` at [open] (1..999 chars, no unescaped `[`), or -1. */
    private fun findRefClose(s: String, open: Int, to: Int): Int {
        var j = open + 1
        val limit = minOf(to, open + 1 + 999)
        while (j < limit) {
            when (s[j]) {
                '\\' -> j += 2
                '[' -> return -1
                ']' -> return j
                else -> j++
            }
        }
        return -1
    }

    /**
     * Resolves `[label][ref]`, `[label][]`, or shortcut `[label]` at [open] against [defs].
     * Follows CommonMark/`marked`: if a syntactically valid non-blank `[ref]` follows `[label]` and isn't in [defs],
     * does NOT fall back to shortcut `[label]`; a blank `[ ]` is not a valid label so shortcut `[label]` still resolves.
     */
    fun refLink(s: String, open: Int, to: Int, defs: Map<String, LinkDef>, close: Int): MdLink? {
        if (close < 0 || close >= to) return null
        val label = s.substring(open + 1, close)
        if (close + 1 < to && s[close + 1] == '[') {
            if (close + 2 < to && s[close + 2] == ']') {
                val def = if (label.isNotBlank()) defs[normalizeLabel(label)] else null
                return def?.let { MdLink(open + 1, close, it.url, it.title, close + 3, fromRef = true) }
            }
            val refEnd = findRefClose(s, close + 1, to)
            if (refEnd > close + 2) {
                val ref = s.substring(close + 2, refEnd)
                if (ref.isNotBlank()) {
                    val def = defs[normalizeLabel(ref)]
                    return def?.let { MdLink(open + 1, close, it.url, it.title, refEnd + 1, fromRef = true) }
                }
            }
        }
        // Shortcut `[label]`: only when no `[` or `(` follows directly (handled before this call).
        if (label.isBlank() || label.length > 999) return null
        val def = defs[normalizeLabel(label)] ?: return null
        return MdLink(open + 1, close, def.url, def.title, close + 1, fromRef = true)
    }

    /** Matches `<local@domain>` (CommonMark / `marked` email autolink) starting at [i]; returns index after `>` or -1. */
    fun matchAngleEmail(s: String, i: Int, to: Int): Int {
        if (i >= to || s[i] != '<') return -1
        var j = i + 1
        val localStart = j
        while (j < to && isAngleLocal(s[j])) j++
        if (j == localStart || j >= to || s[j] != '@') return -1
        j++
        var labels = 0
        while (j < to) {
            val lStart = j
            if (!isAsciiAlnum(s[j])) return -1
            var lLen = 0
            while (j < to && (isAsciiAlnum(s[j]) || s[j] == '-')) {
                j++; lLen++
                if (lLen > 63) return -1
            }
            if (!isAsciiAlnum(s[j - 1])) return -1
            labels++
            if (j < to && s[j] == '.') { j++; continue }
            break
        }
        if (labels < 2 || j >= to || s[j] != '>') return -1
        return j + 1
    }

    /**
     * Matches GFM bare email (`me@x.com`) or `mailto:me@x.com` at [i], matching `marked`'s `url` / `at` / `lt` rules:
     * trailing `.` stays outside the link; trailing `-` or `_` rejects the match. Returns `(href, end)` or null.
     */
    fun matchBareEmail(s: String, i: Int, to: Int, from: Int): Pair<String, Int>? {
        val mailto = s.startsWith("mailto:", i) && (i == from || !s[i - 1].isLetterOrDigit())
        val start = if (mailto) i + 7 else i
        if (!mailto && i > from && isBareLocal(s[i - 1])) return null
        if (start >= to || !isBareLocal(s[start])) return null
        var j = start
        while (j < to && isBareLocal(s[j])) j++
        if (j == start || j >= to || s[j] != '@') return null
        val domainStart = j + 1
        var k = domainStart
        while (k < to && isBareDomain(s[k])) k++
        // `at` ends with `(?![\w-])`: if the maximal run ends with `.`, strip trailing dots (they stay plain text).
        var end = k
        while (end > domainStart && s[end - 1] == '.') end--
        if (end <= domainStart) return null
        // If what stopped the run (not stripped dots) is a word char or `-`, or the domain ends with `-` or `_`, reject.
        if (end == k && k < to && (isWordChar(s[k]) || s[k] == '-')) return null
        if (!isAsciiAlnum(s[end - 1])) return null
        // Validate domain labels: `[a-zA-Z0-9-_]+(?:\.[a-zA-Z0-9-_]*[a-zA-Z0-9])+`.
        var labels = 0
        var p = domainStart
        while (p < end) {
            val lStart = p
            while (p < end && s[p] != '.') p++
            if (p == lStart) return null
            if (labels > 0 && !isAsciiAlnum(s[p - 1])) return null
            labels++
            if (p < end && s[p] == '.') p++
        }
        if (labels < 2) return null
        val matched = s.substring(i, end)
        val href = if (mailto) matched else "mailto:$matched"
        return href to end
    }

    private fun isAsciiAlnum(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9'
    private fun isWordChar(c: Char): Boolean = isAsciiAlnum(c) || c == '_'
    private fun isBareLocal(c: Char): Boolean = isAsciiAlnum(c) || c == '.' || c == '_' || c == '+' || c == '-'
    private fun isBareDomain(c: Char): Boolean = isAsciiAlnum(c) || c == '.' || c == '-' || c == '_'
    private fun isAngleLocal(c: Char): Boolean = isAsciiAlnum(c) || c in ".!#$%&'*+/=?^_`{|}~-"
}
