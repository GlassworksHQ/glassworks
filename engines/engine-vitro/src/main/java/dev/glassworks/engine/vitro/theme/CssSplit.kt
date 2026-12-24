/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

/** The parts of a CSS value or a selector list between each [sep] that's outside brackets and quotes. */
fun splitCss(s: String, sep: Char): List<String> {
    val out = ArrayList<String>()
    var depth = 0
    var quote: Char? = null
    var b = 0
    for (k in s.indices) {
        val c = s[k]
        when {
            quote != null -> if (c == quote) quote = null
            c == '"' || c == '\'' -> quote = c
            c == '(' || c == '[' -> depth++
            c == ')' || c == ']' -> depth--
            c == sep && depth == 0 -> { out += s.substring(b, k); b = k + 1 }
        }
    }
    out += s.substring(b)
    return out
}
