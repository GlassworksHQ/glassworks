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
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.model.LovelaceResourceList
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import dev.glassworks.engine.vitro.ui.effectiveTheme
import dev.glassworks.engine.vitro.ui.renderView
import dev.glassworks.engine.vitro.ui.surfaceCorners
import dev.glassworks.engine.vitro.ui.viewTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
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
            // A size the style gives the card's text counts before the 1.2rem, on any card.
            for (own in listOf(
                """{"type":"custom:button-card","entity":"light.hall","card_mod":{"style":"ha-card { border-radius: 2em; font-size: 14px; }"}}""",
                """{"type":"custom:button-card","entity":"light.hall","styles":{"card":[{"font-size":"14px"},{"border-radius":"2em"}]}}""",
                """{"type":"tile","entity":"light.hall","card_mod":{"style":"ha-card { border-radius: 2em; font-size: 14px; }"}}""",
            )) assertEquals("$vars: $own", 28f, build(own).activeCardMod.borderRadiusDp!!, 0.05f)
            for ((size, want) in listOf("" to 33.6f, "font-size: 14px;" to 28f)) {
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
}
