/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

import dev.glassworks.i18n.Catalog

private val T = Catalog("vitro")


/**
 * A card's own CSS (Bubble Card's `styles`) as flat rules: selectors and declarations, nothing nested. [parse] reads it in
 * one pass and refuses, with why, whatever it can't split for certain: an `@` rule, a nested block, a template, a quote,
 * an escape, a text that ends early. Which selectors, properties and values are drawn is for the caller to say.
 *
 * tools (`audit_vitro_dashboard.py`) and the site (`vitroCompat.ts`) read a sheet by the same steps: keep the three alike.
 */
internal class CssSheet private constructor(val rules: List<Rule>) {
    /** One rule: its selectors as written, trimmed, and its declarations in order. */
    class Rule(val selectors: List<String>, val declarations: List<Declaration>)

    /** [property] in lower case (a custom property's name as written), [value] trimmed and without its `!important`. */
    class Declaration(val property: String, val value: String, val important: Boolean)

    /** A [sheet], or why it isn't read. */
    class Result(val sheet: CssSheet?, val problem: String?)

    companion object {
        const val MAX_LENGTH = 4000
        /** Counted once for each selector of their rule: what a reader has to check. */
        const val MAX_DECLARATIONS = 200
        const val MAX_VALUE = 200

        fun parse(text: String): Result {
            if (text.length > MAX_LENGTH) return Result(null, T("vitro.styles.too_long"))
            if (TEMPLATES.any { it in text }) return Result(null, T("vitro.styles.template"))
            val css = StringBuilder(text.length)
            var i = 0
            while (i < text.length) {
                if (text.startsWith("/*", i)) {
                    val end = text.indexOf("*/", i + 2)
                    if (end < 0) return Result(null, T("vitro.styles.open_comment"))
                    // Bubble takes a comment out before the browser sees it (`cleanCSS`): `a/**/b` is one word.
                    i = end + 2
                } else {
                    val c = text[i]
                    if (c in REFUSED) return Result(null, if (c == '@') T("vitro.styles.at_rule") else T("vitro.styles.character"))
                    css.append(c)
                    i++
                }
            }
            val rules = ArrayList<Rule>()
            var count = 0
            var at = 0
            while (true) {
                val open = css.indexOf("{", at)
                if (open < 0) return if (css.substring(at).isCssBlank()) Result(CssSheet(rules), null) else Result(null, T("vitro.styles.outside"))
                val close = css.indexOf("}", open)
                if (close < 0) return Result(null, T("vitro.styles.open_rule"))
                val nested = css.indexOf("{", open + 1)
                if (nested in 0 until close) return Result(null, T("vitro.styles.nested"))
                val selectors = css.substring(at, open).split(',').map { it.trim(::isCssSpace) }
                if (selectors.any { it.isEmpty() || '}' in it || ';' in it }) return Result(null, T("vitro.styles.selector_text"))
                val declarations = ArrayList<Declaration>()
                for (part in css.substring(open + 1, close).split(';')) {
                    if (part.isCssBlank()) continue
                    count += selectors.size
                    if (count > MAX_DECLARATIONS) return Result(null, T("vitro.styles.too_many"))
                    declarations += declaration(part) ?: return Result(null, T("vitro.styles.declaration"))
                }
                rules += Rule(selectors, declarations)
                at = close + 1
            }
        }

        private fun declaration(part: String): Declaration? {
            val colon = part.indexOf(':')
            if (colon < 0) return null
            val name = part.substring(0, colon).trim(::isCssSpace)
            if (!NAME.matches(name)) return null
            var value = part.substring(colon + 1).trim(::isCssSpace)
            val bang = value.lastIndexOf('!')
            val important = bang >= 0
            if (important) {
                if (value.substring(bang + 1).trim(::isCssSpace).lowercase(java.util.Locale.ROOT) != "important") return null
                value = value.substring(0, bang).trim(::isCssSpace)
            }
            if (value.isEmpty() || value.length > MAX_VALUE || '!' in value) return null
            return Declaration(if (name.startsWith("--")) name else name.lowercase(java.util.Locale.ROOT), value, important)
        }

        /** Without the space CSS knows at its ends: a no-break space or a byte order mark is a letter there. */
        fun String.cssTrim(): String = trim(::isCssSpace)

        private fun isCssSpace(c: Char): Boolean = c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000c'
        private fun String.isCssBlank(): Boolean = all(::isCssSpace)

        private val TEMPLATES = listOf("\${", "{{", "{%", "{#", "[[[")
        private val REFUSED = setOf('@', '\\', '"', '\'', '`', '<')
        private val NAME = Regex("-{0,2}[A-Za-z][A-Za-z0-9_-]{0,63}")
    }
}
