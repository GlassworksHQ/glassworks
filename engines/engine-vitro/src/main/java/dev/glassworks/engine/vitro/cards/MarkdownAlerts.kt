/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import java.util.Locale

/** HA's ha-markdown-element walks the sanitized DOM. Only quotes can turn into alerts, never code examples. */
internal object MarkdownAlerts {
    private val pattern = Regex("""\[!(caution|important|note|tip|warning)](?:\s|\\n)?""", RegexOption.IGNORE_CASE)

    fun marker(text: String): Pair<String, IntRange>? {
        val match = pattern.find(text) ?: return null
        val type = when (match.groupValues[1].lowercase(Locale.ROOT)) {
            "caution" -> "error"
            "warning" -> "warning"
            "tip" -> "success"
            else -> "info"
        }
        return type to match.range
    }

    fun convert(parent: MdNode) {
        for (i in parent.children.indices) {
            val child = parent.children[i]
            if (child.isText) continue
            val alert = if (child.tag == "blockquote") fromQuote(child) else null
            if (alert != null) parent.replaceChild(i, alert)
            convert(alert ?: child)
        }
    }

    private fun fromQuote(quote: MdNode): MdNode? {
        val first = quote.children.firstOrNull { !it.isText }?.children?.firstOrNull() ?: return null
        val (type, range) = marker(first.textContent()) ?: return null
        val alert = MdNode("ha-alert", mapOf("alert-type" to type))
        // HA moves each block's children up one level: list items, the code in a pre, the table in its
        // scrolling wrapper. It drops breaks and empty icons. Keep the author's words (including repetitions),
        // pictures and titled alerts even where HA's textContent filter would lose them (#4571).
        for (block in quote.children) {
            if (block.isText && block.text.isNotBlank()) alert.add(block)
            for (child in block.children) {
                val body = if (child === first) withoutMarker(child, range) else child
                if (hasContent(body)) alert.add(body)
            }
        }
        return alert
    }

    private fun hasContent(node: MdNode): Boolean = when {
        node.isText -> node.text.isNotEmpty()
        node.tag == "img" || node.tag == "ha-alert" -> true
        else -> node.children.any(::hasContent)
    }

    /** The first child can itself be styled. Remove just the marker, even across several inline runs. */
    private fun withoutMarker(first: MdNode, range: IntRange): MdNode {
        var position = 0
        fun copy(node: MdNode): MdNode {
            if (!node.isText) return MdNode(node.tag, node.attrs).also { out -> node.children.forEach { out.add(copy(it)) } }
            val start = maxOf(0, range.first - position)
            val end = minOf(node.text.length, range.last + 1 - position)
            position += node.text.length
            return if (end <= start) node else MdNode(MdNode.TEXT, text = node.text.removeRange(start, end))
        }
        return copy(first)
    }

    // estimate-direction.ts: a non-RTL or empty title forces LTR. An RTL title inherits the page direction.
    private const val LTR = """A-Za-z\u00C0-\u00D6\u00D8-\u00F6\u00F8-\u02B8\u0300-\u0590\u0800-\u1FFF\u200E\u2C00-\uFB1C\uFE00-\uFE6F\uFEFD-\uFFFF"""
    private val rtlTitle = Regex("^[^" + LTR + """]*[\u0591-\u07FF\uFB1D-\uFDFD\uFE70-\uFEFC]""")

    fun inheritsDirection(title: String) = rtlTitle.containsMatchIn(title)

    // 20261223.0's estimate-direction.ts ignores Arabic numerals. The first directional word
    // wins if RTL, otherwise a strict majority of RTL words is required.
    private val digits = Regex("""[\u0660-\u066C\u06F0-\u06F9]""")
    private val space = Regex("""[\s\p{Z}\uFEFF]+""")
    private val ltr = Regex("[$LTR]")

    fun messageRtl(message: String): Boolean {
        var right = 0
        var left = 0
        for (word in space.splitToSequence(digits.replace(message, ""))) {
            if (inheritsDirection(word)) {
                if (left == 0) return true
                right++
            } else if (ltr.containsMatchIn(word)) left++
        }
        return right > left
    }
}
