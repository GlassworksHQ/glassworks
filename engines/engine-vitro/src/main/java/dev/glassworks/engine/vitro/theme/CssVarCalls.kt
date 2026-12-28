/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

/**
 * Lexical scanner for CSS `var(...)` function calls.
 *
 * Matches CSS Syntax Level 3: function names (`var(`, `url(`) are ASCII case-insensitive and must not continue a
 * preceding identifier (`my-var(` is not `var(`), custom property names (`--Foo`) keep their exact case, and text
 * inside quoted strings, CSS comments, and `url(...)` tokens is left untouched. Scans once per call with no
 * allocations when no `var(` is found.
 */
internal object CssVarCalls {
    private fun isCssSpace(c: Char): Boolean = c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000c'
    private fun isCssNewline(c: Char): Boolean = c == '\n' || c == '\r' || c == '\u000c'
    private fun isHexDigit(c: Char): Boolean = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'
    private fun hexValue(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        else -> c - 'A' + 10
    }

    private fun isIdentChar(c: Char): Boolean =
        c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '-' || c >= '\u0080'

    /** Advances past a CSS backslash escape starting at [slash], treating CRLF as one newline. */
    private fun skipEscape(s: CharSequence, slash: Int, end: Int = s.length): Int {
        if (slash + 1 >= end) return end
        return if (s[slash + 1] == '\r' && slash + 2 < end && s[slash + 2] == '\n') slash + 3 else slash + 2
    }

    /** True when [s] starts with ASCII case-insensitive `var(` at [offset]. */
    fun startsWith(s: CharSequence, offset: Int = 0): Boolean =
        offset + 3 < s.length &&
            (s[offset] == 'v' || s[offset] == 'V') &&
            (s[offset + 1] == 'a' || s[offset + 1] == 'A') &&
            (s[offset + 2] == 'r' || s[offset + 2] == 'R') &&
            s[offset + 3] == '('

    private fun isVarAt(s: CharSequence, i: Int): Boolean =
        startsWith(s, i) && (i == 0 || !isIdentChar(s[i - 1]))

    private fun isUrlAt(s: CharSequence, i: Int): Boolean =
        i + 3 < s.length &&
            (s[i] == 'u' || s[i] == 'U') &&
            (s[i + 1] == 'r' || s[i + 1] == 'R') &&
            (s[i + 2] == 'l' || s[i + 2] == 'L') &&
            s[i + 3] == '(' &&
            (i == 0 || !isIdentChar(s[i - 1]))

    private fun skipString(s: CharSequence, start: Int): Int {
        val quote = s[start]
        var i = start + 1
        while (i < s.length) {
            val c = s[i]
            if (c == '\\') { i = skipEscape(s, i); continue }
            if (c == quote || c == '\n' || c == '\r' || c == '\u000c') return i + 1
            i++
        }
        return s.length
    }

    private fun skipComment(s: CharSequence, start: Int): Int {
        var i = start + 2
        while (i + 1 < s.length) {
            if (s[i] == '*' && s[i + 1] == '/') return i + 2
            i++
        }
        return s.length
    }

    private fun skipSpaceAndComments(s: CharSequence, start: Int, end: Int = s.length): Int {
        var i = start
        while (i < end) {
            val c = s[i]
            when {
                c.isWhitespace() -> i++
                c == '/' && i + 1 < end && s[i + 1] == '*' -> i = skipComment(s, i).coerceAtMost(end)
                else -> break
            }
        }
        return i
    }

    /** Skips past the closing `)` of a `url(...)` starting right after `url(`. */
    private fun skipUrl(s: CharSequence, afterOpen: Int): Int {
        val len = s.length
        var i = afterOpen
        while (i < len && isCssSpace(s[i])) i++
        if (i < len && (s[i] == '"' || s[i] == '\'')) {
            i = skipString(s, i)
            var depth = 1
            while (i < len && depth > 0) {
                val c = s[i]
                when {
                    c == '"' || c == '\'' -> i = skipString(s, i)
                    c == '/' && i + 1 < len && s[i + 1] == '*' -> i = skipComment(s, i)
                    c == '\\' -> i = skipEscape(s, i)
                    c == '(' -> { depth++; i++ }
                    c == ')' -> { depth--; i++ }
                    else -> i++
                }
            }
            return i
        }
        // Unquoted url(...): CSS Syntax 3 §4.3.6 / §4.3.14 ends at the first unescaped ')'.
        while (i < len) {
            when (s[i]) {
                '\\' -> i = skipEscape(s, i)
                ')' -> return i + 1
                else -> i++
            }
        }
        return len
    }

