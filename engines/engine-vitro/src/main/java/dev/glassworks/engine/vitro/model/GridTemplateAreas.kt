/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

/**
 * Pure CSS Grid Level 1 §7.3 parser for `grid-template-areas`, shared by `compat/` (`NativeOptions`) and `cards/`
 * (`LayoutCardAreaGrid`). Returns null when blank, `none`, malformed, rows differ in width, or any named area is
 * non-rectangular (CSS ignores invalid declarations).
 */
internal object GridTemplateAreas {
    private val QUOTED = Regex("\"([^\"]*)\"|'([^']*)'")
    private val WS = Regex("[ \\t\\r\\n\\f]+")

    fun parse(raw: String?): List<List<String>>? {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty() || s.equals("none", ignoreCase = true)) return null
        val rows = QUOTED.findAll(s).map { m ->
            (m.groupValues[1].ifEmpty { m.groupValues[2] }).trim().split(WS).filter { it.isNotEmpty() }.map { tok ->
                if (tok.all { it == '.' }) "." else tok
            }
        }.toList()
        if (rows.isEmpty() || rows.any { it.isEmpty() } || QUOTED.replace(s, "").isNotBlank()) return null
        val cols = rows[0].size
        if (rows.any { it.size != cols }) return null
        for (row in rows) {
            for (tok in row) {
                if (tok != "." && tok.any { !isNameCodePoint(it) }) return null
            }
        }
        for (name in rows.flatten().toSet()) {
            if (name == ".") continue
            val cells = rows.flatMapIndexed { r, row -> row.mapIndexedNotNull { c, n -> if (n == name) r to c else null } }
            val r0 = cells.minOf { it.first }; val r1 = cells.maxOf { it.first }
            val c0 = cells.minOf { it.second }; val c1 = cells.maxOf { it.second }
            if (cells.size != (r1 - r0 + 1) * (c1 - c0 + 1)) return null
        }
        return rows
    }

    /** Splits [text] on ASCII whitespace outside parentheses. */
    fun splitTopLevel(text: String): List<String> {
        val parts = ArrayList<String>()
        val cur = StringBuilder()
        var depth = 0
        for (c in text.trim()) {
            when {
                c == '(' -> { depth++; cur.append(c) }
                c == ')' -> { depth--; cur.append(c) }
                c in " \t\r\n\u000c" && depth == 0 -> if (cur.isNotEmpty()) { parts += cur.toString(); cur.clear() }
                else -> cur.append(c)
            }
        }
        if (cur.isNotEmpty()) parts += cur.toString()
        return parts
    }

    private fun isNameCodePoint(c: Char): Boolean =
        c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '-' || c.code >= 0x80
}
