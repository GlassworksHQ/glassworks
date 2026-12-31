/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.LayoutCardView
import dev.glassworks.engine.vitro.cards.GridGaps
import dev.glassworks.engine.vitro.cards.gapDp
import dev.glassworks.engine.vitro.cards.gridGaps
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LayoutGrids
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.fallbackReason
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** layout-card grids whose route the window and the theme decide (#4437). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1280dp-h800dp-mdpi")
class LayoutGridRouteTest {
    private val web = ArrayList<String>()

    private val cards = """[{"type": "markdown", "content": "Hi", "view_layout": {"grid-area": "b"}}]"""

    private fun view(layout: String, gap: String? = null): VitroView = show("""{"type": "custom:grid-layout", "layout": $layout, "cards": $cards}""", gap)

    /** A view of one card in the theme `mine`; the theme `wide` sets `--my-gap: 2vw`, `narrow` 6px. */
    private fun card(json: String, gap: String? = null): VitroView = show("""{"cards": [$json]}""", gap)

    private fun grid(more: String = "", gap: String = "var(--my-gap)") = """{"type": "custom:layout-card", "layout_type": "custom:grid-layout",
        "layout": {"grid-template-columns": "1fr", "grid-template-areas": "\"b\" \"c\"", "grid-gap": "$gap"}, "cards": $cards$more}"""

    private fun stack(css: String, inner: String, more: String = "") =
        """{"type": "vertical-stack", "card_mod": {"style": ${JSONObject.quote(css)}}, "cards": [$inner]$more}"""

    private fun show(view: String, gap: String?): VitroView {
        val vv = VitroView(Robolectric.buildActivity(Activity::class.java).setup().get(), EntityStore(), Color.BLACK)
        vv.holdFirstBuildForStatesMs = 0
        vv.holdFirstBuildForResourcesMs = 0
        vv.onWebView = { _, decision -> web += decision.reason }
        vv.useTestSession(haBase = "http://192.0.2.1:8123", accessToken = { "" })
        val gaps = listOfNotNull(gap?.let { "mine" to it }, "wide" to "2vw", "narrow" to "6px")
        val themes = gaps.associate { (name, value) -> name to ThemeCatalog.ThemeDefinition(mapOf("my-gap" to value)) }
        val edge = ThemeCatalog.ThemeDefinition(mapOf("ha-card-border-width" to "3px"))
        vv.setThemes(ThemeCatalog("mine", themes = themes + ("edge" to edge)))
        size(vv, 1280)
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [$view]}""")), null)
        shadowOf(Looper.getMainLooper()).idle()
        return vv
    }

    private fun size(vv: VitroView, width: Int, height: Int = 800) {
        vv.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        vv.layout(0, 0, width, height)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private val twoWidths = """{"grid-template-columns": "1fr 1fr", "grid-template-areas": "\"a b\"",
        "mediaquery": {"(max-width: 800px)": {"grid-template-columns": "100%", "grid-template-areas": "\"a\""}}}"""

    @Test fun anAreaOnlyAnotherWidthLacksSendsTheViewAwayAtThatWidth() {
        val vv = view(twoWidths)
        assertEquals(emptyList<String>(), web)
        size(vv, 1000)
        assertEquals("the query doesn't match yet", emptyList<String>(), web)
        size(vv, 700)
        assertEquals(1, web.size)
        assertTrue(web[0], "unknown `grid-area`" in web[0])
        size(vv, 1280)
        assertNull("native again at the next opening", vv.fallbackReason(vv.dashboard!!.views[0]))
    }

    @Test fun theKeyboardDoesntTakeThePageAway() {
        val vv = view(twoWidths.replace("max-width: 800px", "max-height: 500px"))
        var typing = true
        vv.viewport.keyboardOpen = { typing }
        size(vv, 1280, 400)
        assertEquals("the keyboard covers half the page", emptyList<String>(), web)
        typing = false
        size(vv, 1280, 800)
        assertEquals("it closed", emptyList<String>(), web)
        size(vv, 1280, 400)
        assertEquals("the window itself is lower", 1, web.size)
    }

    @Test fun anUnrelatedViewThemeKeepsTheProfilesGapForRoutingAndDrawing() {
        val view = """{"theme":"edge","cards":[${grid()}]}"""
        assertEquals(listOf(12f), drawnGaps(show(view, "12px")))
        assertTrue(web.isEmpty())
        show(view, "2vw")
        assertEquals(1, web.size)
        assertTrue(web.single(), "grid-gap" in web.single())
    }

    @Test fun aThemesGapVitroCantReadSendsTheViewAway() {
        val layout = """{"grid-template-columns": "1fr", "grid-template-areas": "\"b\"", "grid-gap": "var(--my-gap)"}"""
        view(layout, "12px")
        view(layout)
        assertEquals("a length, or no such variable", emptyList<String>(), web)
        view(layout, "2vw")
        assertEquals(listOf("the view `layout.grid-gap` isn't drawn natively: a variable whose value Vitro doesn't read as a length"), web)
    }

    /** The script sets the gaps one after another, so a value another one goes over doesn't matter (#5568). */
    @Test fun aGapAnotherGoesOverDoesntSendTheViewAway() {
        fun gaps(text: String) = """{"cards": [{"type": "custom:layout-card", "layout_type": "custom:grid-layout",
            "layout": {"grid-template-columns": "1fr", "grid-template-areas": "\"b\" \"c\"", $text}, "cards": $cards}]}"""
        val both = """"grid-row-gap": "4px", "grid-column-gap": "4px""""
        assertEquals("both after it", listOf(4f), drawnGaps(show(gaps(""""grid-gap": "var(--my-gap)", $both"""), "2vw")))
        assertEquals("a whole one after it", listOf(6f), drawnGaps(show(gaps(""""grid-row-gap": "var(--my-gap)", "grid-gap": "6px""""), "2vw")))
        val query = """"mediaquery": {"(min-width: 800px)": {$both}}"""
        assertEquals("a query that matches", listOf(4f), drawnGaps(show(gaps(""""grid-gap": "var(--my-gap)", $query"""), "2vw")))
        assertEquals(emptyList<String>(), web)
        show(gaps(""""grid-gap": "var(--my-gap)", ${query.replace("min-width", "max-width")}"""), "2vw")
        show(gaps(""""grid-gap": "var(--my-gap)", "grid-row-gap": "4px""""), "2vw")
        show(gaps("""$both, "grid-gap": "var(--my-gap)""""), "2vw")
        assertEquals("a query that doesn't match, a column gap it still sets, and one after both", 3, web.size)
        assertTrue(web.toString(), web.all { "layout.grid-gap" in it })
    }

    /** Neither layout-card nor a stack reads `theme:` in Home Assistant. */
    @Test fun aThemeOnTheCardOrItsStackIsntRead() {
        val narrow = """, "theme": "narrow""""
        assertEquals("the view's gap", listOf(12f), drawnGaps(card(grid(narrow), "12px")))
        assertEquals("in a stack", listOf(12f), drawnGaps(card(stack(":host {}", grid(), narrow), "12px")))
        for (holder in listOf("stack-in-card", "vertical-stack-in-card", "swipe-card")) {
            card("""{"type": "custom:$holder", "theme": "wide", "cards": [${grid()}]}""", "12px")
        }
        card(grid(""", "theme": "wide""""), "12px")
        assertEquals(emptyList<String>(), web)
        card(grid(narrow), "2vw")
        assertEquals("the view's can't be read", 1, web.size)
    }

    @Test fun aStacksCardModGivesTheGapInsideIt() {
        val vv = card(stack(":host { --my-gap: 16px }", grid()), "2vw")
        assertEquals("the stack's 16px, not the theme's", emptyList<String>(), web)
        assertEquals(listOf(16f), drawnGaps(vv))
        card(stack(":host { --my-gap: 2vw }", grid()), "12px")
        assertEquals(1, web.size)
    }

    @Test fun aTemplateThatSetsTheGapSendsTheViewAway() {
        card(stack(":host { --other: {{ 1 }}px; --my-gap-too: 1px }", grid()), "12px")
        assertEquals("a template of something else", emptyList<String>(), web)
        card(stack(":host { {% if true %} --my-gap: 16px; {% endif %} }", grid()), "12px")
        assertEquals(1, web.size)
        card(stack(":host { --base: {{ 8 }}px }", stack(":host { --my-gap: var(--base) }", grid())), "12px")
        assertEquals("through another variable", 2, web.size)
        card(stack(":host { --{{ 'my-gap' }}: 2vw }", grid()), "12px")
        assertEquals("a template writes the name", 3, web.size)
        card(stack(":host { --other: {{ 'a' }}; color: red }", grid()), "12px")
        card(stack(":host { --{{ 'my-gap' }}: 2vw }", grid(gap = "calc(2px * 3)")), "12px")
        assertEquals("a template of another one's value, or a gap without a variable", 3, web.size)
    }

    private fun drawnGaps(vv: VitroView): List<Float> = ArrayList<Float>().also { out ->
        fun walk(v: View) {
            if (v is LayoutCardView) out += v.gridRowGap
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(vv)
    }

    private fun gap(value: Any, vararg vars: Pair<String, String>) = gridGaps(JSONObject().put("grid-gap", value), mapOf(*vars))
    private fun rowGap(gaps: GridGaps) = gapDp(gaps.rows)
    private fun columnGap(gaps: GridGaps) = gapDp(gaps.columns)

    @Test fun gapsFromTheTheme() {
        assertEquals(12f, rowGap(gap("var(--g)", "g" to "12px")))
        assertEquals(20.4f, rowGap(gap("calc(var(--g) * 1.7)", "g" to "12px"))!!, 0.001f)
        assertEquals(24f, columnGap(gap("calc(var(--g) * 2) var(--h, 24px)", "g" to "4px")))
        assertEquals("two values in one variable", 6f, columnGap(gap("var(--g)", "g" to "4px 6px")))
        assertEquals(14f, rowGap(gap("var(--g)", "g" to "1rem"))!!, 0.001f)
        assertEquals("a variable that isn't there", 0f, rowGap(gap("var(--g)")))
        assertEquals("the number 0", 0f, rowGap(gap(0)))
        assertEquals("less than nothing", 0f, rowGap(gap("calc(4px - 8px)")))
        assertNull(rowGap(gridGaps(JSONObject(), emptyMap())))
    }

    @Test fun gapsVitroDoesntRead() {
        for (text in listOf("2vw", "calc(1px + 2%)", "4px 4px 4px", "min(2px, 3px)", "normal", "calc(2vw + 8px)", "calc(8px + (2ch * 2))")) assertFalse(text, gap(text).read)
        for (text in listOf("0", "8px", "0.5em", "calc(2px * 3)", "calc(2px * 3) 4px", "calc(calc(1rem + .5em) - 2pt)")) assertTrue(text, gap(text).read)
    }

    @Test fun theFirstQueryThatMatchesGivesItsGridKeysOnly() {
        val layout = JSONObject(
            """{"grid-gap": "1px", "margin": "2px", "mediaquery": {"(a)": {"grid-gap": "3px"}, "(b)": {"grid-gap": "4px", "margin": "5px"}, "(c)": {"grid-gap": "6px"}}}""",
        )
        val now = LayoutGrids.now(layout) { it != "(a)" }
        assertEquals("4px", now.getString("grid-gap"))
        assertEquals("2px", now.getString("margin"))
        assertEquals("the layout itself isn't changed", "1px", layout.getString("grid-gap"))
        assertTrue(LayoutGrids.now(layout) { false } === layout)
    }

    @Test fun aMaskedGapOnTheStackUsesTheInnerFallback() {
        for (value in listOf("initial", "var(--unknown)", "var(--my-gap)")) {
            val vv = card(stack(":host { --my-gap: $value; }", grid(gap = "var(--my-gap, 8px)")), "2vw")
            assertEquals(value, emptyList<String>(), web)
            assertEquals(value, listOf(8f), drawnGaps(vv))
        }
    }
}
