/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.model.VisibilityCondition
import kotlin.math.max

/**
 * JSON values as YAML, character for character as js-yaml writes them (Home Assistant's frontend: 5.5.0, and 5.4.2 in 2026.10,
 * which writes the same). A port of js-yaml's `src/ast/presenter.ts`, `scalar_styler.ts`, `styler_defaults.ts` and its scalar
 * tags, for what JSON can hold: maps (their keys in order), lists, strings, numbers, booleans and null.
 * Copyright (C) 2011-2015 by Vitaly Puzrin, MIT (LICENSES/MIT.txt). `HaYamlTest` compares it with js-yaml's own text.
 */
internal object HaYaml {
    /** Which strings read as something else and so need quotes. */
    enum class Schema {
        /** `dump`'s own: YAML 1.1, and the integers and floats of 1.2. An attribute's value (`ha-attribute-value`). */
        DUMP,

        /** `YAML11_SCHEMA`: Home Assistant's editor (`ha-yaml-editor`). */
        YAML11,
    }

    fun dump(value: Any?, schema: Schema = Schema.DUMP): String = StringBuilder().also { Writer(it, schema).node(value, 0, compact = true, key = false) }.append('\n').let { out ->
        // A text block with an empty line at its end leaves the document open.
        if (endsOpen(value)) out.append("...\n")
        out.toString()
    }

    /** The keys of a JavaScript object in its order: whole numbers first, by their size, then the rest as they came. */
    private fun jsKeyOrder(keys: List<String>): List<String> {
        fun index(k: String): Long? = k.toLongOrNull()?.takeIf { it in 0 until 4_294_967_295L && it.toString() == k }
        val (indices, rest) = keys.partition { index(it) != null }
        return if (indices.isEmpty()) keys else indices.sortedBy { index(it) } + rest
    }

    /** The last thing written is a text block that ends in more than one line break, or is only that. */
    private fun endsOpen(v: Any?): Boolean = when (v) {
        is Map<*, *> -> v.isNotEmpty() && endsOpen(v[jsKeyOrder(v.keys.map { it.toString() }).last()])
        is List<*> -> v.isNotEmpty() && endsOpen(v.last())
        is String -> (v == "\n" || v.endsWith("\n\n")) && blockable(v)
        else -> false
    }

    private class Writer(private val out: StringBuilder, private val schema: Schema) {
        private fun line(level: Int) { out.append('\n'); repeat(INDENT * level) { out.append(' ') } }

        /** [compact]: on the line it stands on already, as a list's items are. */
        fun node(v: Any?, level: Int, compact: Boolean, key: Boolean) {
            when (v) {
                is Map<*, *> -> if (v.isEmpty()) out.append("{}") else mapping(v, level, compact)
                is List<*> -> if (v.isEmpty()) out.append("[]") else sequence(v, level, compact)
                is String -> string(v, level, key)
                is Number -> out.append(number(v))
                null -> out.append("null")
                else -> out.append(v.toString())
            }
        }

        private fun mapping(v: Map<*, *>, level: Int, compact: Boolean) {
            var first = true
            for (key in jsKeyOrder(v.keys.map { it.toString() })) {
                val item = v[key]
                if (!compact || !first) line(level)
                first = false
                val written = StringBuilder().also { Writer(it, schema).string(key, level + 1, key = true) }
                // A key no reader takes on one line has a line of its own.
                val explicit = '\n' in key || written.codePointCount(0, written.length) > MOST_KEY
                if (explicit) out.append("? ")
                out.append(written)
                if (explicit) line(level)
                out.append(':')
                if (!((item is Map<*, *> && item.isNotEmpty() || item is List<*> && item.isNotEmpty()) && !explicit)) out.append(' ')
                node(item, level + 1, compact = explicit, key = false)
            }
        }

