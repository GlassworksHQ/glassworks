/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

import dev.glassworks.engine.vitro.theme.CssSheet.Companion.cssTrim

/**
 * A color of a card's own CSS: a literal, a `var()` with its fallback, or `rgba(var(--x), .4)`. [parse] reads it once, front
 * to back; [resolve] looks its variables up in the theme there is now. A word is one of CSS's color names or
 * `transparent`: any other (`currentcolor`, `inherit`, a system color, a typo) isn't read, as a browser may know it.
 *
 * The site (`vitroCssPaint.ts`) and `audit_vitro_dashboard.py` accept the same texts: keep the three alike.
 */
internal sealed class CssPaint {
    private class Literal(val color: Int) : CssPaint()
    private class Var(val name: String, val fallback: CssPaint?) : CssPaint()
    private class RgbVar(val name: String, val alpha: Float) : CssPaint()

    /** What a paint is in a theme. */
    sealed class Outcome {
        class Color(val argb: Int) : Outcome()
        /** Its variable isn't there and has no fallback: CSS then does without the declaration (`unset`). */
        object Unset : Outcome()
        /** The theme gives its variable something this doesn't read: a gradient, an image, `color-mix()`. */
        object Unreadable : Outcome()
    }

    /** [vars] gives a variable's value by its name without the `--`, null when there is none. */
    fun resolve(vars: (String) -> String?): Outcome = resolve(vars, 0)

    private fun resolve(vars: (String) -> String?, depth: Int): Outcome = when (this) {
        is Literal -> Outcome.Color(color)
        is Var -> when (val given = vars(name).given()) {
            null -> fallback?.resolve(vars, depth) ?: Outcome.Unset
            // One whose own `var()` has nothing behind it is as good as not there.
            else -> (if (depth >= MAX_DEPTH) Outcome.Unreadable else parse(given)?.resolve(vars, depth + 1) ?: Outcome.Unreadable)
                .let { if (it === Outcome.Unset) fallback?.resolve(vars, depth) ?: it else it }
        }
        is RgbVar -> when (val given = vars(name).given()) {
            null -> Outcome.Unset
            // Three numbers with commas: anything else makes `rgba(…, .4)` invalid.
            else -> CssColors.parse("rgb(" + given + ")").takeIf { given.count { c -> c == ',' } == 2 }?.let { Outcome.Color((it and 0xFFFFFF) or (Math.round(alpha * 255) shl 24)) } ?: Outcome.Unreadable
        }
    }

    /** Null for a variable that isn't there, which leaves a fallback. An empty one is there, and is no color. */
    private fun String?.given(): String? = this?.cssTrim()?.takeIf { it.lowercase(java.util.Locale.ROOT) != "initial" }

    /** A `border`: its width in CSS px, 0 for `none`, and its color. */
    class Border(val width: Float, val paint: CssPaint?)

    private class Reader(val text: CharSequence, val function: (String) -> Boolean) {
        var at = 0
        fun space() { while (at < text.length && text[at].isCssSpace()) at++ }
        fun eat(c: Char): Boolean = (at < text.length && text[at] == c).also { if (it) at++ }
        val done: Boolean get() { space(); return at == text.length }

        fun word(): String {
            val from = at
            while (at < text.length && text[at].let { it in 'a'..'z' || it in 'A'..'Z' }) at++
            return text.substring(from, at).lowercase(java.util.Locale.ROOT)
        }

        fun name(): String? {
            if (!eat('-') || !eat('-')) return null
            val from = at
            while (at < text.length && text[at].let { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' }) at++
            return text.substring(from, at).ifEmpty { null }
        }

        fun paint(depth: Int): CssPaint? {
            space()
            val from = at
            if (eat('#')) {
                while (at < text.length && text[at].let { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) at++
                return CssColors.parse(text.substring(from, at))?.let(::Literal)
            }
            val word = word()
            if (!eat('(')) return if (word.isEmpty()) null else CssColors.parse(word)?.let(::Literal)
            if (word == "var") return variable(depth)
            space()
            if ((word == "rgb" || word == "rgba") && text.startsWith("var(", at)) return triple()
            while (at < text.length && text[at] != ')' && text[at] != '(') at++
            if (!eat(')')) return null
            val whole = text.substring(from, at)
            return if (function(whole)) CssColors.parse(whole)?.let(::Literal) else null
        }

        /** After `var(`: a name, and a fallback that's a paint itself. */
        private fun variable(depth: Int): CssPaint? {
            if (depth >= MAX_DEPTH) return null
            space()
            val name = name() ?: return null
            space()
            var fallback: CssPaint? = null
            if (eat(',')) {
                fallback = paint(depth + 1) ?: return null
                space()
            }
            return if (eat(')')) Var(name, fallback) else null
        }

        /** After `rgba(`: `var(--x), .4)`, whose variable holds three numbers. */
        private fun triple(): CssPaint? {
            at += 4
            space()
            val name = name() ?: return null
            space()
            if (!eat(')')) return null
            space()
            if (!eat(',')) return null
            space()
            val from = at
            while (at < text.length && (text[at] in '0'..'9' || text[at] == '.')) at++
            val alpha = text.substring(from, at).takeIf { NUMBER.matches(it) }?.toFloatOrNull() ?: return null
            space()
            return if (eat(')')) RgbVar(name, alpha.coerceAtMost(1f)) else null
        }
    }

    companion object {
        /** How many `var()` may stand inside each other, in a text or through the theme. */
        const val MAX_DEPTH = 5
        private val NUMBER = Regex("[0-9]{1,6}(?:\\.[0-9]{1,6})?|\\.[0-9]{1,6}")
        private fun Char.isCssSpace() = this == ' ' || this == '\t' || this == '\n' || this == '\r' || this == '\u000c'

        /** [function] says whether `rgb(…)`, `hsl(…)` or `hwb(…)` is one the checkers take. */
        fun parse(text: CharSequence, function: (String) -> Boolean = { true }): CssPaint? = Reader(text, function).run { paint(0)?.takeIf { done } }

        /** `none`, `0`, or a width under 10 px, `solid` and a paint. */
        fun border(text: CharSequence, function: (String) -> Boolean = { true }): Border? = Reader(text, function).run {
            space()
            if (text.toString().cssTrim().lowercase(java.util.Locale.ROOT).let { it == "none" || it == "0" }) return@run Border(0f, null)
            val from = at
            while (at < text.length && !text[at].isCssSpace()) at++
            val width = text.substring(from, at).takeIf { WIDTH.matches(it) }?.dropLast(2)?.toFloatOrNull() ?: return@run null
            space()
            if (word() != "solid" || at == text.length || !text[at].isCssSpace()) return@run null
            paint(0)?.takeIf { done }?.let { Border(width, it) }
        }
        private val WIDTH = Regex("(?:[0-9](?:\\.[0-9]{1,6})?|\\.[0-9]{1,6})px")
    }
}
