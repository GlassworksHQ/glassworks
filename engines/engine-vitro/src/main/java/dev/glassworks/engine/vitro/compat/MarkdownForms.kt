/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.compat

/** Task lists outside code blocks need HA’s checkboxes. Mirrored in the site checker and the Python audit. */
internal object MarkdownForms {
    private val QUOTE = Regex("""^ {0,3}> ?""")
    private val ITEM = Regex("""^( {0,3}(?:[-*+]|[0-9]{1,9}[.)]))( +|$)""")
    private val FENCE = Regex("""^ {0,3}(?:(`{3,})[^`]*|(~{3,}).*)$""")
    private val HEADING = Regex("""^ {0,3}#{1,6}(?: |$)""")
    private val STARTS = Regex("""^ {0,3}(?:>|(?:[-*+]|1[.)]) +[^ ])""")
    private val RULE_MARK = Regex("""^ {0,3}[-*_]""")
    private val TASK = Regex("""^ {0,3}\[[ xX]] +[^ ]""")

    private class Fence(val mark: String, val depth: Int)

    fun reasons(content: String): List<String> = Reader().apply { content.split('\n').forEach { line(it.replace("\t", "    ").trimEnd()) } }.reasons()

    private class Reader {
        private var task = false
        private var paragraph = false
        private var fence: Fence? = null
        private val boxes = ArrayList<Int>() // A quote has width 0, an item its marker and spacing.

        fun reasons() = listOfNotNull(
            "Markdown checkboxes (`- [ ]`) aren't drawn natively".takeIf { task },
        )

        fun line(line: String) {
            var rest = line
            var inside = 0
            while (inside < boxes.size) {
                rest = enter(boxes[inside], rest) ?: break
                inside++
            }
            fence?.let { if (inside < it.depth) fence = null else return code(it, rest) }
            if (inside < boxes.size) {
                // A paragraph goes on without its quote's or item's marks.
                if (paragraph && rest.isNotEmpty() && !startsBlock(rest) && !ITEM.containsMatchIn(rest)) return
                while (boxes.size > inside) boxes.removeAt(boxes.size - 1)
                paragraph = false
            }
            rest = open(rest)
            if (rest.isEmpty()) { paragraph = false; return }
            val mark = FENCE.find(rest)
            if (mark != null) {
                fence = Fence(mark.groupValues[1].ifEmpty { mark.groupValues[2] }, boxes.size)
            }
            paragraph = mark == null && !isRule(rest) && !HEADING.containsMatchIn(rest) && (paragraph || spaces(rest) < 4)
        }

        /** What's left of [rest] inside the quote or item, or null when it isn't in it. */
        private fun enter(width: Int, rest: String): String? = when {
            width == 0 -> QUOTE.find(rest)?.let { rest.drop(it.value.length) }
            rest.isEmpty() || spaces(rest) >= width -> rest.drop(width)
            else -> null
        }

        private fun code(open: Fence, rest: String) {
            val code = rest.trimStart(' ')
            if (spaces(rest) < 4 && code.length >= open.mark.length && code.all { it == open.mark[0] }) fence = null
        }

        /** Opens the quotes and list items that [line] starts; what's left of it. */
        private fun open(line: String): String {
            var rest = line
            while (rest.isNotEmpty()) {
                val quote = QUOTE.find(rest)
                val item = if (quote != null || isRule(rest) || paragraph && !startsBlock(rest)) null else ITEM.find(rest)
                if (quote == null && item == null) break
                paragraph = false
                val spacing = item?.groupValues?.get(2)?.length ?: 0
                val width = if (item == null) 0 else item.groupValues[1].length + if (spacing in 1..4) spacing else 1
                boxes += width
                rest = rest.drop(quote?.value?.length ?: width)
                if (item != null && TASK.containsMatchIn(rest)) task = true
            }
            return rest
        }

        /** Whether [rest] ends the paragraph above it. */
        private fun startsBlock(rest: String) = STARTS.containsMatchIn(rest) || HEADING.containsMatchIn(rest) || FENCE.containsMatchIn(rest) || isRule(rest)

        /** A rule across the card: three or more of one mark. */
        private fun isRule(rest: String): Boolean {
            val marks = rest.replace(" ", "")
            return RULE_MARK.containsMatchIn(rest) && marks.length >= 3 && marks.all { it == marks[0] }
        }

        private fun spaces(rest: String) = rest.length - rest.trimStart(' ').length
    }
}
