/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.CARD_TITLE
import dev.glassworks.engine.vitro.cards.CalendarCardView
import dev.glassworks.engine.vitro.cards.CardHeaderRow
import dev.glassworks.engine.vitro.cards.GlanceCardView
import dev.glassworks.engine.vitro.cards.LogbookCardView
import dev.glassworks.engine.vitro.cards.MarkdownCardView
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.cards.cardHeader
import dev.glassworks.engine.vitro.cards.titleSize
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.junit.Rule

/** A card's title in the size and color a theme gives it (#4480: `--ha-card-header-font-size`, `--ha-card-header-color`), and what's under it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CardTitleSizeTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore().apply { putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Lamp"))) }

    private fun context(vars: Map<String, String>, fontScale: Float = 1f) = testContext(
        activity, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog.parse(JSONObject().put("themes", JSONObject().put("T", JSONObject(vars))).put("default_theme", "T")), true, "T").copy(fontScale = fontScale),
    )

    @Test fun theSizeAsHomeAssistantReadsIt() {
        fun size(vararg vars: Pair<String, String>) = context(mapOf(*vars)).titleSize()
        assertEquals(24f, size(), 0f)
        assertEquals(15f, size("ha-card-header-font-size" to "15px"), 0.001f)
        assertEquals("a rem is Home Assistant's 14 px", 17.5f, size("ha-card-header-font-size" to "1.25rem"), 0.001f)
        assertEquals(25f, size("ha-font-size-2xl" to "25px"), 0.001f)
        assertEquals("the header's own first", 15f, size("ha-card-header-font-size" to "15px", "ha-font-size-2xl" to "25px"), 0.001f)
        assertEquals(20f, size("ha-card-header-font-size" to "var(--big)", "big" to "20px"), 0.001f)
        assertEquals("none", 0f, size("ha-card-header-font-size" to "0"), 0f)
        assertEquals("none", 0f, size("ha-card-header-font-size" to "0px"), 0f)
        assertEquals("as large as it gets", 200f, size("ha-card-header-font-size" to "100000px"), 0f)
        assertEquals("less than none is no size", 24f, size("ha-card-header-font-size" to "-5px"), 0f)
        for (not in listOf("", "banana", "17", "inherit")) assertEquals("\"$not\"", 24f, size("ha-card-header-font-size" to not), 0f)
    }

    private fun row(size: Int, center: Boolean): CardHeaderRow = cardHeader(
        context(mapOf("ha-card-header-font-size" to "${size}px", "ha-card-header-color" to "#123456", "primary-text-color" to "#abcdef")), "What happened", centerLink = center,
    ) {}.apply {
        measure(MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        layout(0, 0, measuredWidth, measuredHeight)
    }

    /** The 24 px arrow beside a small title makes the line taller; the logbook centers the title on it, the graph cards don't. The arrow has the text's color. */
    @Test fun theArrowBesideASmallTitle() {
        assertEquals("24 px of arrow under 20 px of padding", 44, row(16, true).height)
        assertEquals("the title in its middle: 19.2 px of 24", 22, row(16, true).title.top)
        assertEquals("at its top", 20, row(16, false).title.top)
        for (center in listOf(true, false)) {
            assertEquals("the arrow at the top of a line that is as tall as itself", 20, row(16, center).getChildAt(1).top)
            assertEquals(0xFFABCDEF.toInt(), (row(16, center).getChildAt(1) as MdiIconView).tintColor)
        }
    }

    /** Where they were before the arrow's line was reckoned with. */
    @Test fun theArrowBesideATitleOfTheUsualSize() {
        for (center in listOf(true, false)) assertEquals(listOf(20, 25, 49), row(24, center).let { listOf(it.title.top, it.getChildAt(1).top, it.height) })
    }

    /** An icon taller than a small title's line lifts it off the line's middle: 1.2 px at 16 px. */
    @Test fun aSmallTitleBesideItsIcon() {
        fun middles(size: Int): Pair<Float, Float> {
            val ctx = context(mapOf("ha-card-header-font-size" to "${size}px"))
            val v = EntitiesCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"entities","title":"Living","icon":"mdi:sofa","entities":["light.a"]}""")))
            v.measure(MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            v.layout(0, 0, v.measuredWidth, v.measuredHeight)
            val title = views(v).filterIsInstance<TextView>().first { "Living" in it.text }
            val icon = (title.parent as ViewGroup).getChildAt(0)
            return (title.top + title.bottom) / 2f to (icon.top + icon.bottom) / 2f
        }
        val (small, icon) = middles(16)
        assertTrue("$small above $icon", icon - small in 0.5f..2f)
        val (usual, its) = middles(24)
        assertEquals("title centered on its 28.8 px line", 34.4f, usual, 0.5f)
        assertEquals("icon centered half an x-height above the baseline", 37f, its, 0f)
    }

    /** A card_mod template's answer comes once the card is built, and can leave a line out the next time. */
    @Test fun aTemplateSetsTheTitleAndTakesItBack() {
        val cards = mapOf<String, (VitroCardContext, CardConfig) -> CardSurface>(
            """{"type":"entities","title":"Living","icon":"mdi:sofa","show_header_toggle":true,"entities":["light.a"]}""" to { c, config -> EntitiesCardView(c, config) },
            """{"type":"entities","title":"Living","entities":["light.a"]}""" to { c, config -> EntitiesCardView(c, config) },
            """{"type":"glance","title":"Living","entities":["light.a"]}""" to { c, config -> GlanceCardView(c, config) },
            """{"type":"markdown","title":"Living","content":"Bins"}""" to { c, config -> MarkdownCardView(c, config) },
            """{"type":"logbook","title":"Living","entities":["light.a"]}""" to { c, config -> LogbookCardView(c, config) },
            """{"type":"todo-list","title":"Living","entity":"todo.a"}""" to { c, config -> TodoListCardView(c, config) },
            """{"type":"calendar","title":"Living","entities":["calendar.a"]}""" to { c, config -> CalendarCardView(c, config) },
        )
        fun look(v: View): List<Any> {
            v.forceLayout()
            repeat(2) {
                v.measure(MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                v.layout(0, 0, v.measuredWidth, v.measuredHeight)
            }
            val title = views(v).filterIsInstance<TextView>().first { "Living" in it.text }
            val icons = views(v).filterIsInstance<MdiIconView>().filter { it.tag === CARD_TITLE }.map { it.tintColor }
            return listOf(title.textSize, title.currentTextColor, title.height, title.top, v.height, icons)
        }
        for ((json, make) in cards) {
            val config = LovelaceParser.parseCard(JSONObject(json))
            val plain = look(make(context(emptyMap()), config))
            val small = look(make(context(mapOf("ha-card-header-font-size" to "16px", "ha-card-header-color" to "#f7a83b")), config))
            assertNotEquals(json, plain, small)
            val card = make(context(emptyMap()), config)
            assertEquals(json, plain, look(card))
            repeat(2) {
                card.applyStyleCss("ha-card { --ha-card-header-font-size: 16px; --ha-card-header-color: #f7a83b; }")
                assertEquals("$json as one built with it", small, look(card))
                card.applyStyleCss("ha-card { --something: 1; }")
                assertEquals("$json as before", plain, look(card))
            }
        }
    }

    /** A card with a font of its own is built on a copy of its scope: both are the same card's, and one inside it isn't. */
    @Test fun aTemplateReachesACardWithItsOwnFont() {
        val outer = context(emptyMap())
        val own = outer.withFontFamily("monospace")
        assertNotEquals(outer.scope, own.scope)
        val card = MarkdownCardView(own, LovelaceParser.parseCard(JSONObject("""{"type":"markdown","title":"Living","content":"Bins"}""")))
        val title = views(card).filterIsInstance<TextView>().first { "Living" in it.text }
        val before = title.typeface
        for (answer in listOf(16f, 24f, 16f)) {
            card.applyStyleCss(if (answer == 24f) "ha-card { --something: 1; }" else "ha-card { --ha-card-header-font-size: 16px; }")
            assertEquals(answer, title.textSize, 0.001f)
            assertEquals("still in its font", before, title.typeface)
            for (ctx in listOf(own, outer, own.withFontFamily("serif"))) assertEquals(answer, ctx.titleSize(), 0.001f)
            assertEquals("a card inside it", 24f, VitroCardContext(own.session, own.scope.forChild(emptyMap(), null)).titleSize(), 0f)
        }
    }

    /** The header is as tall as what's drawn in it: its icon, or the title at the dashboard's font scale. */
    @Test fun anEntitiesHeaderCountsItsIconAndTheFontScale() {
        fun exact(size: Int?, scale: Float, icon: Boolean): Float {
            val ctx = context(if (size == null) emptyMap() else mapOf("ha-card-header-font-size" to "${size}px"), scale)
            val v = EntitiesCardView(ctx, LovelaceParser.parseCard(JSONObject().put("type", "entities").put("title", "Living").put("entities", org.json.JSONArray(listOf("light.a"))).apply { if (icon) put("icon", "mdi:sofa") }))
            v.measure(MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            v.layout(0, 0, v.measuredWidth, v.measuredHeight)
            val title = views(v).filterIsInstance<TextView>().first { "Living" in it.text }
            val header = title.parent as View
            assertEquals("$size px at $scale, icon $icon: the card counts what it draws", v.height.toFloat(), v.exactHeightPx, 1f)
            return header.height.toFloat()
        }
        assertEquals("the icon's 24 px", 60f, exact(16, 1f, true), 0f)
        assertEquals("the title's 19.2", 55f, exact(16, 1f, false), 0f)
        assertEquals("a theme's px don't grow with the scale", 55f, exact(16, 1.5f, false), 0f)
        assertEquals("Home Assistant's 24 do: 43.2", 79f, exact(null, 1.5f, true), 0f)
        assertEquals("43.2 without an icon", 79f, exact(null, 1.5f, false), 0f)
        assertEquals("as before", 65f, exact(null, 1f, true), 0f)
    }

    @Test fun theSizeFollowsTheCardsVariables() {
        val ctx = context(mapOf("ha-card-header-font-size" to "15px"))
        assertEquals(15f, ctx.titleSize(), 0.001f)
        ctx.scope.cardVars = mapOf("ha-card-header-font-size" to "30px")
        assertEquals("others now", 30f, ctx.titleSize(), 0.001f)
        ctx.scope.cardVars = emptyMap()
        assertEquals("the theme's again", 15f, ctx.titleSize(), 0.001f)
    }

    /** Every card with a title, laid out and drawn at a size no theme should have. */
    @Test fun anOddSizeBreaksNoCard() {
        val case = JSONObject(java.io.File("src/test/parity/corpus/theme-card-title-size.json").readText())
        val states = case.getJSONObject("fixture").getJSONObject("states")
        for (id in states.keys()) {
            val s = states.getJSONObject(id)
            val a = s.getJSONObject("attributes")
            store.putLocal(EntityState(id, s.getString("state"), a.keys().asSequence().filter { !a.isNull(it) }.associateWith { a.get(it) }))
        }
        val view = case.getJSONObject("view_config")
        view.getJSONArray("sections").getJSONObject(0).getJSONArray("cards").put(JSONObject("""{"type":"calendar","title":"Family","entities":["calendar.family"]}"""))
        // A card that throws shows an error card instead.
        val caught = ArrayList<String>()
        VitroFailures.listener = { where, type, e -> caught += "$where $type $e" }
        try {
            draw(view, caught)
        } finally {
            VitroFailures.listener = null
        }
    }

    private fun draw(view: JSONObject, caught: List<String>) {
        for (size in listOf("0", "0px", "-5px", "0.01px", "100000px", "1e30px", "calc(1px * 0)")) {
            val vv = VitroView(activity, store, 0xFF000000.toInt()).apply { useTestSession(haBase = "http://homeassistant.local:8123"); holdFirstBuildForStatesMs = 0 }
            vv.setThemes(ThemeCatalog.parse(JSONObject().put("themes", JSONObject().put("T", JSONObject(mapOf("ha-card-header-font-size" to size)))).put("default_theme", "T").put("default_dark_theme", "T")))
            activity.setContentView(vv)
            vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", org.json.JSONArray().put(view))), null)
            repeat(3) {
                vv.measure(MeasureSpec.makeMeasureSpec(1000, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(1500, MeasureSpec.EXACTLY))
                vv.layout(0, 0, 1000, 1500)
                org.robolectric.shadows.ShadowLooper.idleMainLooper(300, java.util.concurrent.TimeUnit.MILLISECONDS)
            }
            vv.draw(android.graphics.Canvas(android.graphics.Bitmap.createBitmap(1000, 1500, android.graphics.Bitmap.Config.ARGB_8888)))
            assertEquals(size, emptyList<String>(), caught)
            val drawn = mapOf("0" to 0f, "0px" to 0f, "0.01px" to 0.01f, "calc(1px * 0)" to 0f, "100000px" to 200f, "1e30px" to 24f, "-5px" to 24f)[size]
            val titles = views(vv).filterIsInstance<TextView>().filter { it.tag === CARD_TITLE }
            assertTrue("$size: ${titles.size} titles", titles.size >= 6)
            if (drawn != null) for (t in titles) assertEquals("$size: ${t.text}", drawn, t.textSize, 0.001f)
            val cards = views(vv).filterIsInstance<CardSurface>()
            assertEquals("$size: ${cards.map { it.cardType }}", true, cards.size >= 8)
            for (c in cards) assertEquals("$size: ${c.cardType} is ${c.height} px high", true, c.height in 1..3000)
        }
    }

    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()

    private fun card(type: String, vars: Map<String, String>): View {
        val ctx = context(vars)
        val config = LovelaceParser.parseCard(JSONObject(when (type) {
            "entities" -> """{"type":"entities","title":"Living","entities":["light.a"]}"""
            "glance" -> """{"type":"glance","title":"Living","entities":["light.a"]}"""
            else -> """{"type":"markdown","title":"Living","content":"Bins"}"""
        }))
        val v = when (type) { "entities" -> EntitiesCardView(ctx, config); "glance" -> GlanceCardView(ctx, config); else -> MarkdownCardView(ctx, config) }
        v.measure(MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        return v
    }

    @Test fun theCardIsAsTallAsItsTitleMakesIt() {
        for (type in listOf("entities", "glance", "markdown")) {
            val plain = card(type, emptyMap())
            assertEquals(type, 24f, views(plain).filterIsInstance<TextView>().first { "Living" in it.text }.textSize, 0.001f)
            for (size in listOf(14f, 18f, 34f)) {
                val set = card(type, mapOf("ha-card-header-font-size" to "${size}px", "ha-card-header-color" to "#123456"))
                val title = views(set).filterIsInstance<TextView>().first { "Living" in it.text }
                assertEquals("$type at $size", size, title.textSize, 0.001f)
                assertEquals("$type at $size", 0xFF123456.toInt(), title.currentTextColor)
                // One line of 1.2 times the size; the padding round it stays.
                assertEquals("$type at $size", 1.2f * (size - 24f), (set.height - plain.height).toFloat(), 1f)
            }
        }
    }
}