    /** True when [s] contains a CSS `var(` call outside strings, comments, and `url(...)`. */
    fun contains(s: CharSequence): Boolean = indexOf(s, 0) >= 0

    /** Index of the next CSS `var(` call at or after [from], or -1. */
    fun indexOf(s: CharSequence, from: Int = 0): Int {
        val len = s.length
        if (len - from < 4) return -1
        var i = from
        while (i < len) {
            val c = s[i]
            when {
                c == '"' || c == '\'' -> i = skipString(s, i)
                c == '/' && i + 1 < len && s[i + 1] == '*' -> i = skipComment(s, i)
                c == '\\' -> i = skipEscape(s, i)
                (c == 'u' || c == 'U') && isUrlAt(s, i) -> i = skipUrl(s, i + 4)
                (c == 'v' || c == 'V') && isVarAt(s, i) -> return i
                else -> i++
            }
        }
        return -1
    }

    /** Index of the `)` closing the `var(` whose `(` is at `afterOpen - 1`, or -1 if unbalanced. */
    fun findClose(s: CharSequence, afterOpen: Int): Int {
        val len = s.length
        var i = afterOpen
        var depth = 1
        while (i < len) {
            val c = s[i]
            when {
                c == '"' || c == '\'' -> i = skipString(s, i)
                c == '/' && i + 1 < len && s[i + 1] == '*' -> i = skipComment(s, i)
                c == '\\' -> i = skipEscape(s, i)
                (c == 'u' || c == 'U') && isUrlAt(s, i) -> i = skipUrl(s, i + 4)
                c == '(' -> { depth++; i++ }
                c == ')' -> {
                    depth--
                    if (depth == 0) return i
                    i++
                }
                else -> i++
            }
        }
        return -1
    }

    /** Index of the first top-level `,` in `s[start until end]`, or -1. */
    fun findComma(s: CharSequence, start: Int, end: Int): Int {
        var i = start
        var depth = 0
        while (i < end) {
            val c = s[i]
            when {
                c == '"' || c == '\'' -> i = skipString(s, i).coerceAtMost(end)
                c == '/' && i + 1 < end && s[i + 1] == '*' -> i = skipComment(s, i).coerceAtMost(end)
                c == '\\' -> i = skipEscape(s, i, end)
                (c == 'u' || c == 'U') && isUrlAt(s, i) -> i = skipUrl(s, i + 4).coerceAtMost(end)
                c == '(' -> { depth++; i++ }
                c == ')' -> { depth--; i++ }
                c == ',' && depth == 0 -> return i
                else -> i++
            }
        }
        return -1
    }

    /**
     * Reads `--<ident>` starting at [start] within `[start, end)`, accepting CSS `\` escapes (decoding simple
     * non-hex escapes like `\.` and 1-6 hex-digit escapes). Returns `(nameWithoutDashes, endIndex)` or null.
     */
    private fun readCustomName(s: CharSequence, start: Int, end: Int): Pair<String, Int>? {
        if (start + 2 >= end || s[start] != '-' || s[start + 1] != '-') return null
        var i = start + 2
        var sb: StringBuilder? = null
        while (i < end) {
            val c = s[i]
            if (isIdentChar(c)) {
                sb?.append(c)
                i++
            } else if (c == '\\' && i + 1 < end && !isCssNewline(s[i + 1])) {
                val out = sb ?: StringBuilder(end - start).apply { append(s, start + 2, i); sb = this }
                val next = s[i + 1]
                if (isHexDigit(next)) {
                    var hexEnd = i + 1
                    var cp = 0
                    while (hexEnd < end && hexEnd < i + 7 && isHexDigit(s[hexEnd])) {
                        cp = (cp shl 4) or hexValue(s[hexEnd])
                        hexEnd++
                    }
                    if (hexEnd < end && isCssSpace(s[hexEnd])) {
                        hexEnd += if (s[hexEnd] == '\r' && hexEnd + 1 < end && s[hexEnd + 1] == '\n') 2 else 1
                    }
                    if (cp in 1..0x10FFFF && cp !in 0xD800..0xDFFF) out.appendCodePoint(cp) else out.append('\uFFFD')
                    i = hexEnd
                } else {
                    out.append(next)
                    i += 2
                }
            } else {
                break
            }
        }
        if (i == start + 2) return null
        return (sb?.toString() ?: s.substring(start + 2, i)) to i
    }

