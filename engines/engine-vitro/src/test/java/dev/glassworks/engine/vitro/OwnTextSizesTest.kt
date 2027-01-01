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
import dev.glassworks.engine.vitro.cards.CustomButtonCardView
import dev.glassworks.engine.vitro.cards.LayoutCardView
import dev.glassworks.engine.vitro.cards.MushroomSizes
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.model.LovelaceResourceList
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.theme.cardEm
import dev.glassworks.engine.vitro.theme.withCardEm
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.SidebarRows
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.borderSurface
import dev.glassworks.engine.vitro.ui.buildCard
import dev.glassworks.engine.vitro.ui.cardMargin
import dev.glassworks.engine.vitro.ui.effectiveTheme
import dev.glassworks.engine.vitro.ui.renderView
import dev.glassworks.engine.vitro.ui.surfaceCorners
import dev.glassworks.engine.vitro.ui.viewTheme
import dev.glassworks.engine.vitro.ui.withCardShape
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** Custom cards with text sizes of their own don't follow the page's, and what follows it does by either variable (#5527). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w800dp-h800dp-mdpi")
class OwnTextSizesTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore().apply {
        putLocal(EntityState("light.hall", "on", mapOf("friendly_name" to "Hall")))
        putLocal(EntityState("sensor.power", "42", mapOf("friendly_name" to "Power", "unit_of_measurement" to "%")))
        putLocal(EntityState("weather.home", "sunny", mapOf("friendly_name" to "Home", "temperature" to 12, "temperature_unit" to "°C")))
    }

    private fun theme(vararg vars: Pair<String, String>) = ThemeResolver.resolve(
        ThemeCatalog.parse(JSONObject().put("themes", JSONObject().put("T", JSONObject(mapOf(*vars, "a" to "b"))))), dark = true, overrideTheme = "T",
    )

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())

    private fun surfaceCard(config: String, t: dev.glassworks.engine.vitro.theme.ResolvedTheme): CardSurface {
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        val session = vv.useTestSession()
        val view = vv.buildCard(LovelaceParser.parseCard(JSONObject(config)), testContext(activity, store, theme = t, session = session), false)
        activity.setContentView(view)
        ShadowLooper.idleMainLooper()
        return all(view).filterIsInstance<CardSurface>().first()
    }

    /** Each text of the card and its size, as the dashboard builds it. */
    private fun sizes(config: String, vararg vars: Pair<String, String>): List<Pair<String, Float>> {
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        val session = vv.useTestSession()
        val card = vv.buildCard(LovelaceParser.parseCard(JSONObject(config)), testContext(activity, store, theme = theme(*vars), session = session), false)
        activity.setContentView(card)
        ShadowLooper.idleMainLooper()
        card.measure(MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        return all(card).filterIsInstance<TextView>().filter { it.text.isNotEmpty() }.map { it.text.toString() to Math.round(it.textSize * 100) / 100f }
    }

    @Test fun aCardWithItsOwnSizesKeepsThem() {
        for (config in listOf(
            """{"type":"custom:bubble-card","card_type":"button","entity":"light.hall","name":"Hall","show_state":true}""",
            """{"type":"custom:bubble-card","card_type":"separator","name":"Lights","icon":"mdi:lamp"}""",
            """{"type":"custom:button-card","entity":"light.hall","name":"Hall","show_state":true}""",
            """{"type":"custom:mushroom-light-card","entity":"light.hall"}""",
            """{"type":"custom:mushroom-title-card","title":"Home","subtitle":"Sweet"}""",
            """{"type":"custom:clock-weather-card","entity":"weather.home"}""",
            """{"type":"custom:mini-graph-card","entities":["sensor.power"],"name":"Power"}""",
        )) {
            val own = sizes(config)
            assertTrue("$config has texts", own.isNotEmpty())
            assertEquals(config, own, sizes(config, "ha-font-size-m" to "20px"))
            assertEquals(config, own, sizes(config, "ha-font-size-scale" to "1.25"))
            val larger = sizes(config, "vitro-font-scale" to "1.5")
            assertEquals("Vitro's own multiplier: $config", own.map { it.first }, larger.map { it.first })
            for ((a, b) in own.zip(larger)) assertEquals("Vitro's own multiplier: $config", a.second * 1.5f, b.second, 0.05f)
        }
    }

    /** Its two lines are Home Assistant's `ha-tile-info`, not Mushroom's own. */
    @Test fun mushroomsTemplateCardFollowsThePage() {
        val config = """{"type":"custom:mushroom-template-card","entity":"light.hall","primary":"Hall","secondary":"Bright","icon":"mdi:lamp"}"""
        for ((vars, lines) in listOf(
            ("a" to "b") to listOf("Hall" to 14f, "Bright" to 12f),
            ("ha-font-size-m" to "20px") to listOf("Hall" to 20f, "Bright" to 12f),
            ("ha-font-size-scale" to "1.25") to listOf("Hall" to 17.5f, "Bright" to 15f),
        )) assertEquals("$vars", lines, sizes(config, vars))
        val page = theme("ha-font-size-m" to "20px")
        assertSame(page, page.sizedFor("custom:mushroom-template-card"))
    }

    /** A Bubble Card pop-up has other cards in it. */
    @Test fun aCardInsideOneFollowsThePageAgain() {
        for ((vars, scale) in listOf(("ha-font-size-m" to "20px") to 20f / 14f, ("ha-font-size-scale" to "1.25") to 1.25f)) {
            val page = theme(vars)
            val own = page.sizedFor("custom:bubble-card")
            assertEquals("$vars", 1f, own.fontScale, 0.001f)
            assertEquals("$vars", scale, own.sizedFor("tile").fontScale, 0.001f)
            assertSame("the page's own theme stays as it is", page, page.sizedFor("tile"))
            assertSame("one for all such cards", own, page.sizedFor("custom:mushroom-light-card"))
        }
        val plain = theme()
        assertSame("nothing set: no other theme", plain, plain.sizedFor("custom:bubble-card"))
    }

    /** The dashboard with a page theme that sets [vars], [cards] on it, and a theme "Card" that only sets a color. */
    private fun page(vars: Pair<String, String>, cards: String, view: String = ""): VitroView {
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.useTestSession()
        val themes = JSONObject().put("Page", JSONObject(mapOf(vars))).put("Card", JSONObject("""{"primary-color":"#aa3355"}"""))
        vv.setThemes(ThemeCatalog.parse(JSONObject().put("themes", themes)))
        vv.setUserTheme("Page", true)
        vv.resourcesList = LovelaceResourceList(listOf(LovelaceResource("/hacsfiles/Bubble-Card/bubble-card.js", "module")), bubbleModules = false)
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"path":"home"$view,"cards":[$cards]}]}""")), "home")
        activity.setContentView(vv)
        settle(vv)
        return vv
    }

    private fun settle(vv: VitroView) = repeat(3) {
        ShadowLooper.idleMainLooper(200, java.util.concurrent.TimeUnit.MILLISECONDS)
        vv.measure(MeasureSpec.makeMeasureSpec(800, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(800, MeasureSpec.EXACTLY))
        vv.layout(0, 0, 800, 800)
    }

    private fun sizeOf(root: View, text: String) = all(root).filterIsInstance<TextView>().first { it.text.toString() == text }.textSize

    /** A card's or a view's own theme has Home Assistant's own sizes in it, `calc(14px * 1.25)` ([ElementThemes]). */
    @Test fun aThemeOnACardOrAViewKeepsThePagesScale() {
        val card = """{"type":"entity","entity":"sensor.power","theme":"Card"}"""
        for ((vars, scale) in listOf(("ha-font-size-scale" to "1.25") to 1.25f, ("ha-font-size-m" to "20px") to 20f / 14f)) {
            val onCard = page(vars, card)
            val config = onCard.dashboard!!.views[0].cards.single()
            val ctx = onCard.cardContext(onCard.viewTheme(onCard.dashboard!!.views[0]), 0)!!
            // The stock size a theme brings replaces a size of the page's, as in Home Assistant, but not its scale.
            val expected = if (vars.first == "ha-font-size-m") 1f else scale
            assertEquals("$vars, a card's", expected, onCard.effectiveTheme(config, ctx).fontScale, 0.001f)
            val onView = page(vars, card, view = ",\"theme\":\"Card\"")
            assertEquals("$vars, a view's", expected, onView.viewTheme(onView.dashboard!!.views[0]).fontScale, 0.001f)
        }
    }

    /** Its header is the Bubble button it looks like, and its cards are the dashboard's. */
    @Test fun aBubblePopUpsHeaderKeepsItsSizeAndTheCardsInItFollowThePage() {
        val popUp = """{"type":"custom:bubble-card","card_type":"pop-up","hash":"#kitchen","name":"Kitchen","cards":[{"type":"tile","entity":"light.hall","name":"Inside"}]}"""
        for ((vars, m) in listOf(("a" to "b") to 14f, ("ha-font-size-m" to "20px") to 20f, ("ha-font-size-scale" to "1.25") to 17.5f)) {
            val vv = page(vars, popUp)
            vv.popUps.follow(vv.dashboard!!.views[0], "https://ha.example/lovelace/home#kitchen")
            settle(vv)
            val sheet = vv.popUps.sheet!!
            assertEquals("$vars: the header", 14f, sizeOf(sheet.header!!, "Kitchen"), 0.05f)
            assertEquals("$vars: a card in it", m, sizeOf(sheet, "Inside"), 0.05f)
        }
    }

    /** An `em` in a variable is worked out where it's used: on `ha-card`, whose text is the page's. */
    @Test fun anEmOnACardsCornersIsThePages() {
        for (type in listOf("\"custom:bubble-card\",\"card_type\":\"button\"", "\"custom:mushroom-light-card\"", "\"tile\"")) {
            val config = """{"type":$type,"entity":"light.hall","card_mod":{"style":"ha-card { border-radius: 2em; }"}}"""
            for ((vars, m) in listOf(("a" to "b") to 14f, ("ha-font-size-m" to "20px") to 20f, ("ha-font-size-scale" to "1.25") to 17.5f)) {
                val vv = VitroView(activity, store, 0xFF000000.toInt())
                val session = vv.useTestSession()
                val card = vv.buildCard(LovelaceParser.parseCard(JSONObject(config)), testContext(activity, store, theme = theme(vars), session = session), false)
                val surface = all(card).filterIsInstance<CardSurface>().first()
                assertEquals("$type, $vars", 2 * m, surface.activeCardMod.borderRadiusDp!!, 0.05f)
            }
        }
    }

    /** button-card gives `ha-card` itself 1.2rem: its corners in `em` are of those 16.8 px. */
    @Test fun anEmOnAButtonCardsCornersIsItsOwn() {
        val config = """{"type":"custom:button-card","entity":"light.hall","card_mod":{"style":"ha-card { border-radius: 2em; }"}}"""
        for (vars in listOf("a" to "b", "ha-font-size-m" to "20px", "ha-font-size-scale" to "1.25")) {
            val vv = VitroView(activity, store, 0xFF000000.toInt())
            val session = vv.useTestSession()
            fun build(config: String, vararg more: Pair<String, String>) = all(vv.buildCard(
                LovelaceParser.parseCard(JSONObject(config)), testContext(activity, store, theme = theme(vars, *more), session = session), false,
            )).filterIsInstance<CardSurface>().first()
            assertEquals("$vars", 33.6f, build(config).activeCardMod.borderRadiusDp!!, 0.05f)
            // In real HA (2026.12.2 + button-card + card-mod 4.2.1), ha-card.button-card-main (0,1,1) beats plain
            // `ha-card { font-size: 14px }` (0,0,1), so plain stays 16.8 px (2em = 33.6 px); `!important` or inline
            // `styles.card` wins (2em = 28 px), as does plain `ha-card` on a tile.
            assertEquals("$vars: button-card plain ha-card loses to 1.2rem", 33.6f, build("""{"type":"custom:button-card","entity":"light.hall","card_mod":{"style":"ha-card { border-radius: 2em; font-size: 14px; }"}}""").activeCardMod.borderRadiusDp!!, 0.05f)
            for (own in listOf(
                """{"type":"custom:button-card","entity":"light.hall","card_mod":{"style":"ha-card { border-radius: 2em; font-size: 14px !important; }"}}""",
                """{"type":"custom:button-card","entity":"light.hall","styles":{"card":[{"font-size":"14px"},{"border-radius":"2em"}]}}""",
                """{"type":"tile","entity":"light.hall","card_mod":{"style":"ha-card { border-radius: 2em; font-size: 14px; }"}}""",
            )) assertEquals("$vars: $own", 28f, build(own).activeCardMod.borderRadiusDp!!, 0.05f)
            for ((size, want) in listOf("" to 33.6f, "font-size: 14px;" to 33.6f, "font-size: 14px !important;" to 28f)) {
                val card = build("""{"type":"custom:button-card","entity":"light.hall","card_mod":{"style":"ha-card { border-radius: 2em 0; $size }"}}""")
                val corners = card.activeCardMod.surfaceCorners(card.cardScope.theme, 1f)!!
                assertEquals("$vars: corners that differ, $size", want, corners.css.radii(400f, 400f, 1f)[0], 0.05f)
            }
            val themed = theme(vars, "ha-card-border-radius" to "2em")
            assertEquals("$vars: the theme's", 33.6f, themed.sizedFor("custom:button-card").cardBorderRadiusDp, 0.05f)
            assertEquals("$vars: on a card in it the page's again", themed.cardBorderRadiusDp, themed.sizedFor("custom:button-card").sizedFor("tile").cardBorderRadiusDp, 0.05f)
        }
    }

    /** Before 2026.12 the list is Material's, on its own `1rem` of text. */
    @Test fun theOlderToDoListKeepsItsSizes() {
        store.putLocal(EntityState("todo.list", "1", mapOf("friendly_name" to "List", "supported_features" to 127)))
        fun card(items: String, vars: Pair<String, String>): View {
            val session = testSession(store, haConfig = { JSONObject().put("version", "2026.11.0") },
                subscribeWs = { msg, onEvent, _ -> if (msg.optString("type") == "todo/item/subscribe") onEvent(JSONObject("{\"items\":$items}")); {} })
            val v = TodoListCardView(testContext(activity, store, theme = theme(vars), session = session), LovelaceParser.parseCard(JSONObject("""{"type":"todo-list","entity":"todo.list","title":"Shopping"}""")))
            activity.setContentView(v)
            repeat(2) {
                ShadowLooper.idleMainLooper()
                v.measure(MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                v.layout(0, 0, v.measuredWidth, v.measuredHeight)
            }
            return v
        }
        HaText.install("en", mapOf("ui.panel.lovelace.cards.todo-list.unchecked_items" to "Active", "ui.panel.lovelace.cards.todo-list.no_unchecked_items" to "Nothing left"))
        try {
            val height = all(card("[]", "a" to "b")).filterIsInstance<TextView>().first { it.text.toString() == "Nothing left" }.height
            for (vars in listOf("a" to "b", "ha-font-size-m" to "20px", "ha-font-size-scale" to "1.25", "vitro-font-scale" to "1.5")) {
                val list = card("""[{"uid":"1","summary":"Milk","status":"needs_action"}]""", vars)
                assertEquals("$vars: a section's title", 14f, sizeOf(list, "Active"), 0.05f)
                // The card's own is `ha-card`'s, in `--ha-font-size-2xl`.
                assertEquals("$vars: the card's title", if (vars.first == "ha-font-size-scale") 30f else 24f, sizeOf(list, "Shopping"), 0.05f)
                val title = all(list).filterIsInstance<TextView>().first { it.text.toString() == "Shopping" }
                assertEquals("$vars: on its own line", 1.2f * title.textSize, (title.height - title.paddingTop - title.paddingBottom).toFloat(), 1f)
                val none = all(card("[]", vars)).filterIsInstance<TextView>().first { it.text.toString() == "Nothing left" }
                assertEquals("$vars: the empty message", 14f, none.textSize, 0.05f)
                assertEquals("$vars: and its line", height, none.height)
            }
        } finally {
            HaText.install("en", emptyMap())
        }
    }

    /** One theme for all of a page's cards, not one for each: colors and lines are kept by theme. */
    @Test fun thePagesCardsShareOneTheme() {
        val page = theme("ha-font-size-m" to "20px")
        assertSame(page.sizedFor("custom:bubble-card"), page.sizedFor("custom:bubble-card"))
        val own = page.sizedFor("custom:bubble-card")
        assertSame(own.sizedFor("tile"), own.sizedFor("tile"))
        for (theme in listOf(page, theme())) assertSame(theme.sizedFor("custom:button-card"), theme.sizedFor("custom:button-card"))
    }

    /** A button-card's theme is a copy on every page, for its own `em`: one for all of them, with one reading of their style. */
    @Test fun aPageOfButtonCardsMakesOneThemeForThem() {
        val cards = (1..40).joinToString(",") { """{"type":"custom:button-card","entity":"light.hall","name":"Hall $it","card_mod":{"style":"ha-card { border-radius: 2em; }"}}""" }
        for (vars in listOf("a" to "b", "ha-font-size-m" to "20px")) {
            val vv = page(vars, cards)
            fun surfaces() = all(vv).filterIsInstance<CardSurface>().filter { it.cardType == "custom:button-card" }
            assertEquals("$vars", 40, surfaces().size)
            fun one(what: String, of: (CardSurface) -> Any) =
                assertEquals("$vars: $what", 1, java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>()).apply { surfaces().mapTo(this, of) }.size)
            one("the theme") { it.cardScope.theme }
            one("its variables") { it.cardScope.theme.vars }
            one("the style as read") { it.activeCardMod }
            val theme = surfaces().first().cardScope.theme
            vv.renderView(0, forceRebuild = true, pushHistory = false, inPlace = true)
            settle(vv)
            assertEquals("$vars", 40, surfaces().size)
            for (card in surfaces()) assertSame("$vars: the same one as the view is built again", theme, card.cardScope.theme)
        }
    }

    @Test fun whatTakesThePagesSizeDoesByEitherVariable() {
        for ((vars, m) in listOf(("a" to "b") to 14f, ("ha-font-size-m" to "20px") to 20f, ("ha-font-size-scale" to "1.25") to 17.5f)) {
            val ctx = testContext(activity, store, theme = theme(vars))
            assertEquals("$vars", m, 14f * ctx.theme.fontScale, 0.01f)
            assertEquals("$vars: a corner in em", 2 * m, theme(vars, "ha-card-border-radius" to "2em").cardBorderRadiusDp, 0.05f)
            assertEquals("$vars: and in rem", 28f, theme(vars, "ha-card-border-radius" to "2rem").cardBorderRadiusDp, 0.05f)
        }
    }

    /**
     * `ha-card` applies `border-radius: var(--ha-card-border-radius, ...)` and `border-width: var(--ha-card-border-width, 1px)`
     * on `ha-card` itself (ha-card.ts), so `em` in either theme variable or card_mod property resolves against `ha-card`'s
     * own font-size (`ha-card` or inherited from `:host`), while `rem` always resolves against HA's 14 px root.
     */
    @Test fun cardModFontSizeResolvesThemeAndCardModEmCornersAndBorderWidthAcrossDensities() {
        try {
            for (dpi in listOf(160, 213, 240, 320, 420)) {
                RuntimeEnvironment.setQualifiers("w800dp-h800dp-${dpi}dpi")
                Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                    val a = controller.get()
                    val dp = a.resources.displayMetrics.density
                    val vv = VitroView(a, store, 0xFF000000.toInt())
                    val session = vv.useTestSession()
                    fun surface(style: String?, themeVars: Map<String, String> = emptyMap()): CardSurface {
                        val mod = if (style == null) "" else ""","card_mod":{"style":${JSONObject.quote(style)}}"""
                        val cfg = """{"type":"tile","entity":"light.hall"$mod}"""
                        val resolved = ThemeResolver.resolve(
                            ThemeCatalog.parse(JSONObject().put("themes", JSONObject().put("T", JSONObject(themeVars + ("a" to "b"))))),
                            dark = true, overrideTheme = "T",
                        )
                        val card = vv.buildCard(LovelaceParser.parseCard(JSONObject(cfg)), testContext(a, store, theme = resolved, session = session), false)
                        return all(card).filterIsInstance<CardSurface>().first()
                    }
                    fun cornerPx(s: CardSurface): Float = s.borderSurface!!.cornerRadius
                    fun borderPx(s: CardSurface): Int = s.drawnBorderSides[0]

                    // 1. Theme --ha-card-border-radius in em: follows card_mod font-size on ha-card or :host; no font-size stays 14px.
                    val emRadius = mapOf("ha-card-border-radius" to "1em")
                    assertEquals("${dpi}dpi theme 1em no font-size", 14f * dp, cornerPx(surface(null, emRadius)), 0.05f)
                    assertEquals("${dpi}dpi theme 1em card_mod without font-size", 14f * dp, cornerPx(surface("ha-card { opacity: 0.9; }", emRadius)), 0.05f)
                    assertEquals("${dpi}dpi theme 1em ha-card font-size 28px", 28f * dp, cornerPx(surface("ha-card { font-size: 28px; }", emRadius)), 0.05f)
                    assertEquals("${dpi}dpi theme 1em :host font-size 28px", 28f * dp, cornerPx(surface(":host { font-size: 28px; }", emRadius)), 0.05f)
                    assertEquals("${dpi}dpi theme 1em ha-card beats :host !important", 28f * dp, cornerPx(surface(":host { font-size: 20px !important; } ha-card { font-size: 28px; }", emRadius)), 0.05f)
                    // The same relative size applies twice, first on the host and then on its ha-card.
                    val both = ":host, ha-card { font-size: 150%; }"
                    assertEquals("${dpi}dpi shared selector", 31.5f * dp, cornerPx(surface(both, emRadius)), 0.05f)
                    val sheet = emRadius + mapOf("card-mod-theme" to "T", "card-mod-card" to both)
                    assertEquals("${dpi}dpi shared theme selector", 31.5f * dp, cornerPx(surface(null, sheet)), 0.05f)

                    // 2. Theme --ha-card-border-radius in rem always uses HA's 14px root, unaffected by card_mod font-size.
                    assertEquals("${dpi}dpi theme 1rem ignores font-size 28px", 14f * dp, cornerPx(surface("ha-card { font-size: 28px; }", mapOf("ha-card-border-radius" to "1rem"))), 0.05f)

                    // 3. Theme multi-corner --ha-card-border-radius in em follows card_mod font-size.
                    val multi = surface("ha-card { font-size: 28px; }", mapOf("ha-card-border-radius" to "1em 0.5em 0 0"))
                    val multiRadii = multi.surfaceCorners!!.css.radii(400f * dp, 400f * dp, dp)
                    assertEquals("${dpi}dpi theme multi-corner TL 1em", 28f * dp, multiRadii[0], 0.05f)
                    assertEquals("${dpi}dpi theme multi-corner TR 0.5em", 14f * dp, multiRadii[2], 0.05f)

                    // 4. card_mod's own border-radius in em/rem with font-size on ha-card, :host, or absent.
                    assertEquals("${dpi}dpi own 1em no font-size", 14f * dp, cornerPx(surface("ha-card { border-radius: 1em; }")), 0.05f)
                    assertEquals("${dpi}dpi own 1em ha-card font-size 28px", 28f * dp, cornerPx(surface("ha-card { font-size: 28px; border-radius: 1em; }")), 0.05f)
                    assertEquals("${dpi}dpi own 1em :host font-size 28px", 28f * dp, cornerPx(surface(":host { font-size: 28px; } ha-card { border-radius: 1em; }")), 0.05f)
                    assertEquals("${dpi}dpi own 1rem ignores font-size 28px", 14f * dp, cornerPx(surface("ha-card { font-size: 28px; border-radius: 1rem; }")), 0.05f)

                    // 5. Theme --ha-card-border-width in em/rem and card_mod border-width / border shorthand in em.
                    val emWidth = mapOf("ha-card-border-width" to "0.25em")
                    assertEquals("${dpi}dpi theme border-width 0.25em no font-size", CardSurface.borderPx(3.5f, dp), borderPx(surface(null, emWidth)))
                    assertEquals("${dpi}dpi theme border-width 0.25em ha-card 28px", CardSurface.borderPx(7f, dp), borderPx(surface("ha-card { font-size: 28px; }", emWidth)))
                    assertEquals("${dpi}dpi theme border-width 0.25em :host 28px", CardSurface.borderPx(7f, dp), borderPx(surface(":host { font-size: 28px; }", emWidth)))
                    assertEquals("${dpi}dpi theme border-width 0.5rem ignores 28px", CardSurface.borderPx(7f, dp), borderPx(surface("ha-card { font-size: 28px; }", mapOf("ha-card-border-width" to "0.5rem"))))
                    assertEquals("${dpi}dpi card_mod border-width 0.25em 28px", CardSurface.borderPx(7f, dp), borderPx(surface("ha-card { font-size: 28px; border-width: 0.25em; }")))
                    assertEquals("${dpi}dpi card_mod border shorthand 0.25em 28px", CardSurface.borderPx(7f, dp), borderPx(surface("ha-card { font-size: 28px; border: 0.25em solid #ff0000; }")))

                    // 6. card_mod custom properties --ha-card-border-radius and --ha-card-border-width in em with font-size.
                    val shapeVars = surface("ha-card { font-size: 28px; --ha-card-border-radius: 1em; --ha-card-border-width: 0.25em; }")
                    assertEquals("${dpi}dpi card_mod --ha-card-border-radius 1em 28px", 28f * dp, cornerPx(shapeVars), 0.05f)
                    assertEquals("${dpi}dpi card_mod --ha-card-border-width 0.25em 28px", CardSurface.borderPx(7f, dp), borderPx(shapeVars))

                    // 7. Side-specific border shorthand in em, dynamic removal of font-size, and button-card's 1.2rem border-width.
                    val leftBorder = surface("ha-card { font-size: 28px; border-left: 0.25em solid #ff0000; }")
                    assertEquals("${dpi}dpi card_mod border-left 0.25em 28px", CardSurface.borderPx(7f, dp), borderPx(leftBorder))
                    val dynamic = surface("ha-card { font-size: 28px; }", emRadius + emWidth)
                    assertEquals("${dpi}dpi dynamic before drop", 28f * dp, cornerPx(dynamic), 0.05f)
                    dynamic.applyStyleCss("ha-card { }")
                    assertEquals("${dpi}dpi dynamic after drop corner", 14f * dp, cornerPx(dynamic), 0.05f)
                    assertEquals("${dpi}dpi dynamic after drop border", CardSurface.borderPx(3.5f, dp), borderPx(dynamic))
                    val buttonThemed = theme("ha-card-border-width" to "0.25em")
                    assertEquals("${dpi}dpi button-card 1.2rem border-width", 4.2f, buttonThemed.sizedFor("custom:button-card").cardBorderWidthDp, 0.05f)
                }
            }
        } finally {
            RuntimeEnvironment.setQualifiers("w800dp-h800dp-mdpi")
        }
    }

    /**
     * A theme's `card-mod-card` `font-size` applies only to `ha-card` surfaces, never to page-level `em`
     * (sidebar rows, view margins, Mushroom `:host` sizes, layout-card outer margins), survives `sizedFor`,
     * respects `button-card`'s higher-specificity `ha-card.button-card-main { font-size: 1.2rem }` unless
     * `!important`, lets a card's own `card_mod` win, and works when `ThemeCardSheet.derive` resolves per card.
     */
    @Test fun themeCardModCardFontSizeAppliesToCardSurfacesWithoutLeakingToPage() {
        fun themed(vars: Map<String, String>) = ThemeResolver.resolve(
            ThemeCatalog.parse(JSONObject().put("themes", JSONObject().put("T", JSONObject(vars)))),
            dark = true, overrideTheme = "T",
        )
        val sheetVars = mapOf(
            "card-mod-theme" to "T",
            "card-mod-card" to "ha-card { font-size: 28px; }",
            "ha-card-border-radius" to "1em",
            "ha-card-border-width" to "0.25em",
            "ha-space-8" to "2em",
            "masonry-view-card-margin" to "1em",
            "mush-spacing" to "1em",
        )
        val sheetTheme = themed(sheetVars)
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        val session = vv.useTestSession()
        vv.setThemes(ThemeCatalog(haVersion = "2026.12.1"))
        val ctx = testContext(activity, store, theme = sheetTheme, session = session)

        // 1. Page-level em is unchanged: sidebar avatar size and masonry card margin stay at 14 px em.
        assertEquals("page em stays 14px", 14f, sheetTheme.em, 0.05f)
        val dock = SidebarRows(vv, sheetTheme, false, true, "profile")
            .build(emptyList(), JSONObject().put("name", "Sam"), 0, 0)
        dock.measure(MeasureSpec.makeMeasureSpec(256, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(640, MeasureSpec.EXACTLY))
        dock.layout(0, 0, 256, 640)
        val avatar = all(dock).filterIsInstance<TextView>().single { it.text.toString() == "S" }
        assertEquals("sidebar ha-space-8: 2em uses 14px page em", 28, avatar.width)
        assertArrayEquals("view card margin 1em uses 14px page em", floatArrayOf(14f, 14f, 14f, 14f), vv.cardMargin(ctx), 0.05f)

        fun build(config: String, t: dev.glassworks.engine.vitro.theme.ResolvedTheme = sheetTheme): View =
            vv.buildCard(LovelaceParser.parseCard(JSONObject(config)), testContext(activity, store, theme = t, session = session), false)
        fun surface(config: String, t: dev.glassworks.engine.vitro.theme.ResolvedTheme = sheetTheme): CardSurface =
            all(build(config, t)).filterIsInstance<CardSurface>().first()

        // 2. Ordinary tile card keeps theme card-mod-card font-size through sizedFor.
        val tile = surface("""{"type":"tile","entity":"light.hall"}""")
        assertEquals("tile corner 1em at 28px", 28f, tile.borderSurface!!.cornerRadius, 0.05f)
        assertEquals("tile border 0.25em at 28px", CardSurface.borderPx(7f, 1f), tile.drawnBorderSides[0])

        // 3. Mushroom card surface uses 28px, while Mushroom :host spacing stays at 14px page em.
        val mushroom = surface("""{"type":"custom:mushroom-light-card","entity":"light.hall"}""")
        assertEquals("mushroom corner 1em at 28px", 28f, mushroom.borderSurface!!.cornerRadius, 0.05f)
        assertEquals("mushroom :host spacing 1em uses 14px page em", 14f, MushroomSizes(ctx.withTheme(sheetTheme.sizedFor("custom:mushroom-light-card"))).spacingDp, 0.05f)

        // 4. layout-card outer margin uses 14px page em, while the tile inside it gets 28px corners.
        val layoutCfg = """{"type":"custom:layout-card","layout_type":"custom:vertical-layout","layout":{"margin":"1em"},"cards":[{"type":"tile","entity":"light.hall"}]}"""
        val layoutView = build(layoutCfg)
        layoutView.measure(MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        layoutView.layout(0, 0, layoutView.measuredWidth, layoutView.measuredHeight)
        val layoutCard = all(layoutView).filterIsInstance<LayoutCardView>().first()
        assertEquals("layout-card margin 1em uses 14px page em", 14, layoutCard.paddingLeft)
        assertEquals("tile inside layout-card keeps 28px corner", 28f, all(layoutView).filterIsInstance<CardSurface>().first().borderSurface!!.cornerRadius, 0.05f)

        // 5. button-card cascade verified in real HA 2026.12.2 + button-card + card-mod 4.2.1:
        // (a) theme plain -> 16.8, (b) theme ha-card !important -> 28, (b-host) theme :host !important -> 16.8,
        // (c) own ha-card plain -> 16.8, (d) own ha-card !important -> 28, (e) own :host plain -> 16.8,
        // (f) own :host !important -> 16.8, (g) styles.card -> 28.
        val emOnlyTheme = themed(mapOf("ha-card-border-radius" to "1em", "ha-card-border-width" to "0.25em"))
        val button = surface("""{"type":"custom:button-card","entity":"light.hall"}""")
        assertEquals("(a) button-card keeps 1.2rem over non-important theme card-mod-card", 16.8f, button.borderSurface!!.cornerRadius, 0.05f)
        val importantTheme = themed(sheetVars + ("card-mod-card" to "ha-card { font-size: 28px !important; }"))
        val buttonImp = surface("""{"type":"custom:button-card","entity":"light.hall"}""", importantTheme)
        assertEquals("(b) button-card takes !important theme ha-card font-size", 28f, buttonImp.borderSurface!!.cornerRadius, 0.05f)
        val hostImpTheme = themed(sheetVars + ("card-mod-card" to ":host { font-size: 28px !important; }"))
        assertEquals("(b-host) button-card ignores inherited theme :host !important", 16.8f, surface("""{"type":"custom:button-card","entity":"light.hall"}""", hostImpTheme).borderSurface!!.cornerRadius, 0.05f)
        assertEquals("(b-host-tile) tile inherits theme :host !important", 28f, surface("""{"type":"tile","entity":"light.hall"}""", hostImpTheme).borderSurface!!.cornerRadius, 0.05f)
        assertEquals("(c) button-card ignores own plain ha-card font-size", 16.8f, surface("""{"type":"custom:button-card","entity":"light.hall","card_mod":{"style":"ha-card { font-size: 28px; }"}}""", emOnlyTheme).borderSurface!!.cornerRadius, 0.05f)
        assertEquals("(d) button-card takes own ha-card !important font-size", 28f, surface("""{"type":"custom:button-card","entity":"light.hall","card_mod":{"style":"ha-card { font-size: 28px !important; }"}}""", emOnlyTheme).borderSurface!!.cornerRadius, 0.05f)
        assertEquals("(e) button-card ignores own :host plain font-size", 16.8f, surface("""{"type":"custom:button-card","entity":"light.hall","card_mod":{"style":":host { font-size: 28px; }"}}""", emOnlyTheme).borderSurface!!.cornerRadius, 0.05f)
        assertEquals("(f) button-card ignores own :host !important font-size", 16.8f, surface("""{"type":"custom:button-card","entity":"light.hall","card_mod":{"style":":host { font-size: 28px !important; }"}}""", emOnlyTheme).borderSurface!!.cornerRadius, 0.05f)
        assertEquals("(g) button-card styles.card font-size beats 1.2rem", 28f, surface("""{"type":"custom:button-card","entity":"light.hall","styles":{"card":[{"font-size":"28px"}]}}""", emOnlyTheme).borderSurface!!.cornerRadius, 0.05f)
        val tileOwn = surface("""{"type":"tile","entity":"light.hall","card_mod":{"style":"ha-card { font-size: 20px; }"}}""")
        assertEquals("tile's own font-size wins over theme card-mod-card", 20f, tileOwn.borderSurface!!.cornerRadius, 0.05f)

        // 6. sizedFor clears any single-card cardSurfaceFontSize override so cardEm and corners stay in sync.
        val shifted = emOnlyTheme.withCardEm(28f)
        assertEquals(28f, shifted.cardBorderRadiusDp, 0.05f)
        assertEquals(14f, shifted.sizedFor("tile").cardBorderRadiusDp, 0.05f)
        assertEquals(14f, shifted.sizedFor("tile").cardEm, 0.05f)
        assertEquals(14f, shifted.sizedFor("custom:mushroom-light-card").cardBorderRadiusDp, 0.05f)
        assertEquals(16.8f, shifted.sizedFor("custom:button-card").cardBorderRadiusDp, 0.05f)
        assertEquals(16.8f, shifted.sizedFor("custom:button-card").cardEm, 0.05f)

        // 7. ThemeCardSheet.derive resolved per card via custom property.
        val perCardTheme = themed(
            mapOf(
                "card-mod-theme" to "T",
                "card-mod-card" to "ha-card { font-size: var(--card-fs, 14px); }",
                "ha-card-border-radius" to "1em",
                "ha-card-border-width" to "0.25em",
            ),
        )
        val baseCard = surface("""{"type":"tile","entity":"light.hall"}""", perCardTheme)
        assertEquals("per-card sheet default 14px", 14f, baseCard.borderSurface!!.cornerRadius, 0.05f)
        val derivedCard = surface("""{"type":"tile","entity":"light.hall","card_mod":{"style":":host { --card-fs: 28px; }"}}""", perCardTheme)
        assertEquals("ThemeCardSheet.derive resolves 28px corner", 28f, derivedCard.borderSurface!!.cornerRadius, 0.05f)
        assertEquals("ThemeCardSheet.derive resolves 7px border", CardSurface.borderPx(7f, 1f), derivedCard.drawnBorderSides[0])
        assertEquals("ThemeCardSheet.derive does not leak to em", 14f, derivedCard.cardTheme.em, 0.05f)
    }

    /** Invalid border-width, border shorthand, and gap values stay rejected while valid em/rem/calc lengths resolve. */
    @Test fun borderWidthShorthandAndGapKeepInvalidValuesInvalid() {
        fun mod(css: String) = ThemeResolver.parseCardMod("ha-card { font-size: 28px; $css }")

        // border-width
        assertNull("border-width: 5", mod("border-width: 5;").borderWidthDp)
        assertNull("border-width: 5%", mod("border-width: 5%;").borderWidthDp)
        assertEquals("border-width: 0", 0f, mod("border-width: 0;").borderWidthDp!!, 0.001f)
        assertEquals("border-width: 0.0", 0f, mod("border-width: 0.0;").borderWidthDp!!, 0.001f)
        assertNull("border-width: -1px", mod("border-width: -1px;").borderWidthDp)
        val twoSides = mod("border-width: 1em 2em;")
        assertEquals("border-width: 1em 2em first side", 28f, twoSides.borderWidthDp!!, 0.05f)
        assertEquals("border-width: 1em 2em top", 28f, twoSides.borderSides!!.top.widthDp!!, 0.05f)
        assertEquals("border-width: 1em 2em right", 56f, twoSides.borderSides!!.right.widthDp!!, 0.05f)
        assertEquals("border-width: calc(1em + 2px)", 30f, mod("border-width: calc(1em + 2px);").borderWidthDp!!, 0.05f)
        assertEquals("border-width: max(1px, 0.1em)", 2.8f, mod("border-width: max(1px, 0.1em);").borderWidthDp!!, 0.05f)
        assertEquals("border-width: min(4px, 0.1em)", 2.8f, mod("border-width: min(4px, 0.1em);").borderWidthDp!!, 0.05f)
        assertEquals("border-width: clamp(1px, 0.1em, 2px)", 2f, mod("border-width: clamp(1px, 0.1em, 2px);").borderWidthDp!!, 0.05f)
        assertNull("border-width: thin", mod("border-width: thin;").borderWidthDp)

        // border shorthand
        assertNull("border: 5 solid red", mod("border: 5 solid red;").borderWidthDp)
        assertNull("border: 5% solid red", mod("border: 5% solid red;").borderWidthDp)
        assertEquals("border: 0 solid red", 0f, mod("border: 0 solid red;").borderWidthDp!!, 0.001f)
        assertEquals("border: 0.0 solid red", 0f, mod("border: 0.0 solid red;").borderWidthDp!!, 0.001f)
        assertNull("border: -1px solid red", mod("border: -1px solid red;").borderWidthDp)
        assertNull("border: 1em 2em solid red", mod("border: 1em 2em solid red;").borderWidthDp)
        assertEquals("border: calc(1em + 2px) solid red", 30f, mod("border: calc(1em + 2px) solid red;").borderWidthDp!!, 0.05f)
        assertEquals("border: max(1px, 0.1em) solid red", 2.8f, mod("border: max(1px, 0.1em) solid red;").borderWidthDp!!, 0.05f)
        assertEquals("border: min(4px, 0.1em) solid red", 2.8f, mod("border: min(4px, 0.1em) solid red;").borderWidthDp!!, 0.05f)
        assertEquals("border: clamp(1px, 0.1em, 2px) solid red", 2f, mod("border: clamp(1px, 0.1em, 2px) solid red;").borderWidthDp!!, 0.05f)
        assertNull("border: thin solid red", mod("border: thin solid red;").borderWidthDp)

        // gap
        assertNull("gap: 10%", mod("gap: 10%;").gapDp)
        assertEquals("gap: 1em 2em row-gap", 28f, mod("gap: 1em 2em;").gapDp!!, 0.05f)
        assertNull("gap: 5", mod("gap: 5;").gapDp)
        assertEquals("gap: 0", 0f, mod("gap: 0;").gapDp!!, 0.001f)
        assertNull("gap: -1px", mod("gap: -1px;").gapDp)
    }

    /**
     * `MushroomClimateCard` and `MushroomNumberCard` (buttons mode) scale `.value` once: under HA's `--ha-font-size-m` /
     * `--ha-font-size-scale` `em`/`%` follow HA's body size while `rem`/`px` stay fixed; under Vitro's own scale
     * (`--vitro-font-scale` or direct `fontScale`), `em`/`%` are not multiplied a second time by `scaledSp`.
     */
    @Test fun mushroomCardModFontSizeDoesNotScaleTwice() {
        store.putLocal(EntityState("climate.living", "heat", mapOf(
            "friendly_name" to "Living", "supported_features" to 1, "temperature" to 21.0,
            "current_temperature" to 20.0, "hvac_modes" to listOf("off", "heat"),
        )))
        store.putLocal(EntityState("number.level", "42", mapOf(
            "friendly_name" to "Level", "min" to 0, "max" to 100, "step" to 1,
        )))
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        val session = vv.useTestSession()

        fun valueSize(cardJson: String, label: String, resolved: dev.glassworks.engine.vitro.theme.ResolvedTheme): Float {
            val view = vv.buildCard(LovelaceParser.parseCard(JSONObject(cardJson)), testContext(activity, store, theme = resolved, session = session), false)
            activity.setContentView(view)
            ShadowLooper.idleMainLooper()
            return all(view).filterIsInstance<TextView>().last { label in it.text.toString() }.textSize
        }

        val cases = listOf(
            Triple("--ha-font-size-m: 20px", theme("ha-font-size-m" to "20px"), mapOf("150%" to 30f, "1.5em" to 30f, "1.5rem" to 21f, "20px" to 20f)),
            Triple("--ha-font-size-scale: 1.25", theme("ha-font-size-scale" to "1.25"), mapOf("150%" to 26.25f, "1.5em" to 26.25f, "1.5rem" to 21f, "20px" to 20f)),
            Triple("--vitro-font-scale: 1.2", theme("vitro-font-scale" to "1.2"), mapOf("150%" to 25.2f, "1.5em" to 25.2f, "1.5rem" to 25.2f, "20px" to 24f)),
            Triple("direct fontScale 1.2", theme().copy(fontScale = 1.2f), mapOf("150%" to 25.2f, "1.5em" to 25.2f, "1.5rem" to 25.2f, "20px" to 24f)),
        )
        for ((name, resolved, expected) in cases) {
            for ((css, want) in expected) {
                val style = """"card_mod":{"style":"ha-card { font-size: $css; }"}"""
                val climate = """{"type":"custom:mushroom-climate-card","entity":"climate.living","show_temperature_control":true,$style}"""
                val number = """{"type":"custom:mushroom-number-card","entity":"number.level","display_mode":"buttons",$style}"""
                assertEquals("climate $name $css", want, valueSize(climate, "21", resolved), 0.05f)
                assertEquals("number $name $css", want, valueSize(number, "42", resolved), 0.05f)
            }
        }
    }

    /** `styles.card: [{ border: "4px solid red !important" }]` (`ha-card[style]`) keeps its border inside `vertical-stack-in-card`. */
    @Test fun buttonCardImportantBorderSurvivesVerticalStackInCard() {
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        val session = vv.useTestSession()
        fun innerCard(border: String): CardSurface {
            val json = """{"type":"custom:vertical-stack-in-card","cards":[{"type":"custom:button-card","entity":"light.hall","styles":{"card":[{"border":"$border"}]}}]}"""
            val view = vv.buildCard(LovelaceParser.parseCard(JSONObject(json)), testContext(activity, store, theme = theme(), session = session), false)
            activity.setContentView(view)
            ShadowLooper.idleMainLooper()
            return all(view).filterIsInstance<CardSurface>().first { it.cardType == "custom:button-card" }
        }
        val kept = innerCard("4px solid red !important")
        assertEquals("important border kept in vertical-stack-in-card", 4, kept.drawnBorderSides[0])
        val dropped = innerCard("4px solid red")
        assertEquals("normal border stripped in vertical-stack-in-card", 0, dropped.drawnBorderSides[0])
        val unmatchedAttrJson = """{"type":"custom:vertical-stack-in-card","cards":[{"type":"tile","entity":"light.hall","card_mod":{"style":"ha-card[data-never-present] { border: 4px solid red !important; }"}}]}"""
        val unmatchedView = vv.buildCard(LovelaceParser.parseCard(JSONObject(unmatchedAttrJson)), testContext(activity, store, theme = theme(), session = session), false)
        activity.setContentView(unmatchedView)
        ShadowLooper.idleMainLooper()
        val unmatchedCard = all(unmatchedView).filterIsInstance<CardSurface>().first { it.cardType == "tile" }
        assertEquals("unmatched attribute selector does not keep border", 0, unmatchedCard.drawnBorderSides[0])
    }

    /**
     * `cardFontSize` preserves `calc()`/`min()`/`max()`/`clamp()` and `0`/`0px` (reaching `ExactOrigin.strutPx` via
     * `fontSizeCss` and driving `em`), and clears an earlier direct `font-size` when overridden by `inherit`/`unset`
     * or a missing `var()`.
     */
    @Test fun cardModFontSizeHandlesMathZeroAndInheritedOverrides() {
        val calcMod = ThemeResolver.parseCardMod("ha-card { font-size: calc(14px + 6px); border-radius: 1em; }")
        assertEquals("calc(14px + 6px)", calcMod.fontSizeCss)
        assertEquals(20f, calcMod.fontSizeSp!!, 0.05f)
        assertEquals(20f, calcMod.borderRadiusDp!!, 0.05f)
        assertEquals(20f, dev.glassworks.engine.vitro.ui.ExactOrigin.strutPx(calcMod.fontSizeCss)!!, 0.05f)

        assertEquals(20f, ThemeResolver.parseCardMod("ha-card { font-size: min(20px, 30px); border-radius: 1em; }").borderRadiusDp!!, 0.05f)
        assertEquals(21f, ThemeResolver.parseCardMod("ha-card { font-size: max(12px, 1.5em); border-radius: 1em; }").borderRadiusDp!!, 0.05f)
        assertEquals(20f, ThemeResolver.parseCardMod("ha-card { font-size: clamp(12px, 2em, 20px); border-radius: 1em; }").borderRadiusDp!!, 0.05f)

        for (zero in listOf("0", "0px")) {
            val zMod = ThemeResolver.parseCardMod("ha-card { font-size: $zero; border-radius: 1em; }")
            assertNull("fontSizeSp stays null for $zero", zMod.fontSizeSp)
            assertEquals("em radius is 0 for font-size: $zero", 0f, zMod.borderRadiusDp!!, 0.001f)
            val card = surfaceCard("""{"type":"tile","entity":"light.hall","card_mod":{"style":"ha-card { font-size: $zero; }"}}""", theme("ha-card-border-radius" to "1em"))
            assertEquals("theme 1em corner is 0 for font-size: $zero", 0f, card.borderSurface!!.cornerRadius, 0.001f)
        }

        val resolved = theme()
        for (override in listOf("inherit", "unset", "var(--missing)")) {
            val cleared = ThemeResolver.parseCardMod("ha-card { font-size: 28px; font-size: $override; border-radius: 1em; }", resolved.vars, resolved)
            assertNull("$override clears earlier font-size", cleared.fontSizeSp)
            assertEquals("$override restores 14px em", 14f, cleared.borderRadiusDp!!, 0.05f)
            val fallsToHost = ThemeResolver.parseCardMod(":host { font-size: 20px; } ha-card { font-size: 28px; font-size: $override; border-radius: 1em; }", resolved.vars, resolved)
            assertEquals("$override falls back to :host 20px", 20f, fallsToHost.borderRadiusDp!!, 0.05f)
        }
        val impWins = ThemeResolver.parseCardMod("ha-card { font-size: 28px !important; } ha-card { font-size: inherit; border-radius: 1em; }", resolved.vars, resolved)
        assertEquals("!important beats later inherit", 28f, impWins.borderRadiusDp!!, 0.05f)
    }

    /** Theme `card-mod-card` `em` corners and borders recompute against the card's winning `font-size`. */
    @Test fun themeCardModEmLengthsRecomputeWithWinningCardFontSize() {
        val t = theme("card-mod-theme" to "T", "card-mod-card" to "ha-card { font-size: 28px; border-radius: 1em; border-width: 0.25em; }")

        val plainTile = surfaceCard("""{"type":"tile","entity":"light.hall"}""", t)
        assertEquals("plain tile keeps theme 28px corner", 28f, plainTile.borderSurface!!.cornerRadius, 0.05f)
        assertEquals("plain tile keeps theme 7px border", 7, plainTile.drawnBorderSides[0])

        val btn = surfaceCard("""{"type":"custom:button-card","entity":"light.hall"}""", t)
        assertEquals("button-card wins with 16.8px corner", 16.8f, btn.borderSurface!!.cornerRadius, 0.05f)
        assertEquals("button-card wins with 4.2px -> 4px border", CardSurface.borderPx(4.2f, 1f), btn.drawnBorderSides[0])

        val tileOwn = surfaceCard("""{"type":"tile","entity":"light.hall","card_mod":{"style":"ha-card { font-size: 20px; }"}}""", t)
        assertEquals("tile own 20px font-size gives 20px corner", 20f, tileOwn.borderSurface!!.cornerRadius, 0.05f)
        assertEquals("tile own 20px font-size gives 5px border", 5, tileOwn.drawnBorderSides[0])

        val btnOwn = surfaceCard("""{"type":"custom:button-card","entity":"light.hall","styles":{"card":[{"font-size":"24px"}]}}""", t)
        assertEquals("button-card styles.card 24px gives 24px corner", 24f, btnOwn.borderSurface!!.cornerRadius, 0.05f)
        assertEquals("button-card styles.card 24px gives 6px border", 6, btnOwn.drawnBorderSides[0])
    }

    /** `button-card` `styles.card` `em` radius, border-width, and padding all resolve from the same winning `font-size`. */
    @Test fun buttonCardStylesCardEmRadiusBorderAndPaddingShareWinningFontSize() {
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        val session = vv.useTestSession()
        fun buildButton(extraCardStyle: String = "", cardMod: String? = null): Pair<CustomButtonCardView, CardSurface> {
            val styles = """[{"border-radius":"1em"},{"border-width":"0.25em"},{"border-style":"solid"},{"padding":"1em"}$extraCardStyle]"""
            val modJson = cardMod?.let { ""","card_mod":{"style":"$it"}""" } ?: ""
            val json = """{"type":"custom:button-card","entity":"light.hall","name":"Hall","styles":{"card":$styles}$modJson}"""
            val view = vv.buildCard(LovelaceParser.parseCard(JSONObject(json)), testContext(activity, store, theme = theme(), session = session), false)
            activity.setContentView(view)
            ShadowLooper.idleMainLooper()
            view.measure(View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            return all(view).filterIsInstance<CustomButtonCardView>().first() to
                all(view).filterIsInstance<CardSurface>().first { it.cardType == "custom:button-card" }
        }

        // Default button-card (1.2rem = 16.8px): all three use 16.8px.
        val (_, defCard) = buildButton()
        assertEquals("default radius 16.8px", 16.8f, defCard.borderSurface!!.cornerRadius, 0.05f)
        assertEquals("default border 4px", CardSurface.borderPx(4.2f, 1f), defCard.drawnBorderSides[0])
        assertEquals("default padding 17px (+4px border)", 17 + 4, defCard.paddingTop)

        // Winning card_mod !important (28px): all three use 28px.
        val (_, impCard) = buildButton(cardMod = "ha-card { font-size: 28px !important; }")
        assertEquals("important radius 28px", 28f, impCard.borderSurface!!.cornerRadius, 0.05f)
        assertEquals("important border 7px", 7, impCard.drawnBorderSides[0])
        assertEquals("important padding 28px (+7px border)", 28 + 7, impCard.paddingTop)

        // Inline styles.card font-size (24px): all three use 24px.
        val (_, ownCard) = buildButton(extraCardStyle = """,{"font-size":"24px"}""")
        assertEquals("inline radius 24px", 24f, ownCard.borderSurface!!.cornerRadius, 0.05f)
        assertEquals("inline border 6px", 6, ownCard.drawnBorderSides[0])
        assertEquals("inline padding 24px (+6px border)", 24 + 6, ownCard.paddingTop)

        // Plain card_mod ha-card (loses to button-card-main): all three stay 16.8px.
        val (_, plainCard) = buildButton(cardMod = "ha-card { font-size: 28px; }")
        assertEquals("plain card_mod loses: radius 16.8px", 16.8f, plainCard.borderSurface!!.cornerRadius, 0.05f)
        assertEquals("plain card_mod loses: border 4px", CardSurface.borderPx(4.2f, 1f), plainCard.drawnBorderSides[0])
        assertEquals("plain card_mod loses: padding 17px (+4px border)", 17 + 4, plainCard.paddingTop)
    }

    /** Multi-side `border-width` math functions, `--ha-card-border-width: max(...)`, and negative `calc()` clamping to 0. */
    @Test fun borderMathFunctionsMultiSideVarAndNegativeClamp() {
        val multi = ThemeResolver.parseCardMod("ha-card { border-width: min(4px, 6px) 2px; }")
        assertEquals("top min(4px, 6px)", 4f, multi.borderSides!!.top.widthDp!!, 0.01f)
        assertEquals("right 2px", 2f, multi.borderSides!!.right.widthDp!!, 0.01f)
        assertEquals("bottom min(4px, 6px)", 4f, multi.borderSides!!.bottom.widthDp!!, 0.01f)
        assertEquals("left 2px", 2f, multi.borderSides!!.left.widthDp!!, 0.01f)

        val maxVar = surfaceCard(
            """{"type":"tile","entity":"light.hall","card_mod":{"style":"ha-card { font-size: 20px; --ha-card-border-width: max(2px, .5em); }"}}""",
            theme(),
        )
        assertEquals("--ha-card-border-width: max(2px, .5em) at 20px", 10, maxVar.drawnBorderSides[0])
        assertEquals(false, dev.glassworks.engine.vitro.compat.CardVariables.undrawnShape("--ha-card-border-width", "max(2px, .5em)"))
        assertEquals(true, dev.glassworks.engine.vitro.compat.CardVariables.undrawnShape("--ha-card-border-width", "max(2px, 1vw)"))

        val thickTheme = theme("ha-card-border-width" to "4px")
        val clamped = surfaceCard(
            """{"type":"tile","entity":"light.hall","card_mod":{"style":"ha-card { border-width: calc(1px - 3px); }"}}""",
            thickTheme,
        )
        assertEquals("border-width: calc(1px - 3px) clamps to 0", 0, clamped.drawnBorderSides[0])
        val clampedShorthand = surfaceCard(
            """{"type":"tile","entity":"light.hall","card_mod":{"style":"ha-card { border: calc(1px - 3px) solid red; }"}}""",
            thickTheme,
        )
        assertEquals("border: calc(1px - 3px) solid red clamps to 0", 0, clampedShorthand.drawnBorderSides[0])
        val literalNeg = surfaceCard(
            """{"type":"tile","entity":"light.hall","card_mod":{"style":"ha-card { border-width: -1px; }"}}""",
            thickTheme,
        )
        assertEquals("literal -1px stays invalid and keeps theme 4px border", 4, literalNeg.drawnBorderSides[0])
    }

    /** A live card_mod template on a button-card with `em` padding only requests layout when `cardEm` actually changes. */
    @Test fun buttonCardEmPaddingRequestsLayoutOnlyWhenEmChanges() {
        var deliver: ((String) -> Unit)? = null
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        val session = vv.useTestSession(subscribeTemplate = { _, answer -> deliver = answer; { deliver = null } })
        val json = """{"type":"custom:button-card","entity":"light.hall","name":"Hall","styles":{"card":[{"padding":"1em"}]},"card_mod":{"style":"ha-card { {{ 'opacity: 0.95;' }} }"}}"""
        val card = vv.buildCard(LovelaceParser.parseCard(JSONObject(json)), testContext(activity, store, theme = theme(), session = session), false)
        var layoutRequests = 0
        val host = object : android.widget.FrameLayout(activity) {
            override fun requestLayout() {
                layoutRequests++
                super.requestLayout()
            }
        }
        host.addView(card)
        activity.setContentView(host)
        deliver!!.invoke("ha-card { opacity: 0.95; }")
        ShadowLooper.idleMainLooper()
        fun layoutHost() {
            host.measure(MeasureSpec.makeMeasureSpec(200, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            host.layout(0, 0, host.measuredWidth, host.measuredHeight)
        }
        layoutHost()
        val surface = all(card).filterIsInstance<CardSurface>().first { it.cardType == "custom:button-card" }
        assertEquals("initial 1em at 16.8px (+1px border)", 17 + 1, surface.paddingTop)

        layoutRequests = 0
        deliver!!.invoke("ha-card { opacity: 0.9; }")
        ShadowLooper.idleMainLooper()
        deliver!!.invoke("ha-card { opacity: 0.85; }")
        ShadowLooper.idleMainLooper()
        assertEquals("unchanged em does not request layout", 0, layoutRequests)

        deliver!!.invoke("ha-card { font-size: 28px !important; }")
        ShadowLooper.idleMainLooper()
        assertTrue("changed em requests layout", layoutRequests > 0)
        layoutHost()
        assertEquals("updated 1em at 28px (+1px border)", 28 + 1, surface.paddingTop)

        layoutRequests = 0
        deliver!!.invoke("ha-card { font-size: 28px !important; opacity: 0.8; }")
        ShadowLooper.idleMainLooper()
        assertEquals("same winning em again does not request layout", 0, layoutRequests)
    }

    /**
     * Regression guards from re-check:
     * 1. Absolute CSS units (`pt`, `pc`, `cm`, `mm`, `in`, `q`) in `font-size` drive `em` in `styles.card` and `card_mod`.
     * 2. Stack `:host { --ha-card-border-width: 0px }` and panel view `0px` override theme `em` border/radius on `button-card`.
     * 3. Uniform multi-token theme `ha-card-border-width: 4px 4px` resolves to `4px` (not fallback `1px`).
     * 4. Invalid border math functions (`min(0, 2px)`, `clamp(1px, 2px)`, `min(4px, 50%)`) drop before the cascade.
     */
    @Test fun absoluteFontUnitsStackAndPanelZeroMultiTokenThemeWidthAndInvalidBorderMath() {
        // 1. Absolute units in button-card styles.card font-size (`18pt` = 24px).
        val ptBtn = surfaceCard(
            """{"type":"custom:button-card","entity":"light.hall","styles":{"card":[{"font-size":"18pt"},{"border-radius":"1em"},{"box-shadow":"0 0 1em red"}]}}""",
            theme(),
        )
        assertEquals("18pt -> 24px corner radius", 24f, ptBtn.borderSurface!!.cornerRadius, 0.05f)
        assertEquals("18pt -> 24px fontSizeSp", 24f, ptBtn.activeCardMod.fontSizeSp!!, 0.05f)
        assertEquals("1.5pc -> 24px", 24f, ThemeResolver.parseCardMod("ha-card { font-size: 1.5pc; border-radius: 1em; }").borderRadiusDp!!, 0.05f)
        assertEquals("0.25in -> 24px", 24f, ThemeResolver.parseCardMod("ha-card { font-size: 0.25in; border-radius: 1em; }").borderRadiusDp!!, 0.05f)
        assertEquals("2.54cm -> 96px", 96f, ThemeResolver.parseCardMod("ha-card { font-size: 2.54cm; border-radius: 1em; }").borderRadiusDp!!, 0.05f)
        assertEquals("25.4mm -> 96px", 96f, ThemeResolver.parseCardMod("ha-card { font-size: 25.4mm; border-radius: 1em; }").borderRadiusDp!!, 0.05f)
        assertEquals("101.6q -> 96px", 96f, ThemeResolver.parseCardMod("ha-card { font-size: 101.6q; border-radius: 1em; }").borderRadiusDp!!, 0.05f)

        // 2. Stack `:host { --ha-card-border-width: 0px; --ha-card-border-radius: 0px }` and panel view 0 stay 0 on button-card.
        val emTheme = theme("ha-card-border-width" to "0.25em", "ha-card-border-radius" to "1em")
        val stackJson = """{"type":"vertical-stack","card_mod":{"style":":host { --ha-card-border-width: 0px; --ha-card-border-radius: 0px; }"},"cards":[{"type":"custom:button-card","entity":"light.hall"}]}"""
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        val session = vv.useTestSession()
        val stackView = vv.buildCard(LovelaceParser.parseCard(JSONObject(stackJson)), testContext(activity, store, theme = emTheme, session = session), false)
        activity.setContentView(stackView)
        ShadowLooper.idleMainLooper()
        val stackBtn = all(stackView).filterIsInstance<CardSurface>().first { it.cardType == "custom:button-card" }
        assertEquals("stack --ha-card-border-width: 0px kept on button-card", 0, stackBtn.drawnBorderSides[0])
        assertEquals("stack --ha-card-border-radius: 0px kept on button-card", 0f, stackBtn.borderSurface!!.cornerRadius, 0.001f)

        val panelTheme = emTheme.withCardShape(mapOf("ha-card-border-width" to "0px", "ha-card-border-radius" to "0px"))
        val panelBtn = panelTheme.sizedFor("custom:button-card")
        assertEquals("panel 0px border kept on button-card", 0f, panelBtn.cardBorderWidthDp, 0.001f)
        assertEquals("panel 0px radius kept on button-card", 0f, panelBtn.cardBorderRadiusDp, 0.001f)
        val panelShifted = panelTheme.withCardEm(28f)
        assertEquals("panel 0px border kept after withCardEm", 0f, panelShifted.cardBorderWidthDp, 0.001f)
        assertEquals("panel 0px radius kept after withCardEm", 0f, panelShifted.cardBorderRadiusDp, 0.001f)

        // 3. Theme `ha-card-border-width: 4px 4px` resolves to 4px (not 1px fallback).
        val twoTokenTheme = theme("ha-card-border-width" to "4px 4px")
        assertEquals("theme ha-card-border-width: 4px 4px is 4px", 4f, twoTokenTheme.cardBorderWidthDp, 0.001f)
        assertEquals("theme ha-card-border-width: 4px 4px drawn on tile", 4, surfaceCard("""{"type":"tile","entity":"light.hall"}""", twoTokenTheme).drawnBorderSides[0])

        // 4. Invalid border-width math functions drop before cascade, leaving earlier 6px intact.
        for (bad in listOf("min(0, 2px)", "clamp(1px, 2px)", "min(4px, 50%)", "calc(12)", "calc(8px+4px)")) {
            val mod = ThemeResolver.parseCardMod("ha-card { border-width: 6px; border-width: $bad; }")
            assertEquals("$bad dropped before cascade", 6f, mod.borderWidthDp!!, 0.001f)
        }
        // `min(4px, infinity * 1px)` is unread (browser) in engine just like site and audit checkers.
        assertEquals(dev.glassworks.engine.vitro.theme.CssShadow.Kind.BROWSER, dev.glassworks.engine.vitro.theme.CssShadow.kind("0 0 min(4px, infinity * 1px) red"))
        assertEquals(true, dev.glassworks.engine.vitro.compat.CardVariables.undrawnShape("--ha-card-border-radius", "min(calc(4px + 2px), 50%)"))
    }

    /**
     * Re-check guards:
     * 1. Viewport units (`vw`, `vh`, `dvh`, `vmin`, `vmax`) in `styles.card` `font-size` drive `em` corners and shadow.
     * 2. Multi-value theme/card-mod-card `border-width` (`4px 8px`, 3 and 4 sides) keeps first side (`4px`), not fallback `1px`.
     * 3. Theme/card-mod-card unread widths (`min(4px, 1vw)`, `env(x, 4px)`) keep legacy `4px`, not fallback `1px`.
     * 4. `ha-card { font-size: calc(-50% * -3); border-radius: 1em; }` evaluates to `21px`.
     * 5. Invalid theme `ha-card-border-width` (`4px red`, `calc(8px+4px)`, `min(0, 2px)`) draws HA's 3 px `medium`.
     * 6. `button-card` with fixed `px` radius does not re-parse or redraw its surface when only `font-size` changes.
     */
    @Test
    @Config(qualifiers = "w800dp-h480dp-mdpi")
    fun viewportFontSizeDrivesEmAndBorderFallbackAndSurfaceSkip() {
        // 1. Viewport units in styles.card font-size at 800x480: 3vw=24px, 3vh=14.4px, 3dvh=14.4px, 3vmin=14.4px, 3vmax=24px.
        for ((unit, expected) in listOf("3vw" to 24f, "3vh" to 14.4f, "3dvh" to 14.4f, "3vmin" to 14.4f, "3vmax" to 24f)) {
            val btn = surfaceCard(
                """{"type":"custom:button-card","entity":"light.hall","name":"Hall","styles":{"card":[{"font-size":"$unit"},{"border-radius":"1em"},{"box-shadow":"0 0 1em red"}]}}""",
                theme(),
            )
            assertEquals("$unit radius", expected, btn.borderSurface!!.cornerRadius, 0.05f)
            assertEquals("$unit shadow blur", expected, dev.glassworks.engine.vitro.theme.CssShadow.read(btn.activeCardMod.boxShadow!!, btn.activeCardMod.fontSizeSp!!)!!.single().lengths[2], 0.05f)
            val nameTv = all(btn).filterIsInstance<TextView>().first { it.text.toString() == "Hall" }
            assertEquals("$unit text size", expected, nameTv.textSize, 0.05f)
        }

        // 2. Multi-value theme and card-mod-card border-width keeps first side (`4px`), not fallback `1px`.
        for (w in listOf("4px 8px", "4px 8px 12px", "4px 8px 12px 16px")) {
            val t = theme("ha-card-border-width" to w)
            assertEquals("theme $w -> 4px", 4f, t.cardBorderWidthDp, 0.001f)
            val tm = theme("card-mod-theme" to "T", "card-mod-card" to "ha-card { border-width: $w; }")
            assertEquals("card-mod-card $w -> 4px", 4f, tm.cardBorderWidthDp, 0.001f)
        }

        // 3. Unread valid CSS widths keep legacy `4px`, not fallback `1px`.
        for (w in listOf("min(4px, 1vw)", "env(x, 4px)")) {
            assertEquals("theme $w -> 4px", 4f, theme("ha-card-border-width" to w).cardBorderWidthDp, 0.001f)
            assertEquals("card-mod-card $w -> 4px", 4f, theme("card-mod-theme" to "T", "card-mod-card" to "ha-card { border-width: $w; }").cardBorderWidthDp, 0.001f)
        }

        // 4. Negative percentage inside calc() product (`calc(-50% * -3)` = 150% = 21px).
        val negPct = ThemeResolver.parseCardMod("ha-card { font-size: calc(-50% * -3); border-radius: 1em; }")
        assertEquals("calc(-50% * -3) fontSizeSp", 21f, negPct.fontSizeSp!!, 0.01f)
        assertEquals("calc(-50% * -3) 1em radius", 21f, negPct.borderRadiusDp!!, 0.01f)

        // 5. Invalid theme border-width draws HA's 3px medium, not 1px.
        for (bad in listOf("4px red", "calc(8px+4px)", "min(0, 2px)")) {
            val t = theme("ha-card-border-width" to bad)
            assertEquals("$bad width", 0f, t.cardBorderWidthDp, 0.001f)
            assertEquals("$bad drawn", 3f, t.cardBorderDrawnDp!!, 0.001f)
            assertTrue("$bad initial", t.cardBorderInitial)
            assertEquals("$bad tile drawn 3px", 3, surfaceCard("""{"type":"tile","entity":"light.hall"}""", t).drawnBorderSides[0])
        }

        // 6. button-card with fixed px radius does not re-parse or redraw its surface when only font-size changes.
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        val session = vv.useTestSession()
        val fixedJson = """{"type":"custom:button-card","entity":"light.hall","name":"Hall","styles":{"card":[{"border-radius":"12px"},{"font-size":"20px"}]},"state":[{"value":"off","styles":{"card":[{"font-size":"16px"}]}}]}"""
        val view = vv.buildCard(LovelaceParser.parseCard(JSONObject(fixedJson)), testContext(activity, store, theme = theme(), session = session), false)
        activity.setContentView(view)
        ShadowLooper.idleMainLooper()
        val surf = all(view).filterIsInstance<CardSurface>().first { it.cardType == "custom:button-card" }
        val nameTv = all(view).filterIsInstance<TextView>().first { it.text.toString() == "Hall" }
        assertEquals(20f, nameTv.textSize, 0.05f)
        val bgBefore = surf.background
        val modBefore = surf.activeCardMod
        store.putLocal(EntityState("light.hall", "off", mapOf("friendly_name" to "Hall")))
        ShadowLooper.idleMainLooper()
        assertEquals("text size updates on state change", 16f, nameTv.textSize, 0.05f)
        assertSame("surface drawable not rebuilt", bgBefore, surf.background)
        assertSame("surface card_mod not re-parsed", modBefore, surf.activeCardMod)
    }

    /**
     * Relative `font-size` on `ha-card` (`100%`, `1em`, `120%`, `calc(100% + 2px)`):
     * resolves against `:host`'s computed font when `:host` sets one, else against what the card inherits from the page
     * (never a card's own `theme:` `--ha-font-size-m`, which sets the variable on the card, not the inherited font).
     */
    @Test fun relativeHaCardFontSizeUsesHostElseInheritedPageFont() {
        val relCases = listOf(
            "100%" to { base: Float -> base },
            "1em" to { base: Float -> base },
            "120%" to { base: Float -> base * 1.2f },
            "calc(100% + 2px)" to { base: Float -> base + 2f },
        )

        // 1. Plain 14 px page, no :host, no card theme.
        for ((expr, expected) in relCases) {
            val mod = ThemeResolver.parseCardMod("ha-card { font-size: $expr; border-radius: 1em; }")
            assertEquals("14px page $expr fontSizeSp", expected(14f), mod.fontSizeSp!!, 0.05f)
            assertEquals("14px page $expr 1em radius", expected(14f), mod.borderRadiusDp!!, 0.05f)
        }

        // 2. With :host (both !important and plain): direct ha-card relative size counts from :host's computed font.
        for (hostRule in listOf(":host { font-size: 20px !important; }", ":host { font-size: 20px; }")) {
            for ((expr, expected) in relCases) {
                val mod = ThemeResolver.parseCardMod("$hostRule ha-card { font-size: $expr; border-radius: 1em; }")
                assertEquals("$hostRule + $expr fontSizeSp", expected(20f), mod.fontSizeSp!!, 0.05f)
                assertEquals("$hostRule + $expr 1em radius", expected(20f), mod.borderRadiusDp!!, 0.05f)
            }
        }

        // 3. Page at 14 px, tile with its own `theme: Large` (`ha-font-size-m: 20px`):
        // without :host -> inherits 14 px from page; with :host -> uses :host's computed font (18 px, not Large's 20 px).
        val catalog = ThemeCatalog.parse(
            JSONObject().put(
                "themes",
                JSONObject()
                    .put("Page14", JSONObject().put("a", "b"))
                    .put("Page20", JSONObject().put("ha-font-size-m", "20px"))
                    .put("Large", JSONObject().put("ha-font-size-m", "20px").put("ha-card-border-radius", "1em"))
                    .put("Small", JSONObject().put("ha-font-size-m", "10px")),
            ),
        )
        fun themedCardOnPage(pageThemeName: String, cardThemeName: String?, style: String): CardSurface {
            val vv = VitroView(activity, store, 0xFF000000.toInt())
            vv.setThemes(catalog)
            vv.setUserTheme(pageThemeName, true)
            val session = vv.useTestSession()
            // `entity` is in NativeOptions.themedCards (calls applyThemesOnElement in HA).
            val card = JSONObject().put("type", "entity").put("entity", "light.hall")
                .put("card_mod", JSONObject().put("style", style))
            if (cardThemeName != null) card.put("theme", cardThemeName)
            val pageTheme = ThemeResolver.resolve(catalog, true, pageThemeName)
            val view = vv.buildCard(LovelaceParser.parseCard(card), testContext(activity, store, theme = pageTheme, session = session), false)
            ShadowLooper.idleMainLooper()
            return all(view).filterIsInstance<CardSurface>().first { it.cardType == "entity" }
        }

        for ((expr, expected) in relCases) {
            // Card theme Large on 14 px page, no :host -> 14 px base (both explicit border-radius: 1em and theme --ha-card-border-radius: 1em).
            val cardExplicit = themedCardOnPage("Page14", "Large", "ha-card { font-size: $expr; border-radius: 1em; }")
            assertEquals("Page14 + theme:Large + $expr explicit 1em", expected(14f), cardExplicit.borderSurface!!.cornerRadius, 0.05f)
            val cardThemeRadius = themedCardOnPage("Page14", "Large", "ha-card { font-size: $expr; }")
            assertEquals("Page14 + theme:Large + $expr theme 1em", expected(14f), cardThemeRadius.borderSurface!!.cornerRadius, 0.05f)

            // Card theme Large on 14 px page WITH :host { font-size: 18px !important } -> 18 px base (not 14, not 20).
            val cardHost = themedCardOnPage("Page14", "Large", ":host { font-size: 18px !important; } ha-card { font-size: $expr; border-radius: 1em; }")
            assertEquals("Page14 + theme:Large + :host 18px + $expr", expected(18f), cardHost.borderSurface!!.cornerRadius, 0.05f)

            // Card theme Small (10px) on 20 px page, no :host -> inherits 20 px from page.
            val cardOn20 = themedCardOnPage("Page20", "Small", "ha-card { font-size: $expr; border-radius: 1em; }")
            assertEquals("Page20 + theme:Small + $expr", expected(20f), cardOn20.borderSurface!!.cornerRadius, 0.05f)
        }
    }

    /**
     * Regression guards for #5654 review findings:
     * 1. button-card `:host { font-size: 16.8px }` + `styles.card: [{font-size: 100%}, {border-radius: 1em}, {padding: 1em}]` -> text, radius and padding all use 16.8 px.
     * 2. button-card `card_mod.class: wide` + `ha-card.button-card-main.wide { font-size: 28px; border-radius: 1em }` preserves specificity (0,2,1) and wins over 1.2rem.
     * 3. Theme `card-mod-card: ha-card { font-size: 28px; font-size: var(--missing); border-radius: 1em }` inherits 14 px.
     * 4a. Card `ha-card { font-size: inherit / unset / var(--missing) }` overrides a theme `card-mod-card` 28 px font-size instead of falling back to it.
     * 4b. Stack `:host { margin: 1em }` under a theme `card-mod-card: ha-card { font-size: 28px }` stays at 14 px (stacks have no ha-card).
     */
    @Test fun reviewFindingsHostInlineButtonClassSheetMissingInheritResetAndStackMargin() {
        // 1. button-card :host 16.8px + styles.card font-size 100% -> text, radius, padding all 16.8 px.
        val hostBtnJson = """{"type":"custom:button-card","entity":"light.hall","name":"Hall","styles":{"card":[{"font-size":"100%"},{"border-radius":"1em"},{"padding":"1em"}]},"card_mod":{"style":":host { font-size: 16.8px; }"}}"""
        val vv1 = VitroView(activity, store, 0xFF000000.toInt())
        val hostBtnView = vv1.buildCard(LovelaceParser.parseCard(JSONObject(hostBtnJson)), testContext(activity, store, theme = theme(), session = vv1.useTestSession()), false)
        activity.setContentView(hostBtnView)
        ShadowLooper.idleMainLooper()
        hostBtnView.measure(MeasureSpec.makeMeasureSpec(200, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        hostBtnView.layout(0, 0, hostBtnView.measuredWidth, hostBtnView.measuredHeight)
        val hostBtnSurf = all(hostBtnView).filterIsInstance<CardSurface>().first { it.cardType == "custom:button-card" }
        val hostBtnName = all(hostBtnView).filterIsInstance<TextView>().first { it.text.toString() == "Hall" }
        assertEquals("text uses :host 16.8px", 16.8f, hostBtnName.textSize, 0.05f)
        assertEquals("radius uses :host 16.8px", 16.8f, hostBtnSurf.borderSurface!!.cornerRadius, 0.05f)
        assertEquals("padding uses :host 16.8px (+1px border)", 17 + 1, hostBtnSurf.paddingTop)

        // 2. button-card card_mod.class: wide + ha-card.button-card-main.wide (0,2,1) beats 1.2rem (0,1,1).
        val clsBtn = surfaceCard(
            """{"type":"custom:button-card","entity":"light.hall","card_mod":{"class":"wide","style":"ha-card.button-card-main.wide { font-size: 28px; border-radius: 1em; }"}}""",
            theme(),
        )
        assertEquals("ha-card.button-card-main.wide beats 1.2rem", 28f, clsBtn.borderSurface!!.cornerRadius, 0.05f)

        // 3. Theme sheet `font-size: 28px; font-size: var(--missing); border-radius: 1em` inherits 14 px.
        val missingTheme = theme("card-mod-theme" to "T", "card-mod-card" to "ha-card { font-size: 28px; font-size: var(--missing); border-radius: 1em; }")
        assertEquals("failed var(--missing) wins cascade -> 14px", 14f, missingTheme.cardBorderRadiusDp, 0.05f)
        assertNull("failed var(--missing) leaves fontSizeSp null", missingTheme.cardMod.fontSizeSp)

        // 4a. Card `font-size: inherit / unset / var(--missing)` resets theme `card-mod-card` 28 px back to 14 px.
        val bigTheme = theme("card-mod-theme" to "T", "card-mod-card" to "ha-card { font-size: 28px; }", "ha-card-border-radius" to "1em")
        assertEquals("baseline theme 28px", 28f, bigTheme.cardBorderRadiusDp, 0.05f)
        for (reset in listOf("inherit", "unset", "var(--missing)")) {
            val ownRadius = surfaceCard("""{"type":"tile","entity":"light.hall","card_mod":{"style":"ha-card { font-size: $reset; border-radius: 1em; }"}}""", bigTheme)
            assertEquals("tile $reset + border-radius: 1em -> 14px", 14f, ownRadius.borderSurface!!.cornerRadius, 0.05f)
            val themeRadius = surfaceCard("""{"type":"tile","entity":"light.hall","card_mod":{"style":"ha-card { font-size: $reset; }"}}""", bigTheme)
            assertEquals("tile $reset + theme 1em radius -> 14px", 14f, themeRadius.borderSurface!!.cornerRadius, 0.05f)
        }

        // 4b. vertical-stack `:host { margin: 1em }` under theme `card-mod-card: ha-card { font-size: 28px }` stays 14 px.
        val stackJson = """{"type":"vertical-stack","card_mod":{"style":":host { margin: 1em; }"},"cards":[{"type":"tile","entity":"light.hall"}]}"""
        val stackMod = ThemeResolver.cardStyleForLayout(JSONObject(stackJson), bigTheme.vars, bigTheme)
        assertEquals("stack :host margin 1em uses page 14px, not theme ha-card 28px", 14f, stackMod.marginInsets!!.top, 0.05f)
    }
}
