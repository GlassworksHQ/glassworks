/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.cards.BubblePopUpShape
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** [BubblePopUpShape] against the pop-ups measured on Home Assistant's own frontend (`bubble-pop-up.json`). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BubblePopUpShapeTest {
    private val cases = JSONObject(requireNotNull(javaClass.getResource("bubble-pop-up.json")).readText()).getJSONArray("cases")
        .let { a -> (0 until a.length()).map(a::getJSONObject) }

    private fun near(what: String, ha: JSONArray?, vararg vitro: Float) {
        requireNotNull(ha) { "$what: HA shows none" }
        vitro.forEachIndexed { i, v -> assertEquals("$what [$i]", ha.getDouble(i).toFloat(), v, 0.05f) }
    }

    @Test
    fun everyPartIsWhereHomeAssistantDrawsIt() {
        assertTrue(cases.size > 40)
        for (c in cases) {
            val (w, h) = c.getJSONArray("window").let { it.getInt(0) to it.getInt(1) }
            val raw = c.getJSONObject("config")
            val what = "${c.getString("case")} in ${w}x$h"
            val s = BubblePopUpShape(raw, c.getBoolean("old"), w.toFloat(), h.toFloat(), headerHeight = if (raw.has("card_layout")) 56f else 50f)
            near("$what: the pop-up", c.getJSONArray("popUp"), s.left, s.top, s.popUpWidth, s.popUpHeight)
            near("$what: its content", c.getJSONArray("container"), s.left, s.containerTop, s.popUpWidth, s.containerHeight)
            assertEquals("$what: a header", !c.isNull("header"), s.showsHeader)
            if (s.showsHeader) near("$what: the header", c.getJSONArray("header"), s.headerLeft, s.headerTop, s.headerWidth)
            assertEquals("$what: a close button", !c.isNull("close"), s.showsClose)
            if (s.showsClose) near("$what: the close button", c.getJSONArray("close"), s.closeLeft, s.headerTop)
            // The old format's own card comes first in its stack, with no height, and the stack's gap after it.
            val firstTop = s.containerTop + s.paddingTop + if (c.getBoolean("old")) BubblePopUpShape.CONTENT_GAP else 0f
            near("$what: the first card", c.getJSONArray("firstCard"), s.left + BubblePopUpShape.PADDING, firstTop, s.popUpWidth - 2 * BubblePopUpShape.PADDING)
        }
    }

    @Test
    fun lengthsAreReadAsCssReadsThem() {
        fun px(v: Any?) = BubblePopUpShape.length(v, 1080f, 720f)
        assertEquals(22f, px("22px"))
        assertEquals(72f, px("10vh"))
        assertEquals(-56f, px("-56px"))
        assertEquals(0f, px(0))
        assertEquals("no unit", null, px("22"))
        assertEquals(null, px(null))
        assertEquals(null, px("calc(100vh - 400px)"))
    }

    @Test
    fun rtlMirrorsHeaderCloseButtonAndMobileMargin() {
        val base = JSONObject("""{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#room", "name": "Room"}""")
        // Default RTL: header sits at inline-start (right), close button at inline-end (left).
        val rtlDefault = BubblePopUpShape(base, old = false, width = 1080f, height = 720f, rtl = true)
        assertEquals(rtlDefault.left + 18f, rtlDefault.closeLeft, 0.05f)
        assertEquals(rtlDefault.closeLeft + 50f + 14f, rtlDefault.headerLeft, 0.05f)
        assertEquals(rtlDefault.left + rtlDefault.popUpWidth - 18f, rtlDefault.headerLeft + rtlDefault.headerWidth, 0.05f)

        // buttons_position: left sets order: -1 (inline-start = right in RTL).
        val leftBtn = JSONObject(base.toString()).put("buttons_position", "left")
        val rtlLeftBtn = BubblePopUpShape(leftBtn, old = false, width = 1080f, height = 720f, rtl = true)
        assertEquals(rtlLeftBtn.left + rtlLeftBtn.popUpWidth - 18f - 50f, rtlLeftBtn.closeLeft, 0.05f)
        assertEquals(rtlLeftBtn.left + 18f, rtlLeftBtn.headerLeft, 0.05f)
        assertEquals(rtlLeftBtn.closeLeft - 14f, rtlLeftBtn.headerLeft + rtlLeftBtn.headerWidth, 0.05f)

        // Hidden close button keeps full header width from PADDING to PADDING in RTL too.
        val noClose = JSONObject(base.toString()).put("show_close_button", false)
        val rtlNoClose = BubblePopUpShape(noClose, old = false, width = 1080f, height = 720f, rtl = true)
        assertEquals(rtlNoClose.left + 18f, rtlNoClose.headerLeft, 0.05f)
        assertEquals(rtlNoClose.popUpWidth - 36f, rtlNoClose.headerWidth, 0.05f)

        // Mobile margin uses inset-inline-start: 7px; margin-inline-start: -margin (mirrors shift in RTL).
        val wideMargin = JSONObject(base.toString()).put("margin", "14px")
        assertEquals(-7f, BubblePopUpShape(wideMargin, old = false, width = 400f, height = 800f, rtl = false).left, 0.05f)
        assertEquals(7f, BubblePopUpShape(wideMargin, old = false, width = 400f, height = 800f, rtl = true).left, 0.05f)
    }
}