        private fun sequence(v: List<*>, level: Int, compact: Boolean) {
            for ((i, item) in v.withIndex()) {
                if (!compact || i > 0) line(level)
                out.append("- ")
                node(item, level + 1, compact = true, key = false)
            }
        }

        fun string(s: String, level: Int, key: Boolean) {
            val indent = INDENT * max(1, level)
            // In the order of js-yaml's rules (`styler_defaults.ts`).
            if (s.any(::isHidden) || s.isNotEmpty() && s.all(HaFormat::isJsWhitespace)) return quoted(s)
            val lines = '\n' in s
            if (!key && blockable(s)) {
                val width = max(40, LINE_WIDTH - indent)
                if (s.splitToSequence('\n').any { it.length > width && it[0] != ' ' && breaks(it) }) return block(s, indent, folded = true, width)
                if (lines) return block(s, indent, folded = false, width)
            } else if (!key && lines) return quoted(s)
            when {
                plain(s) -> out.append(s)
                singleQuotable(s, key) -> out.append('\'').append(s.replace("'", "''")).append('\'')
                else -> quoted(s)
            }
        }

        private fun plain(s: String): Boolean = s.isNotEmpty() && s != "=" && isPlainLine(s) && !readsAsOther(s)

        private fun readsAsOther(s: String): Boolean = s in WORDS || s == "<<" || INT_11.matches(s) || FLOAT_11.matches(s) && s.any { it in '0'..'9' || it.isLetter() } || isTimestamp(s) ||
            schema == Schema.DUMP && (INT_12.matches(s) || FLOAT_12.matches(s) && isFiniteOrNamed(s))

        /** `|` or `>`, how much it's indented if its text starts with a space, and what its last line breaks are. */
        private fun block(s: String, indent: Int, folded: Boolean, width: Int) {
            out.append(if (folded) '>' else '|')
            if (s.trimStart('\n').startsWith(' ')) out.append(INDENT.takeIf { indent > INDENT } ?: INDENT)
            val clip = s.endsWith('\n')
            if (clip && (s == "\n" || s.endsWith("\n\n"))) out.append('+') else if (!clip) out.append('-')
            out.append('\n')
            val text = if (folded) fold(s, width) else s
            val pad = " ".repeat(indent)
            // Each line but an empty one is indented, and the last line break isn't written.
            var at = 0
            while (at < text.length) {
                val end = text.indexOf('\n', at).let { if (it < 0) text.length else it }
                if (end > at) out.append(pad).append(text, at, end)
                if (end < text.length && end + 1 < text.length) out.append('\n') else if (end + 1 == text.length) Unit
                at = end + 1
            }
        }