    /**
     * Custom property name (without `--`, preserving exact case) if `s[start until end]` contains only `--<ident>`
     * surrounded by CSS whitespace/comments, or null.
     */
    fun customPropertyName(s: CharSequence, start: Int = 0, end: Int = s.length): String? {
        val nameStart = skipSpaceAndComments(s, start, end)
        val (name, nameEnd) = readCustomName(s, nameStart, end) ?: return null
        return if (skipSpaceAndComments(s, nameEnd, end) == end) name else null
    }

    /** Custom property name (without `--`, preserving exact case) if [s] is solely `var(--name)`, or null. */
    fun singleName(s: CharSequence): String? {
        val len = s.length
        var start = 0
        while (start < len && s[start].isWhitespace()) start++
        var end = len
        while (end > start && s[end - 1].isWhitespace()) end--
        if (!startsWith(s, start) || end - start < 7 || s[end - 1] != ')') return null
        return customPropertyName(s, start + 4, end - 1)
    }

    /** Custom property name (without `--`, preserving exact case) of a `var(` starting at [offset], or null. */
    fun nameAt(s: CharSequence, offset: Int = 0): String? {
        if (!startsWith(s, offset)) return null
        val start = skipSpaceAndComments(s, offset + 4)
        val (name, end) = readCustomName(s, start, s.length) ?: return null
        val after = skipSpaceAndComments(s, end)
        return if (after < s.length && (s[after] == ',' || s[after] == ')')) name else null
    }

    /** Visits every custom property name (without `--`, preserving exact case) referenced by `var(...)` in [s], including nested fallbacks. */
    fun forEachName(s: CharSequence, action: (String) -> Unit) {
        var i = 0
        while (i < s.length) {
            val at = indexOf(s, i)
            if (at < 0) return
            val start = skipSpaceAndComments(s, at + 4)
            val read = readCustomName(s, start, s.length)
            if (read != null) {
                val (name, end) = read
                val after = skipSpaceAndComments(s, end)
                if (after == s.length || s[after] == ',' || s[after] == ')') action(name)
                i = end
                continue
            }
            i = at + 4
        }
    }

    /** True when any `var(...)` reference in [s] satisfies [predicate]. */
    fun anyName(s: CharSequence, predicate: (String) -> Boolean): Boolean {
        var matched = false
        forEachName(s) { if (!matched && predicate(it)) matched = true }
        return matched
    }

    /** Visits every custom property name (without `--`, preserving exact case) declared as `--<ident>:` in [s]. */
    fun forEachDeclaredName(s: CharSequence, action: (String) -> Unit) {
        val len = s.length
        var i = 0
        while (i < len) {
            val c = s[i]
            when {
                c == '"' || c == '\'' -> i = skipString(s, i)
                c == '/' && i + 1 < len && s[i + 1] == '*' -> i = skipComment(s, i)
                c == '\\' -> i = skipEscape(s, i)
                c == '-' && i + 2 < len && s[i + 1] == '-' && (i == 0 || !isIdentChar(s[i - 1])) -> {
                    val read = readCustomName(s, i, len)
                    if (read != null) {
                        val (name, end) = read
                        val after = skipSpaceAndComments(s, end, len)
                        if (after < len && s[after] == ':') action(name)
                        i = end
                    } else {
                        i += 2
                    }
                }
                else -> i++
            }
        }
    }
}
