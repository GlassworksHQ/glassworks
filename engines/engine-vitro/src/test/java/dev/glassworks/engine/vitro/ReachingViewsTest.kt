/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.ReachingScrollView
import dev.glassworks.engine.vitro.ui.RunsPastSlot
import dev.glassworks.engine.vitro.ui.ViewFooterLayout
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.runsPastSlotChanged
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * What a dashboard view scrolls ends where its last card does (#4240), and that never makes a card taller: a card stretched to a
 * content that was made taller for it would ask for more on every layout.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w480dp-h600dp-mdpi")
class ReachingViewsTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    @After fun close() {
        activity.setContentView(View(activity))
        activity.finish()
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** 100 px high, or as high as its layout makes it. */
    private class Card(activity: Activity) : View(activity), RunsPastSlot {
        override var runsPastSlotPx = 0
            set(v) { field = v; runsPastSlotChanged() }

        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), if (MeasureSpec.getMode(h) == MeasureSpec.EXACTLY) MeasureSpec.getSize(h) else 100)
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun cards(n: Int) = List(n) { """{"type": "button", "name": "$it"}""" }.joinToString()

    private val views = mapOf(
        "masonry" to """{"cards": [${cards(9)}]}""",
        "sidebar" to """{"type": "sidebar", "cards": [${cards(9)}]}""",
        "sections" to """{"type": "sections", "max_columns": 1, "sections": [{"type": "grid", "cards": [${cards(9)}]}]}""",
        "sections with a footer" to """{"type": "sections", "max_columns": 1, "sections": [{"type": "grid", "cards": [${cards(9)}]}], "footer": {"card": {"type": "tile", "entity": "light.a"}}}""",
        "layout-card's grid" to """{"type": "custom:grid-layout", "layout": {"grid-template-columns": "1fr"}, "cards": [${cards(9)}]}""",
        "its grid with rows that share a height" to """{"type": "custom:grid-layout", "layout": {"grid-template-columns": "1fr", "grid-template-rows": "1fr 1fr", "height": "100%"}, "cards": [${cards(2)}]}""",
    )

    @Test fun noCardGrowsWithTheContentAndItSettles() {
        for ((name, view) in views) {
            val vv = VitroView(activity, EntityStore(), Color.BLACK).apply {
                holdFirstBuildForStatesMs = 0
                useTestSession(accessToken = { FakeHaServer.TOKEN })
                testCards = { config, _ -> if (config.type == "button") Card(activity) else null }
                setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [$view]}""")), null)
            }
            activity.setContentView(FrameLayout(activity).apply { addView(vv, FrameLayout.LayoutParams(480, 600)) })
            fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
            idle(800)
            val scroll = all(vv).filterIsInstance<ReachingScrollView>().single { it.isShown }
            val content = scroll.getChildAt(0)
            val cards = all(vv).filterIsInstance<Card>().filter { it.isShown }
            fun top(v: View): Int = generateSequence(v) { it.parent as? View }.takeWhile { it !== content }.sumOf { it.top }
            fun boxes() = cards.map { top(it) to it.height }
            assertTrue("$name: its cards are there", cards.size >= 2)
            val before = boxes()
            val high = content.height
            val last = cards.maxBy { top(it) + it.height }
            val footer = all(vv).filterIsInstance<ViewFooterLayout>().singleOrNull { it.isShown }
            fun footerEnd() = footer?.let { top(it) + it.height + it.translationY.toInt() }
            assertEquals("$name: a footer or none", name.endsWith("footer"), footer != null)
            var layouts = 0
            vv.viewTreeObserver.addOnGlobalLayoutListener { layouts++ }

            last.runsPastSlotPx = 900
            idle(500)
            assertEquals("$name: ends with its card", top(last) + last.height + 900, content.height)
            assertEquals("$name: every card is where it was, as high as it was", before, boxes())
            scroll.scrollTo(0, 5000)
            // Scrolled on past the view's own end, a sticky footer stands still there, and the card goes on under it.
            if (footer != null) assertEquals("$name: its footer stands where the view's own parts end", high, footerEnd())
            val settled = layouts
            assertTrue("$name: in a few layouts, not $settled", settled in 1..4)
            idle(3_000)
            assertEquals("$name: and none after", settled, layouts)
            assertFalse("$name: none asked for", scroll.isLayoutRequested || content.isLayoutRequested)

            last.runsPastSlotPx = 0
            idle(500)
            assertEquals("$name: back as it was", high, content.height)
            assertEquals(name, before, boxes())
        }
    }
}
