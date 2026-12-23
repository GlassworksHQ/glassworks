/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.compat

/**
 * What HA draws from Markdown that isn't a tag, outside code blocks: GitHub's alerts (`> [!NOTE]`, an `ha-alert` in
 * `ha-markdown-element.ts`) and task lists (`- [ ]`, a checkbox). Vitro draws neither, so a card with one goes to HA's
 * frontend. The site's checker (`vitroCompat.ts`) and the audit script say the same.
 */
internal object MarkdownForms {
    private val FENCE = Regex("""^(`{3,})[^`]*$|^(~{3,}).*$""")
    private val LIST_ITEM = Regex("""^(?:[-*+]|[0-9]{1,9}[.)])[ ]+""")
    private val TASK = Regex("""^\[[ xX]][ ]""")
    private val ALERT = Regex("""\[!(?:caution|important|note|tip|warning)]""", RegexOption.IGNORE_CASE)

    fun reasons(content: String): List<String> {
        var alert = false
        var task = false
        var fence: String? = null
        var list = false
        for (raw in content.split('\n')) {
            val line = raw.replace("\t", "    ").trimEnd()
            var rest = line.trimStart(' ')
            val indent = line.length - rest.length
            val open = fence
            if (open != null) {
                if (rest.length >= open.length && rest.all { it == open[0] }) fence = null
                continue
            }
            // Four spaces in are code, but not under a list item.
            if (rest.isEmpty() || indent >= 4 && !list) continue
            val mark = FENCE.find(rest)
            if (mark != null) {
                fence = mark.groupValues[1].ifEmpty { mark.groupValues[2] }
                continue
            }
            if (indent == 0) list = false
            var quote = false
            while (true) {
                if (rest.startsWith('>')) {
                    quote = true
                    rest = rest.drop(1).trimStart(' ')
                    continue
                }
                val item = LIST_ITEM.find(rest) ?: break
                list = true
                rest = rest.drop(item.value.length)
                if (TASK.containsMatchIn("$rest ")) task = true
            }
            if (quote && ALERT.containsMatchIn(rest)) alert = true
        }
        return listOfNotNull(
            "Markdown alerts (`> [!NOTE]`) aren't drawn natively".takeIf { alert },
            "Markdown checkboxes (`- [ ]`) aren't drawn natively".takeIf { task },
        )
    }
}