        private fun quoted(s: String) {
            out.append('"')
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()) { out.append(c).append(s[i + 1]); i += 2; continue }
                val short = ESCAPES[c]
                when {
                    short != null -> out.append('\\').append(short)
                    c.code < 0x20 || c.code in 0x7F..0xFF && c.code <= 0xA0 -> out.append("\\x").append(hex(c, 2))
                    c.isSurrogate() || c == '\uFEFF' || c == '\uFFFE' || c == '\uFFFF' -> out.append("\\u").append(hex(c, 4))
                    else -> out.append(c)
                }
                i++
            }
            out.append('"')
        }

        private fun hex(c: Char, digits: Int) = c.code.toString(16).uppercase().padStart(digits, '0')
    }

    /** A number as JavaScript writes it, a float without a point with one before its exponent (`representYamlFloat`). */
    private fun number(n: Number): String {
        val d = n.toDouble()
        if (d.isNaN()) return ".nan"
        if (d.isInfinite()) return if (d > 0) ".inf" else "-.inf"
        if (d == 0.0 && 1 / d < 0) return "-0.0"
        val s = VisibilityCondition.jsNumber(d)
        return if (BARE_EXPONENT.containsMatchIn(s)) s.replaceFirst("e", ".e") else s
    }

    /**
     * One line of YAML's plain style (`ns-plain-one-line`), scanned by hand: js-yaml's expression for it would run out of stack
     * on a long string here.
     */
    private fun isPlainLine(s: String): Boolean {
        for ((i, c) in s.withIndex()) {
            val next = s.getOrNull(i + 1)
            when {
                c == ' ' || c == '\t' -> if (i == 0 || next == null) return false
                !isPrintable(s, i) || c == '\r' || c == '\n' || c == '\uFEFF' -> return false
                i == 0 && c in INDICATORS -> if (c !in "?:-" || next == null || !isWord(s, 1)) return false
                c == ':' -> if (next == null || !isWord(s, i + 1)) return false
                c == '#' -> if (s[i - 1] == ' ' || s[i - 1] == '\t') return false
            }
        }
        return true
    }

    /** A character that isn't a blank, a line break or a mark ([isPrintable] too). */
    private fun isWord(s: String, i: Int) = s[i].let { it != ' ' && it != '\t' && it != '\r' && it != '\n' && it != '\uFEFF' } && isPrintable(s, i)

    private fun isPrintable(s: String, i: Int): Boolean {
        val c = s[i]
        return when {
            c.isHighSurrogate() -> i + 1 < s.length && s[i + 1].isLowSurrogate()
            c.isLowSurrogate() -> i > 0 && s[i - 1].isHighSurrogate()
            else -> c == '\t' || c == '\n' || c == '\r' || c in ' '..'~' || c == '\u0085' || c in '\u00A0'..'\uD7FF' || c in '\uE000'..'\uFFFD'
        }
    }

    /** It can be a text block: nothing in it that isn't printable (js-yaml's `canUseBlock`). */
    private fun blockable(s: String) = s.none(::isHidden) && !(s.isNotEmpty() && s.all(HaFormat::isJsWhitespace)) && s.indices.all { isPrintable(s, it) && s[it] != '\r' && s[it] != '\uFEFF' }

    private fun singleQuotable(s: String, key: Boolean): Boolean {
        for ((i, c) in s.withIndex()) when {
            c == '\n' -> if (key || i > 0 && s[i - 1] in " \t" || i + 1 < s.length && s[i + 1] in " \t") return false
            c.isSurrogate() -> if (!isPrintable(s, i)) return false
            c != '\t' && c < ' ' -> return false
        }
        return true
    }

    /** `doubleQuoteForInvisibles`. */
    private fun isHidden(c: Char) = c == '\t' || c in '\u007F'..'\u00A0' || c == '\u2028' || c == '\u2029' || c == '\uFEFF' || c == '\uFFFE' || c == '\uFFFF'

    /** There's a space in [line] it can be folded at. */
    private fun breaks(line: String) = line.indices.any { line[it] == ' ' && it + 1 < line.length && line[it + 1] != ' ' && line[it + 1] != '\t' }

    /** `foldBlockScalar`: a line break more between two lines that aren't indented, so that they stay two. */
    private fun fold(s: String, width: Int): String {
        val out = StringBuilder()
        var at = s.indexOf('\n').let { if (it < 0) s.length else it }
        foldLine(s.substring(0, at), width, out)
        var before = s[0] == '\n' || s[0] == ' ' || s[0] == '\t'
        while (at < s.length) {
            var text = at
            while (text < s.length && s[text] == '\n') text++
            val end = s.indexOf('\n', text).let { if (it < 0) s.length else it }
            val line = s.substring(text, end)
            val indented = line.isNotEmpty() && (line[0] == ' ' || line[0] == '\t')
            out.append(s, at, text)
            if (!before && !indented && line.isNotEmpty()) out.append('\n')
            foldLine(line, width, out)
            before = indented
            at = end
        }
        return out.toString()
    }

    private fun foldLine(line: String, width: Int, out: StringBuilder) {
        if (line.isEmpty() || line[0] == ' ' || line[0] == '\t') { out.append(line); return }
        var start = 0
        var last = 0
        for (i in 0 until line.length - 1) {
            if (line[i] != ' ' || line[i + 1] == ' ' || line[i + 1] == '\t') continue
            if (i - start > width) {
                val end = if (last > start) last else i
                out.append(line, start, end).append('\n')
                start = end + 1
            }
            last = i
        }
        if (line.length - start > width && last > start) out.append(line, start, last).append('\n').append(line, last + 1, line.length)
        else out.append(line, start, line.length)
    }

    /** `resolveYamlFloat`: too large a number is no float, and stays plain. */
    private fun isFiniteOrNamed(s: String) = s.last().let { it.isLetter() && it != 'e' } || s.toDoubleOrNull()?.isInfinite() != true

    private fun isTimestamp(s: String): Boolean {
        val m = DATE.matchEntire(s) ?: TIMESTAMP.matchEntire(s) ?: return false
        val g = m.groupValues
        fun n(i: Int) = g.getOrNull(i)?.toIntOrNull() ?: 0
        val days = intArrayOf(31, if (n(1) % 4 == 0 && (n(1) % 100 != 0 || n(1) % 400 == 0)) 29 else 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)
        return n(2) in 1..12 && n(3) in 1..days[n(2) - 1] && n(4) <= 23 && n(5) <= 59 && n(6) <= 59 && n(10) <= 23 && n(11) <= 59
    }

    private const val INDENT = 2
    private const val LINE_WIDTH = 80
    private const val MOST_KEY = 1024
    private const val INDICATORS = "-?:,[]{}#&*!|>'\"%@`"
    private val WORDS = setOf("~") + listOf("null", "true", "yes", "on", "false", "no", "off").flatMap { w -> listOf(w, w.replaceFirstChar(Char::uppercaseChar), w.uppercase()) } + setOf("y", "Y", "n", "N")
    private val BARE_EXPONENT = Regex("^[-+]?[0-9]+e")
    private val ESCAPES = mapOf(
        '\u0000' to "0", '\u0007' to "a", '\b' to "b", '\t' to "t", '\n' to "n", '\u000B' to "v", '\u000C' to "f", '\r' to "r", '\u001B' to "e",
        '"' to "\"", '\\' to "\\", '\u0085' to "N", '\u00A0' to "_", '\u2028' to "L", '\u2029' to "P",
    )
    private val INT_11 = Regex("[-+]?0b[01_]+|[-+]?0[0-7_]+|[-+]?0x[0-9a-fA-F_]+|[-+]?[0-9][0-9_]*(?::[0-5]?[0-9])+|[-+]?(?:0|[1-9][0-9_]*)")
    private val INT_12 = Regex("0o[0-7]+|0x[0-9a-fA-F]+|[-+]?[0-9]+")
    private val FLOAT_11 = Regex("[-+]?(?:(?:[0-9][0-9_]*)?\\.[0-9_]*)(?:[eE][-+][0-9]+)?|[-+]?[0-9][0-9_]*(?::[0-5]?[0-9])+\\.[0-9_]*|[-+]?\\.(?:inf|Inf|INF)|\\.(?:nan|NaN|NAN)")
    private val FLOAT_12 = Regex("[-+]?[0-9]+(?:\\.[0-9]*)?(?:[eE][-+]?[0-9]+)?|[-+]?\\.[0-9]+(?:[eE][-+]?[0-9]+)?|[-+]?\\.(?:inf|Inf|INF)|\\.(?:nan|NaN|NAN)")
    private val DATE = Regex("([0-9]{4})-([0-9]{2})-([0-9]{2})")
    private val TIMESTAMP = Regex("([0-9]{4})-([0-9]{1,2})-([0-9]{1,2})(?:[Tt]|[\\x20\\t]+)([0-9]{1,2}):([0-9]{2}):([0-9]{2})(?:\\.([0-9]*))?(?:[\\x20\\t]*(Z|([-+])([0-9]{1,2})(?::([0-9]{2}))?))?")
}
