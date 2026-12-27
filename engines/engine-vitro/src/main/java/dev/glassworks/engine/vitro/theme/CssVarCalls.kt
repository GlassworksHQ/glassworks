/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

/**
 * Lexical scanner for CSS `var(...)` function calls.
 *
 * Matches CSS Syntax Level 3: function names (`var(`, `url(`) are ASCII case-insensitive and must not continue a
 * preceding identifier (`my-var(` is not `var(`), custom property names (`--Foo`) keep their exact case, and text
 * inside quoted strings, CSS comments, and `url(...)` tokens is left untouched. Single-pass with no allocations on
 * the fast path when no `var(` is present.
 */
internal object CssVarCalls {
    private fun isCssSpace(c: Char): Boolean = c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000c'

    private fun isIdentChar(c: Char): Boolean =
        c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '-' || c >= '\u0080'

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
            if (c == '\\') { i += 2; continue }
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
                isCssSpace(c) -> i++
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
                    c == '(' -> { depth++; i++ }
                    c == ')' -> { depth--; i++ }
                    else -> i++
                }
            }
            return i
        }
        // Unquoted url(...): comments and quotes aren't special, only backslash escapes and parentheses.
        var depth = 1
        while (i < len && depth > 0) {
            when (s[i]) {
                '\\' -> i += 2
                '(' -> { depth++; i++ }
                ')' -> { depth--; i++ }
                else -> i++
            }
        }
        return i.coerceAtMost(len)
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
     * Custom property name (without `--`, preserving exact case) if `s[start until end]` contains only `--<ident>`
     * surrounded by CSS whitespace/comments, or null.
     */
    fun customPropertyName(s: CharSequence, start: Int = 0, end: Int = s.length): String? {
        val nameStart = skipSpaceAndComments(s, start, end)
        if (nameStart + 2 >= end || s[nameStart] != '-' || s[nameStart + 1] != '-') return null
        var nameEnd = nameStart + 2
        while (nameEnd < end && isIdentChar(s[nameEnd])) nameEnd++
        if (nameEnd == nameStart + 2) return null
        return if (skipSpaceAndComments(s, nameEnd, end) == end) s.substring(nameStart + 2, nameEnd) else null
    }

    /** Custom property name (without `--`, preserving exact case) if [s] is solely `var(--name)`, or null. */
    fun singleName(s: CharSequence): String? {
        val len = s.length
        var start = 0
        while (start < len && isCssSpace(s[start])) start++
        var end = len
        while (end > start && isCssSpace(s[end - 1])) end--
        if (!startsWith(s, start) || end - start < 7 || s[end - 1] != ')') return null
        return customPropertyName(s, start + 4, end - 1)
    }

    /** Custom property name (without `--`, preserving exact case) of a `var(` starting at [offset], or null. */
    fun nameAt(s: CharSequence, offset: Int = 0): String? {
        if (!startsWith(s, offset)) return null
        val start = skipSpaceAndComments(s, offset + 4)
        if (start + 2 >= s.length || s[start] != '-' || s[start + 1] != '-') return null
        var end = start + 2
        while (end < s.length && isIdentChar(s[end])) end++
        if (end == start + 2) return null
        val after = skipSpaceAndComments(s, end)
        return if (after < s.length && (s[after] == ',' || s[after] == ')')) s.substring(start + 2, end) else null
    }

    /** Visits every custom property name (without `--`, preserving exact case) referenced by `var(...)` in [s], including nested fallbacks. */
    fun forEachName(s: CharSequence, action: (String) -> Unit) {
        var i = 0
        while (i < s.length) {
            val at = indexOf(s, i)
            if (at < 0) return
            val start = skipSpaceAndComments(s, at + 4)
            if (start + 2 < s.length && s[start] == '-' && s[start + 1] == '-') {
                var end = start + 2
                while (end < s.length && isIdentChar(s[end])) end++
                if (end > start + 2) {
                    val after = skipSpaceAndComments(s, end)
                    if (after == s.length || s[after] == ',' || s[after] == ')') action(s.substring(start + 2, end))
                    i = end
                    continue
                }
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
}
