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
import dev.glassworks.engine.vitro.ui.ReachingScrollView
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
        activity.setContentView(v)
        ShadowLooper.idleMainLooper()
        repeat(2) { layOut(v) }
        return v
    }

    private fun layOut(v: View) {
        val m = v.resources.displayMetrics
        v.measure(MeasureSpec.makeMeasureSpec(m.widthPixels, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(m.heightPixels, MeasureSpec.EXACTLY))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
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

    /** Each of these was drawn on Home Assistant's own page in GeckoView, frontend 20261125.7 (#5378). */
    @Test
    fun theCardKeepsItsSlotsHeightOnlyWhereHomeAssistantHasOne() = densities { activity ->
        val m = clock("medium", "24px 0 0")
        val tall = """{"type": "clock", "clock_size": "large", "title": "Hall"}"""
        val always = """[{"condition": "screen", "media_query": "(min-width: 1px)"}]"""
        val hides = m.dropLast(1) + """, "visibility": $always}"""
        fun conditional(card: String) = """{"type": "conditional", "conditions": $always, "card": $card}"""
        fun stack(type: String, vararg cards: String) = """{"type": "$type-stack", "cards": [${cards.joinToString()}]}"""
        fun grid(vararg cards: String) = """{"type": "grid", "columns": 2, "square": false, "cards": [${cards.joinToString()}]}"""
        val everywhere = listOf(
            stack("horizontal", m, tall), stack("horizontal", m), grid(m, tall), """{"type": "grid", "columns": 3, "cards": [$m]}""",
            stack("horizontal", conditional(m), tall), stack("horizontal", conditional(hides), tall), stack("horizontal", stack("horizontal", m), tall),
            stack("vertical", stack("horizontal", m, tall)), grid(stack("vertical", m), tall), grid(stack("vertical", conditional(hides)), tall),
            """{"type": "horizontal-stack", "title": "Hall", "cards": [$m, $tall]}""",
        )
        // In masonry these have no height but their cards'. A vertical stack's own `height: 100%` keeps a row from stretching it.
        val inSections = listOf(
            conditional(m), conditional(hides), stack("vertical", m, tall), stack("vertical", conditional(m), tall), stack("vertical", conditional(hides), tall),
            stack("vertical", stack("vertical", m), tall), stack("horizontal", stack("vertical", m), tall), stack("horizontal", stack("vertical", conditional(m)), tall),
            """{"type": "vertical-stack", "title": "Hall", "cards": [$m]}""",
        )
        val top = (24 * activity.resources.displayMetrics.density).roundToInt()
        fun check(card: String, inSection: Boolean, whole: Boolean) {
            val (slot, y, height) = slots(dashboard(activity, if (inSection) section(card) else """{"cards": [$card]}""")).single()
            assertEquals("${activity.resources.displayMetrics.densityDpi} dpi, in a section $inSection: $card", listOf(top, if (whole) slot else slot - top), listOf(y, height))
        }
        // One card in a row taller than it: Home Assistant's row stretches it all the same.
        val alone = stack("horizontal", m).dropLast(1) + """, "grid_options": {"rows": 5}}"""
        assertTrue("taller than its content", slots(dashboard(activity, section(alone))).single().first > 2 * slots(dashboard(activity, """{"cards": [$m]}""")).single().first)
        check(alone, inSection = true, whole = true)
        for (card in everywhere) for (inSection in listOf(true, false)) check(card, inSection, whole = true)
        for (card in inSections) for (inSection in listOf(true, false)) check(card, inSection, whole = inSection)
        check(m, inSection = false, whole = false)
    }

    /** In masonry the last card of a column runs past the column's end: its lower part was cut off there. */
    @Test
    fun nothingCutsAClockThatRunsPastItsSlot() = densities { activity ->
        val m = clock("medium", "80px 0 0")
        val tall = """{"type": "clock", "clock_size": "large", "title": "Hall"}"""
        for (type in listOf("horizontal-stack", "grid")) {
            val v = dashboard(activity, """{"cards": [{"type": "$type", "columns": 2, "square": false, "cards": [$m, $tall]}]}""")
            val frame = views(v).filterIsInstance<MarginCardFrame>().single()
            assertTrue("it runs past", frame.inner.bottom > frame.height)
            val cutting = generateSequence(frame as View) { it.parent as? View }.takeWhile { it !is VitroView }
                .filterIsInstance<ViewGroup>().filter { it.clipChildren }.map { it.javaClass.simpleName }.toList()
            assertEquals(type, emptyList<String>(), cutting)
        }
    }

    /** Home Assistant's page: 1512 px with 24 px of padding at its end, 1512 with a 24 px margin over the last card, 1568 with 80. */
    @Test
    fun thePageScrollsOnToTheEndOfAClockPushedPastIt() = densities { activity ->
        val dp = activity.resources.displayMetrics.density
        val filler = """{"type": "clock", "clock_size": "large", "grid_options": {"rows": 4}}"""
        fun page(margin: String): Pair<Int, Int> {
            val last = clock("medium", margin, ", \"grid_options\": {\"rows\": 3}")
            val v = dashboard(activity, section(filler, filler, filler, filler, last))
            ShadowLooper.idleMainLooper()
            layOut(v)
            val content = views(v).filterIsInstance<ReachingScrollView>().single { it.isShown }.getChildAt(0)
            val card = views(v).filterIsInstance<ClockCardView>().last()
            var end = card.height
            var p: View = card
            while (p !== content) { end += p.top; p = p.parent as View }
            return content.height to end
        }
        val (plain, slotEnd) = page("0")
        val padding = plain - slotEnd
        for (margin in listOf(8, 24, 80, 160)) {
            val (height, end) = page("${margin}px 0 0")
            assertEquals("$margin px", slotEnd + (margin * dp).roundToInt(), end)
            assertEquals("$margin px over $padding px of padding", maxOf(plain, end), height)
        }
        assertEquals("a margin below the card moves nothing", plain, page("0 0 80px").first)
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
