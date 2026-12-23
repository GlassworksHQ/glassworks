/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.cards.MdHtml
import dev.glassworks.engine.vitro.cards.MdNode
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Markdown against what `marked` 18.2.1 makes of it with Home Assistant's options (`gfm`, `breaks`): nested emphasis (#3867)
 * and which lists are spaced out (#3870). Compared as the trees the card draws. The answers are `marked`'s own.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MarkdownMarkedOracleTest {
    private val oracle by lazy {
        JSONObject(javaClass.getResourceAsStream("/dev/glassworks/engine/vitro/markdown/marked-oracle.json")!!.use { it.readBytes().toString(Charsets.UTF_8) })
    }

    /** A node's tags, attributes and text, without the blanks between blocks. */
    private fun shape(n: MdNode): String {
        if (n.isText) return n.text
        val inside = n.children.map { if (it.isText && n.tag in BLOCKS) it.text.trim('\n') else shape(it) }
            .filterNot { it.isBlank() && n.tag in BLOCKS }.joinToString("")
        return "<" + n.tag + n.attrs.toSortedMap().entries.joinToString("") { " ${it.key}=${it.value}" } + ">" + inside.trim() + "</>"
    }

    private fun check(pairs: JSONArray, atLeast: Int) {
        assertTrue("texts checked", pairs.length() >= atLeast)
        val wrong = (0 until pairs.length()).map(pairs::getJSONArray).mapNotNull { p ->
            val want = shape(MdHtml.parse(p.getString(1)))
            val ours = shape(MdHtml.fromMarkdown(p.getString(0)))
            if (want == ours) null else "${JSONObject.quote(p.getString(0))}\n  marked $want\n  ours   $ours"
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    @Test fun emphasisPairsAsMarkedPairsIt() = check(oracle.getJSONArray("emphasis"), 45)

    @Test fun onlyAnItemsOwnBlankLineSpacesOutItsList() = check(oracle.getJSONArray("lists"), 12)

    private companion object {
        val BLOCKS = setOf("ha-markdown-element", "ul", "ol", "li", "blockquote")
    }
}
