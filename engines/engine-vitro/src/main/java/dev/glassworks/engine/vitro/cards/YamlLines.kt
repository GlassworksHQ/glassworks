/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import dev.glassworks.engine.vitro.theme.ResolvedTheme

/**
 * YAML as [dev.glassworks.engine.vitro.data.HaYaml] writes it, colored as Home Assistant's editor does (`codemirror.ts`:
 * `haHighlightStyle`, `yamlScalarHighlighter`) and cut in pieces with their line numbers. Any thread.
 */
internal object YamlLines {
    /** A line longer than this goes on in the next one, without a number. */
    const val WIDE = 1_000

    /** Fewer than a page of [TextPieces]: each comes in within one frame as it's scrolled to. */
    const val LINES = 25

    class Piece(val numbers: String, val text: CharSequence) {
        val rows = text.count { it == '\n' } + 1

        /** Its longest line, in characters, and whether they're all as wide as a digit. */
        val widest = text.split('\n').maxOf { it.length }
        val plain = text.all { it in ' '..'~' || it == '\n' }
        val widestNumber = numbers.split('\n').maxOf { it.length }

        override fun equals(other: Any?) = other is Piece && other.numbers == numbers && other.text.toString() == text.toString()
        override fun hashCode() = numbers.hashCode()
    }

    /** `--codemirror-…`, a theme's own or Home Assistant's for a dark and a light one. Made on the main thread. */
    class Colors(theme: ResolvedTheme) {
        val key = theme.color("codemirror-property")
        val mark = theme.color("codemirror-def")
        val string = theme.color("codemirror-string")
        val number = theme.color("codemirror-number")
        val atom = theme.color("codemirror-atom")
        val block = theme.color("codemirror-operator")
    }

    fun pieces(yaml: String, colors: Colors): List<Piece> {
        val out = ArrayList<Piece>()
        val numbers = StringBuilder()
        var text = SpannableStringBuilder()
        var rows = 0
        // Inside a text block: how far its header's key stands in. Its lines stand further.
        var block = -1
        fun row(number: Int?, words: CharSequence) {
            if (rows > 0) { numbers.append('\n'); text.append('\n') }
            number?.let(numbers::append)
            text.append(words)
            if (++rows < LINES) return
            out += Piece(numbers.toString(), text)
            numbers.setLength(0)
            text = SpannableStringBuilder()
            rows = 0
        }
        var number = 0
        var from = 0
        while (from <= yaml.length) {
            val to = yaml.indexOf('\n', from).let { if (it < 0) yaml.length else it }
            val line = yaml.substring(from, to)
            val inset = line.indexOfFirst { it != ' ' }
            if (block >= 0 && inset in 0..block) block = -1
            val colored: CharSequence = if (block >= 0 || inset < 0) line else SpannableStringBuilder(line).also { block = color(it, line, inset, colors) }
            number++
            var at = 0
            do {
                val end = minOf(at + WIDE, line.length)
                row(number.takeIf { at == 0 }, colored.subSequence(at, end))
                at = end
            } while (at < line.length)
            from = to + 1
        }
        if (rows > 0) out += Piece(numbers.toString(), text)
        return out
    }

    /** Colors one [line] in [s]; how far a text block's header stands in, or -1. */
    private fun color(s: SpannableStringBuilder, line: String, inset: Int, c: Colors): Int {
        fun paint(from: Int, to: Int, color: Int) = s.setSpan(ForegroundColorSpan(color), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        var at = inset
        var stands = inset
        // "- " of a list, one in another, and "? " before a very long key.
        while (at < line.length && (line[at] == '-' || line[at] == '?') && (at + 1 == line.length || line[at + 1] == ' ')) {
            paint(at, at + 1, c.mark)
            stands = at
            at = minOf(at + 2, line.length)
        }
        val colon = keyEnd(line, at)
        if (colon >= 0) {
            if (colon > at) paint(at, colon, c.key)
            paint(colon, colon + 1, c.mark)
            stands = at
            at = minOf(colon + 2, line.length)
        }
        if (at >= line.length) return -1
        val value = line.substring(at)
        when {
            value[0] == '|' || value[0] == '>' -> { paint(at, line.length, c.block); return stands }
            value == "[]" || value == "{}" -> paint(at, line.length, c.mark)
            value[0] in QUOTES -> paint(at, line.length, c.string)
            value in ATOMS -> paint(at, line.length, c.atom)
            value.length < NUMBER_MAX && NUMBER.matches(value) -> paint(at, line.length, c.number)
            else -> paint(at, line.length, c.string)
        }
        return -1
    }

    /** Where the ":" after a key from [at] is, or -1. */
    private fun keyEnd(line: String, at: Int): Int {
        if (at >= line.length) return -1
        var i = at
        val quote = line[at].takeIf { it in QUOTES }
        if (quote != null) {
            i++
            while (i < line.length && line[i] != quote) i += if (quote == '"' && line[i] == '\\') 2 else 1
            // "''" is a quote in a text of single ones: what follows it is still inside.
            while (quote == '\'' && i + 1 < line.length && line[i + 1] == '\'') { i += 2; while (i < line.length && line[i] != quote) i++ }
            i++
            return if (i < line.length && line[i] == ':' && (i + 1 == line.length || line[i + 1] == ' ')) i else -1
        }
        while (i < line.length) {
            if (line[i] == ':' && (i + 1 == line.length || line[i + 1] == ' ')) return i
            i++
        }
        return -1
    }

    /** `YAML_BOOL_RE` and `YAML_NULL_RE`, of what's written without quotes. */
    private val ATOMS = setOf("true", "false", "null")
    private const val QUOTES = "'\""
    private const val NUMBER_MAX = 64

    /** `YAML_INT_RE` and `YAML_FLOAT_RE`: a number with an exponent and no point is a text to them. */
    private val NUMBER = Regex("""[+-]?(?:0|[1-9][0-9]*)|[+-]?[0-9]*\.[0-9.]*(?:[eE][+-]?[0-9]+)?|[+-]?\.(?:inf|nan)""")
}
