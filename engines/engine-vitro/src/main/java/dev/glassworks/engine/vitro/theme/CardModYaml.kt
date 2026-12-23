/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

/**
 * A theme's `card-mod-card-yaml`: a map of selectors to sheets, as text (card-mod 4.2.1, helpers/themes.ts). Vitro draws
 * the one of the card itself, `.`; the others reach into the card's shadow roots.
 */
internal object CardModYaml {
    private val KEY = Regex("""^( *)(?:\.|"\."|'\.') *:(?: +(.*))?$""")
    private val BLOCK = Regex("""^[|>](?:([1-9])[+-]?|[+-]([1-9])?)?(?: +#.*)?$""")

    /** The sheet of `.`, or null without one, or where it's written in a way YAML has no text for. */
    fun rootSheet(yaml: String): String? {
        val lines = yaml.replace("\r\n", "\n").split('\n')
        val top = lines.firstOrNull { !blank(it) && it.trim() != "---" }?.let(::indent) ?: return null
        val at = lines.indexOfFirst { l -> KEY.matchEntire(l.trimEnd())?.let { it.groupValues[1].length == top } == true }
        if (at < 0) return null
        val value = KEY.matchEntire(lines[at].trimEnd())!!.groupValues[2].trim()
        // Its own lines: up to the next key.
        val under = lines.drop(at + 1).takeWhile { it.isBlank() || indent(it) > top }
        val block = BLOCK.matchEntire(value)
        return when {
            block != null -> literal(under, top, (block.groupValues[1] + block.groupValues[2]).toIntOrNull())
            value.startsWith("\"") || value.startsWith("'") -> quoted((listOf(value) + under.map(String::trim)).joinToString(" ").trim())
            else -> plain((listOf(value) + under.map(String::trim)).joinToString(" "))
        }?.takeIf(String::isNotBlank)
    }

    private fun blank(line: String) = line.isBlank() || line.trimStart().startsWith("#")
    private fun indent(line: String) = line.length - line.trimStart(' ').length

    /** `|`, and `>` too, whose folded lines are the same CSS. [given]: the indentation it says it has. */
    private fun literal(lines: List<String>, top: Int, given: Int?): String {
        val cut = given?.let { top + it } ?: lines.firstOrNull { it.isNotBlank() }?.let(::indent) ?: 0
        return lines.joinToString("\n") { it.drop(minOf(cut, indent(it))) }.trimEnd()
    }

    private fun quoted(value: String): String? {
        val mark = value[0]
        val out = StringBuilder()
        var i = 1
        while (i < value.length) {
            val c = value[i]
            if (c == mark) {
                if (mark == '\'' && value.getOrNull(i + 1) == '\'') i++ else return out.toString()
            } else if (c == '\\' && mark == '"') {
                i++
                when (value.getOrNull(i)) { 'n' -> out.append('\n'); 't' -> out.append('\t'); null -> return null; else -> out.append(value[i]) }
                i++
                continue
            }
            out.append(c)
            i++
        }
        return null
    }

    /** `: ` in it makes the whole text invalid YAML, which card-mod takes as no styles. A map or an alias is no sheet. */
    private fun plain(value: String): String? =
        value.substringBefore(" #").trim().takeUnless { it.isEmpty() || ": " in it || it.endsWith(":") || it[0] in "{[&*!%@`" }
}
