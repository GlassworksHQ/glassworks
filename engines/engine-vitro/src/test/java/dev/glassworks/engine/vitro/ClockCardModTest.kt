/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ClockCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MarginCardFrame
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.Date
import kotlin.math.roundToInt

/** card-mod on the clock at every panel's density: the date's `text-align` (#5377) and the card's margin (#5378). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ClockCardModTest {
    @After
    fun unfreeze() = VitroClock.reset()

    private fun densities(check: (Activity) -> Unit) {
        VitroClock.freeze(NOW)
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("w1080dp-h720dp-land-${dpi}dpi")
            val activity = Robolectric.buildActivity(Activity::class.java).setup()
            try {
                check(activity.get())
            } finally {
                activity.pause().stop().destroy()
            }
        }
    }

    private fun views(v: View): List<View> =
        listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()

    /** The lines of the date of a clock [size] with [css] in its own sheet: what's left and right of each text in its line. */
    private fun space(activity: Activity, size: String, css: String, date: String, widthCss: Int, rtl: Boolean): List<Pair<Float, Float>> {
        if (rtl) activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        val dp = activity.resources.displayMetrics.density
        val style = JSONObject().put("hui-clock-card-digital$", css)
        val raw = JSONObject("""{"type": "clock", "clock_size": "$size", "time_format": "24", "date_format": $date}""")
            .put("card_mod", JSONObject().put("style", style))
        val card = ClockCardView(testContext(activity, EntityStore()), LovelaceParser.parseCard(raw))
        val holder = FrameLayout(activity).apply {
            if (rtl) layoutDirection = View.LAYOUT_DIRECTION_RTL
            addView(card, FrameLayout.LayoutParams((widthCss * dp).roundToInt(), (160 * dp).roundToInt()))
        }
        activity.setContentView(holder)
        card.renderAt(Date(NOW))
        ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS)
        return card.renderedDate.split('\n').map { text ->
            val tv = views(card).filterIsInstance<TextView>().single { it.text.toString() == text }
            (tv.parent as dev.glassworks.engine.vitro.ui.HoldsStill).holdStill()
            val x = tv.left + tv.translationX
            x to (tv.parent as View).width - x - tv.width
        }
    }

    @Test
    fun theDateGoesWhereCardModAlignsIt() = densities { activity ->
        val cases = listOf(
            "" to "center",
            "div.date { text-align: left; }" to "left",
            // As specific as Home Assistant's own `.date`, whose sheet comes after card-mod's.
            ".date { text-align: left; }" to "center",
            "div.date { text-align: right; }" to "right",
            "div.date { text-align: start; }" to "start",
            "div.date { text-align: justify; }" to "start",
            ".date-container .date { text-align: end; }" to "end",
            // The line inherits it, and its own comes after.
            "div.date { text-align: left; } .date-line { text-align: right; }" to "right",
            "ha-marquee-text { text-align: end; }" to "end",
            ".date-container { text-align: left; }" to "center",
        )
        val twoLines = """["weekday-long", "separator-new-line", "month-long", "day-numeric"]"""
        for (rtl in listOf(false, true)) for (size in listOf("small", "medium", "large")) for ((css, at) in cases) {
            val side = when (at) { "start" -> if (rtl) "right" else "left"; "end" -> if (rtl) "left" else "right"; else -> at }
            val lines = space(activity, size, css, twoLines, 420, rtl)
            assertEquals(2, lines.size)
            for ((left, right) in lines) {
                val what = "${activity.resources.displayMetrics.densityDpi} dpi, $size, rtl $rtl, `$css`: $left left, $right right"
                assertTrue(what, left + right > 20)
                // A text view is up to a px wider than its text, on top of the fraction it's moved by.
                when (side) {
                    "left" -> assertEquals(what, 0f, left, 0f)
                    "right" -> assertEquals(what, 0f, right, 1.01f)
                    else -> assertEquals(what, left, right, 1.01f)
                }
            }
        }
    }

    @Test
    fun aDateTooLongForItsCardStartsAtItsStartWhateverItsAlignment() = densities { activity ->
        for (rtl in listOf(false, true)) for (align in listOf("left", "right", "center", "end")) {
            val (left, right) = space(activity, "large", "div.date { text-align: $align; }", "\"long\"", 120, rtl).single()
            assertEquals("$align, rtl $rtl: $left left, $right right", 0f, if (rtl) right else left, 1.01f)
            assertTrue("$align, rtl $rtl: cut at its end, $left left, $right right", (if (rtl) left else right) < -20)
        }
    }

    private fun dashboard(activity: Activity, view: String): VitroView {
        val v = VitroView(activity, EntityStore(), 0xFF000000.toInt()).apply { holdFirstBuildForStatesMs = 0; useTestSession() }
        v.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [$view]}""")), null)
        ShadowLooper.idleMainLooper()
        val m = activity.resources.displayMetrics
        repeat(2) {
            v.measure(MeasureSpec.makeMeasureSpec(m.widthPixels, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(m.heightPixels, MeasureSpec.EXACTLY))
            v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        }
        return v
    }

    private fun clock(size: String, margin: String, more: String = "") =
        """{"type": "clock", "clock_size": "$size", "time_format": "12", "date_format": "short"$more, "card_mod": {"style": "ha-card { margin: $margin; }"}}"""

    /** Each clock with a margin: its slot, the card's top in it, and its height. */
    private fun slots(v: VitroView): List<Triple<Int, Int, Int>> = views(v).filterIsInstance<ClockCardView>().mapNotNull { card ->
        generateSequence(card.parent as? View) { it.parent as? View }.takeWhile { it !is VitroView }.filterIsInstance<MarginCardFrame>().firstOrNull()
            ?.let { Triple(it.height, card.top, card.height) }
    }

    private fun section(vararg cards: String) = """{"type": "sections", "sections": [{"type": "grid", "cards": [${cards.joinToString()}]}]}"""

    @Test
    fun inASectionTheCardKeepsItsWholeCellAndTheMarginMovesItDown() = densities { activity ->
        val dp = activity.resources.displayMetrics.density
        for (size in listOf("small", "medium", "large")) for (rows in listOf("", ", \"grid_options\": {\"rows\": \"auto\"}", ", \"grid_options\": {\"rows\": 4}")) {
            for ((margin, top, sides) in listOf(Triple("24px 0 0", 24f, 24f), Triple("12px 8px 6px", 12f, 18f))) {
                val what = "${activity.resources.displayMetrics.densityDpi} dpi, $size, `$margin`$rows"
                val (cell, y, height) = slots(dashboard(activity, section(clock(size, margin, rows)))).single()
                assertEquals(what, (top * dp).roundToInt(), y)
                assertEquals("$what: as tall as the cell", cell, height)
                if ("auto" in rows) {
                    // The row that fits its card is the card's own height and its margins.
                    val own = slots(dashboard(activity, """{"cards": [${clock(size, margin, rows)}]}""")).single()
                    assertEquals(what, own.third + (sides * dp).roundToInt(), cell, 1)
                }
            }
        }
    }

    @Test
    fun aStackThatStretchesItsCardsDoesTheSame() = densities { activity ->
        val m = clock("medium", "24px 0 0")
        val tall = """{"type": "clock", "clock_size": "large", "title": "Hall"}"""
        val top = (24 * activity.resources.displayMetrics.density).roundToInt()
        fun slot(card: String, inSection: Boolean) = slots(dashboard(activity, if (inSection) section(card) else """{"cards": [$card]}""")).single()
        for (inSection in listOf(true, false)) {
            for (stack in listOf(
                """{"type": "horizontal-stack", "cards": [$m, $tall]}""",
                """{"type": "horizontal-stack", "cards": [$m]}""",
                """{"type": "grid", "columns": 2, "square": false, "cards": [$m, $tall]}""",
                """{"type": "grid", "columns": 3, "cards": [$m]}""",
            ) + if (inSection) listOf("""{"type": "vertical-stack", "cards": [$m, $tall]}""") else emptyList()) {
                val (cell, y, height) = slot(stack, inSection)
                assertEquals("$stack, in a section $inSection", listOf(top, cell), listOf(y, height))
            }
        }
        // Nothing gives these a height: the card is as tall as what's in it.
        for (card in listOf(m, """{"type": "vertical-stack", "cards": [$m, $tall]}""")) {
            val (cell, y, height) = slot(card, false)
            assertEquals("$card, in masonry", listOf(top, cell - top), listOf(y, height))
        }
    }

    @Test
    fun aHeightOfItsOwnAndAPinnedCardKeepTheirs() = densities { activity ->
        val auto = """{"type": "clock", "clock_size": "medium", "grid_options": {"rows": 4}, "card_mod": {"style": "ha-card { margin-top: 24px; height: auto !important; }"}}"""
        val (cell, _, height) = slots(dashboard(activity, section(auto))).single()
        assertTrue("$height of $cell", height < cell)
    }

    // An int with a px of rounding: each edge of a cell lands on a whole px.
    private fun assertEquals(what: String, expected: Int, actual: Int, delta: Int) =
        assertTrue("$what: $expected but was $actual", kotlin.math.abs(expected - actual) <= delta)

    private companion object {
        /** 2026-11-12 10:08 UTC, a Thursday. */
        const val NOW = 1794478080000L
    }
}
