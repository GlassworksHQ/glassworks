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
import dev.glassworks.engine.vitro.cards.columnGap
import dev.glassworks.engine.vitro.cards.gapText
import dev.glassworks.engine.vitro.cards.readsGap
import dev.glassworks.engine.vitro.cards.rowGap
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

    /** A view of one card, in the theme `mine`; a theme `wide` sets `--my-gap: 2vw`, `narrow` 6px. */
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
        vv.setThemes(ThemeCatalog("mine", themes = gaps.associate { (name, value) -> name to ThemeCatalog.ThemeDefinition(mapOf("my-gap" to value)) }))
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

    @Test fun aThemesGapVitroCantReadSendsTheViewAway() {
        val layout = """{"grid-template-columns": "1fr", "grid-template-areas": "\"b\"", "grid-gap": "var(--my-gap)"}"""
        view(layout, "12px")
        view(layout)
        assertEquals("a length, or no such variable", emptyList<String>(), web)
        view(layout, "2vw")
        assertEquals(listOf("the view `layout.grid-gap` isn't drawn natively: a variable whose value Vitro doesn't read as a length"), web)
    }

    @Test fun theCardsOwnThemeGivesItsGap() {
        card(grid(""", "theme": "narrow""""), "2vw")
        assertEquals("the view's own can't be read, the card's can", emptyList<String>(), web)
        card(grid(""", "theme": "wide""""), "12px")
        assertEquals(1, web.size)
        card(stack(":host { --my-gap: 16px }", grid(""", "theme": "wide"""")), "12px")
        assertEquals("the theme is set on the card itself, inside the stack", 2, web.size)
        card(stack(":host { --my-gap: 16px }", grid(), """, "theme": "wide""""), "12px")
        assertEquals("the stack's card_mod is inside its theme", 2, web.size)
    }

    @Test fun aStacksCardModGivesTheGapInsideIt() {
        val vv = card(stack(":host { --my-gap: 16px }", grid()), "2vw")
        assertEquals("the stack's 16px, not the theme's", emptyList<String>(), web)
        assertEquals(listOf(16f), drawnGaps(vv))
        assertEquals("the card's own theme", listOf(6f), drawnGaps(card(stack(":host { --my-gap: 16px }", grid(""", "theme": "narrow"""")))))
        assertEquals(emptyList<String>(), web)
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
    }

    private fun drawnGaps(vv: VitroView): List<Float> = ArrayList<Float>().also { out ->
        fun walk(v: View) {
            if (v is LayoutCardView) out += v.gridRowGap
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(vv)
    }

    private fun gap(value: Any, vararg vars: Pair<String, String>) = gapText(JSONObject().put("grid-gap", value), mapOf(*vars))

    @Test fun gapsFromTheTheme() {
        assertEquals(12f, rowGap(gap("var(--g)", "g" to "12px")))
        assertEquals(20.4f, rowGap(gap("calc(var(--g) * 1.7)", "g" to "12px"))!!, 0.001f)
        assertEquals(24f, columnGap(gap("calc(var(--g) * 2) var(--h, 24px)", "g" to "4px")))
        assertEquals("two values in one variable", 6f, columnGap(gap("var(--g)", "g" to "4px 6px")))
        assertEquals(14f, rowGap(gap("var(--g)", "g" to "1rem"))!!, 0.001f)
        assertEquals("a variable that isn't there", 0f, rowGap(gap("var(--g)")))
        assertEquals("the number 0", 0f, rowGap(gap(0)))
        assertEquals("less than nothing", 0f, rowGap(gap("calc(4px - 8px)")))
        assertNull(rowGap(null))
    }

    @Test fun gapsVitroDoesntRead() {
        for (text in listOf("2vw", "calc(1px + 2%)", "4px 4px 4px", "min(2px, 3px)", "normal")) assertFalse(text, readsGap(text))
        for (text in listOf("0", "8px", "0.5em", "calc(2px * 3)", "calc(2px * 3) 4px")) assertTrue(text, readsGap(text))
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
}
