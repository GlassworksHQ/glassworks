/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.compat

import java.util.Locale

private val AT_RULE = Regex("""@([a-zA-Z-]+)""")

/**
 * The names of at-rules at the top level of [css] (`@media`, `@keyframes`, ...). An `@` counts only where a rule
 * can start (the start of the sheet, or after a `}` or `;`, whitespace aside) and outside quoted strings and
 * parentheses, so `url(/local/a@home.png)` or `[data-label="@media"]` isn't one. The site's checker
 * (`topLevelAtRules` in `site/src/lib/vitroCompat.ts`) and the audit script (`top_level_at_rules`) scan the same way.
 */
internal fun topLevelAtRules(css: String): List<String> {
    val out = ArrayList<String>()
    var depth = 0
    var parens = 0
    var quote = '\u0000'
    var ruleStart = true
    var i = 0
    while (i < css.length) {
        val c = css[i]
        when {
            c == '\\' -> i++
            quote != '\u0000' -> if (c == quote || c == '\n') quote = '\u0000'
            c == '"' || c == '\'' -> quote = c
            c == '(' -> parens++
            c == ')' -> if (parens > 0) parens--
            c == '{' -> depth++
            c == '}' -> if (depth > 0) depth--
            c == '@' -> if (depth == 0 && parens == 0 && ruleStart) {
                AT_RULE.matchAt(css, i)?.let { out += it.groupValues[1].lowercase(Locale.ROOT) }
            }
        }
        if (!c.isWhitespace()) ruleStart = quote == '\u0000' && (c == '{' || c == '}' || c == ';')
        i++
    }
    return out
}
