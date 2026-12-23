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
}
