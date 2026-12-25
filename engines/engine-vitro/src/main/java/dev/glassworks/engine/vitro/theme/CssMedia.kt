/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

import org.json.JSONArray
import org.json.JSONObject

/**
 * The `@media` blocks of a card_mod sheet (#4016). Every reader of a sheet skips at-rules, so a block whose query holds
 * is replaced by its rules, where it stands in the sheet, and any other stays for them to skip. The site's checker
 * (`resolveMedia` in `site/src/lib/vitroCompat.ts`) and the audit script (`resolve_media`) read a sheet the same way.
 */
internal object CssMedia {
    private const val AT_MEDIA = "@media"

    /** Whether a text anywhere in [config] has an `@media`. */
    fun asks(config: Any?): Boolean = when (config) {
        is String -> config.contains(AT_MEDIA, ignoreCase = true)
        is JSONObject -> config.keys().asSequence().any { asks(config.opt(it)) }
        is JSONArray -> (0 until config.length()).any { asks(config.opt(it)) }
        else -> false
    }

    /** [css] with the rules of each `@media` block, nested ones too, whose query [holds]. */
    fun resolve(css: String, holds: (String) -> Boolean): String {
        if (!css.contains(AT_MEDIA, ignoreCase = true)) return css
        val out = StringBuilder(css.length)
        var from = 0
        var i = 0
        var depth = 0
        var ruleStart = true
        while (i < css.length) {
            val past = skip(css, i)
            if (past > i) {
                // A comment or a template block can stand before a rule; a string can't.
                if (css[i] == '"' || css[i] == '\'' || css[i] == '\\' || css.startsWith("{{", i)) ruleStart = false
                i = past
                continue
            }
            val block = if (depth == 0 && ruleStart) mediaBlock(css, i) else null
            if (block != null) {
                val query = css.substring(i + AT_MEDIA.length, block.first).trim()
                // An empty query always holds (Media Queries 4, 2.1).
                if (query.isEmpty() || holds(query)) {
                    out.append(css, from, i).append(resolve(css.substring(block.first + 1, block.last), holds))
                    from = block.last + 1
                }
                i = block.last + 1
                continue
            }
            val c = css[i]
            if (c == '{') depth++ else if (c == '}' && depth > 0) depth--
            if (!c.isWhitespace()) ruleStart = c == '}' || c == ';'
            i++
        }
        return out.append(css, from, css.length).toString()
    }

    /** From the `{` to the `}` of the `@media` block that starts at [at], or null when none does or it isn't closed. */
    private fun mediaBlock(css: String, at: Int): IntRange? {
        if (!css.startsWith(AT_MEDIA, at, ignoreCase = true)) return null
        if (css.getOrNull(at + AT_MEDIA.length)?.let { it.isLetterOrDigit() || it == '-' || it == '_' } != false) return null
        var open = -1
        var depth = 0
        var i = at + AT_MEDIA.length
        while (i < css.length) {
            val past = skip(css, i)
            if (past > i) { i = past; continue }
            when (css[i]) {
                ';' -> if (open < 0) return null
                '{' -> { if (open < 0) open = i; depth++ }
                '}' -> if (--depth <= 0) return if (open < 0) null else open..i
            }
            i++
        }
        return null
    }

    /** Past the escape, comment, string or template that starts at [i]; [i] itself when none does. */
    private fun skip(css: String, i: Int): Int {
        fun past(end: String) = css.indexOf(end, i + 2).let { if (it < 0) css.length else it + end.length }
        return when (val c = css[i]) {
            '\\' -> minOf(i + 2, css.length)
            '/' -> if (css.startsWith("/*", i)) past("*/") else i
            '{' -> when (css.getOrNull(i + 1)) {
                '{' -> past("}}")
                '%' -> past("%}")
                '#' -> past("#}")
                else -> i
            }
            '"', '\'' -> {
                var j = i + 1
                while (j < css.length && css[j] != c && css[j] != '\n') j += if (css[j] == '\\') 2 else 1
                minOf(j + 1, css.length)
            }
            else -> i
        }
    }
}
