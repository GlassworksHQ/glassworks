/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.vitro.cards.CustomButtonCardView
import dev.glassworks.engine.vitro.cards.HaErrorCardView
import dev.glassworks.engine.vitro.cards.LegacyWeatherCardView
import dev.glassworks.engine.vitro.cards.SwipeCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ContainedCard
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs

/**
 * custom:button-card, swipe-card, weather-card and HA's error card drawn natively, at the geometry HA's frontend gives
 * them (button-card v7.0.1 measured in HA 2026.11's frontend on 2026-11-24: Chromium, 200 or 300 CSS px wide, dark
 * theme). At mdpi one dp is one CSS px. The panels draw HA in GeckoView, whose `line-height: normal` line for
 * button-card's 16.8 px Roboto is 22 px at mdpi where Chromium's is 20 (`CssLineBoxSpan.normalLine`; 33 device px at
 * the S1's 1.5x, [theCardIsAsTallAsGeckoViewMakesIt]): a button-card's numbers below are Chromium's with each such line
 * taken 2 px taller.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ButtonCardViewTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = ArrayList<String>()

    /** weather-card's icon folder, on loopback: a unit test never reaches the card's CDN. */
    private val iconRequests = CopyOnWriteArrayList<String>()
    private val icons = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            iconRequests += ex.requestURI.path
            val svg = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><circle cx="5" cy="5" r="4" fill="#fc0"/></svg>""".toByteArray()
            ex.responseHeaders.add("Content-Type", "image/svg+xml")
            ex.sendResponseHeaders(200, svg.size.toLong())
            ex.responseBody.use { it.write(svg) }
        }
        start()
    }

    @After
    fun stopIcons() = icons.stop(0)

    /** One it asked would answer for the next test's in this process. */
    @After
    fun noQuestionOpen() {
        dev.glassworks.engine.vitro.cards.HaConfirmDialog.lastShown?.dismiss()
        dev.glassworks.engine.vitro.cards.HaConfirmDialog.forget()
    }

    private fun ctx(admin: Boolean = false) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { d, s, data, _ -> calls += "$d.$s ${data ?: ""}" }, navigate = {},
        openMoreInfo = { calls += "more-info $it" }, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        haUser = { JSONObject().put("is_admin", admin) },
    )

    private fun put(id: String, state: String, vararg attrs: Pair<String, Any?>) =
        store.putLocal(EntityState(id, state, mapOf(*attrs)))

    private fun button(json: String, width: Int = 200): CustomButtonCardView {
        val v = CustomButtonCardView(ctx(), LovelaceParser.parseCard(JSONObject(json)))
        activity.setContentView(v, ViewGroup.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT))
        layout(v, width)
        return v
    }

    /** button-card sets `styles.card` on `ha-card` itself: a variable the page doesn't have makes a property `unset` (#4293). */
    @Test fun aStyleWhoseVariableIsMissingIsUnset() {
        put("light.a", "on")
        fun card(vararg styles: String) = button("""{"type": "custom:button-card", "entity": "light.a", "styles": {"card": [${styles.joinToString { "{$it}" }}]}}""")
        fun surface(v: View) = all(v).filterIsInstance<CardSurface>().first { it.background != null || it.activeCardMod.backgroundColor != null }
        fun fill(vararg styles: String) = surface(card(*styles)).activeCardMod.backgroundColor
        for (name in listOf("background", "background-color")) {
            assertEquals(name, 0, fill(""""$name": "var(--not-there)""""))
            assertEquals("$name with a fallback", 0xFFFF0000.toInt(), fill(""""$name": "var(--not-there, red)""""))
            assertEquals("$name from the card", 0xFFFF0000.toInt(), fill(""""--x": "red"""", """"$name": "var(--x)""""))
            assertEquals("$name from a variable only ha-card reads", 0, fill(""""$name": "var(--ha-card-background)""""))
        }
        assertEquals("one button-card sets itself", null, fill(""""background": "rgba(var(--button-card-light-color-x), 0.2)""""))
        assertEquals("no line, the card's own", null, fill(""""opacity": "1""""))
        assertEquals(0f, surface(card(""""border-radius": "var(--not-there)"""")).activeCardMod.borderRadiusDp)
        // Above and below alone: the icon's size goes by the card's width.
        val padded = card(""""padding": "20px 0"""")
        val bare = card(""""padding": "var(--not-there)"""")
        assertEquals("no padding", padded.height - 40, bare.height)
        assertEquals("a side of its own", padded.height - 20, card(""""padding": "20px 0"""", """"padding-top": "var(--not-there)"""").height)
    }

    /** The same in the lists of what's in the card, which button-card puts on each element (`styleMap`). */
    @Test fun aPartsStyleWhoseVariableIsMissingIsUnset() {
        put("light.a", "on", "friendly_name" to "Lamp", "rgb_color" to listOf(255, 0, 0))
        fun card(styles: String) = button("""{"type": "custom:button-card", "entity": "light.a", "color": "rgb(255, 0, 0)", "styles": {$styles}}""")
        val ink = text(card(""), "Lamp").currentTextColor
        val plain = card("")
        assertEquals("the icon's own", 0xFFFF0000.toInt(), icon(plain).tintColor)
        assertEquals("the text's around it", ink, icon(card(""""icon": [{"color": "var(--not-there)"}]""")).tintColor)
        assertEquals("the cell's", 0xFF00FF00.toInt(), icon(card(""""img_cell": [{"color": "#00ff00"}], "icon": [{"color": "var(--not-there)"}]""")).tintColor)
        assertEquals("a fallback", 0xFF0000FF.toInt(), icon(card(""""icon": [{"color": "var(--not-there, #0000ff)"}]""")).tintColor)
        assertEquals("the card's", 0xFF00FF00.toInt(), text(card(""""card": [{"color": "#00ff00"}], "name": [{"color": "var(--not-there)"}]"""), "Lamp").currentTextColor)
        assertEquals("the page's size, not 1.2rem", 14f, text(card(""""card": [{"font-size": "var(--not-there)"}]"""), "Lamp").textSize, 0.01f)
        assertEquals("the card's size", 20f, text(card(""""card": [{"font-size": "20px"}], "name": [{"font-size": "var(--not-there)"}]"""), "Lamp").textSize, 0.01f)
        assertEquals("the card's capitals", "LAMP", text(card(""""card": [{"text-transform": "uppercase"}], "name": [{"text-transform": "var(--not-there)"}]"""), "LAMP").text.toString())
        assertEquals("opaque", 1f, text(card(""""name": [{"opacity": "var(--not-there)"}]"""), "Lamp").alpha)
        val wrapped = button("""{"type": "custom:button-card", "entity": "light.a", "name": "Desk lamp", "styles": {"name": [{"white-space": "var(--not-there)"}]}}""")
        assertEquals("no .ellipsis", Int.MAX_VALUE, text(wrapped, "Desk lamp").maxLines)
    }

    /** One the card, the theme or Home Assistant's page does have is that value, in every property of a part. */
    @Test fun aPartsVariablesAreFilledIn() {
        put("light.a", "on", "friendly_name" to "Lamp")
        fun card(styles: String) = button("""{"type": "custom:button-card", "entity": "light.a", "styles": {$styles}}""")
        fun same(what: String, vars: String, plain: String) {
            val a = card(vars)
            val b = card(plain)
            assertEquals("$what: the height", b.height, a.height)
            assertEquals("$what: the icon", box(b, icon(b)), box(a, icon(a)))
            assertEquals("$what: the name", box(b, text(b, "Lamp")), box(a, text(a, "Lamp")))
        }
        same("the icon's width", """"card": [{"--size": "24px"}], "icon": [{"width": "var(--size)"}]""", """"icon": [{"width": "24px"}]""")
        same("a part's own", """"icon": [{"--size": "24px"}, {"width": "var(--size)"}]""", """"icon": [{"width": "24px"}]""")
        same("the name's padding, Home Assistant's", """"name": [{"padding": "var(--ha-space-4) 0"}]""", """"name": [{"padding": "16px 0"}]""")
        same("the grid's gap", """"card": [{"--gap": "20px"}], "grid": [{"row-gap": "var(--gap)"}]""", """"grid": [{"row-gap": "20px"}]""")
        val name = text(card(""""card": [{"--o": "0.4"}], "name": [{"opacity": "var(--o)"}]"""), "Lamp")
        assertEquals(0.4f, name.alpha, 0.001f)
    }

    private fun styled(styles: String, more: String = "", width: Int = 200): CustomButtonCardView {
        put("light.a", "on", "friendly_name" to "Lamp")
        return button("""{"type": "custom:button-card", "entity": "light.a", "color": "rgb(255, 0, 0)", $more "styles": {$styles}}""", width)
    }

    /** `ha-card` > `#container` (`grid`) > `#img-cell` > the icon, and `#container` > the texts: each has the variables of what it's in. */
    @Test fun aPartHasTheVariablesOfWhatItsIn() {
        fun iconWidth(styles: String) = icon(styled(styles)).width
        val wanted = iconWidth(""""icon": [{"width": "24px"}]""")
        for (around in listOf("card", "grid", "img_cell")) assertEquals(around, wanted, iconWidth(""""$around": [{"--lamp-size": "24px"}], "icon": [{"width": "var(--lamp-size)"}]"""))
        assertEquals("the nearest", wanted, iconWidth(""""card": [{"--s": "80px"}], "img_cell": [{"--s": "24px"}], "icon": [{"width": "var(--s)"}]"""))
        assertEquals("one made of the card's", wanted, iconWidth(""""card": [{"--a": "24px"}], "grid": [{"--b": "var(--a)"}], "icon": [{"width": "var(--b)"}]"""))
        assertEquals("not a neighbor's", iconWidth(""""icon": [{"width": "auto"}]"""), iconWidth(""""name": [{"--s": "24px"}], "icon": [{"width": "var(--s)"}]"""))
        val blue = 0xFF0000FF.toInt()
        for (part in listOf("name", "state", "label")) {
            val card = styled(""""grid": [{"--ink": "#0000ff"}], "$part": [{"color": "var(--ink)"}]""", """"show_state": true, "state_display": "Here", "label": "Below", "show_label": true,""")
            assertEquals(part, blue, text(card, mapOf("name" to "Lamp", "state" to "Here", "label" to "Below").getValue(part)).currentTextColor)
        }
        val field = styled(""""grid": [{"--ink": "#0000ff"}], "custom_fields": {"f": [{"color": "var(--ink)"}]}""", """"custom_fields": {"f": "Field"},""")
        assertEquals("a field", blue, text(field, "Field").currentTextColor)
    }

    /** A variable that names one that isn't there isn't there itself, and the order of a list doesn't matter. */
    @Test fun aPartsOwnVariablesAreWorkedOutTogether() {
        fun ink(vararg lines: String) = text(styled(""""card": [{"color": "#00ff00"}], "name": [${lines.joinToString { "{$it}" }}]"""), "Lamp").currentTextColor
        val (red, green) = 0xFFFF0000.toInt() to 0xFF00FF00.toInt()
        assertEquals("the fallback", red, ink(""""--ink": "var(--optional-brand)"""", """"color": "var(--ink, #ff0000)""""))
        assertEquals("none: the card's", green, ink(""""--ink": "var(--optional-brand)"""", """"color": "var(--ink)""""))
        assertEquals("a later one", red, ink(""""color": "var(--a)"""", """"--a": "var(--b)"""", """"--b": "#ff0000""""))
        assertEquals("a circle", red, ink(""""--a": "var(--b)"""", """"--b": "var(--a)"""", """"color": "var(--a, #ff0000)""""))
        fun fill(vararg lines: String) = all(styled(""""card": [${lines.joinToString { "{$it}" }}]""")).filterIsInstance<CardSurface>().first().activeCardMod.backgroundColor
        assertEquals("the card's own too", red, fill(""""--bg": "var(--optional-brand)"""", """"background": "var(--bg, #ff0000)""""))
        assertEquals("in any order", red, fill(""""--a": "var(--b)"""", """"--b": "#ff0000"""", """"background": "var(--a)""""))
    }

    /** `!important`, then the later line: for a shorthand and its longhands too. */
    @Test fun anImportantShorthandGoesOverItsLonghands() {
        fun gap(vararg lines: String): Int {
            val card = styled(""""grid": [${lines.joinToString { "{$it}" }}]""", """"show_state": true, "state_display": "Here",""")
            return box(card, text(card, "Here")).top - box(card, text(card, "Lamp")).bottom
        }
        val none = gap()
        assertEquals("the important one", none + 16, gap(""""gap": "16px !important"""", """"row-gap": "var(--missing)""""))
        assertEquals("the later one", none + 16, gap(""""row-gap": "4px"""", """"gap": "16px""""))
        assertEquals("the longhand after it", none + 4, gap(""""gap": "16px"""", """"row-gap": "4px""""))
        assertEquals("an important longhand", none + 4, gap(""""row-gap": "4px !important"""", """"gap": "16px""""))
        assertEquals("the other axis", none + 16, gap(""""gap": "16px"""", """"column-gap": "4px""""))
        fun height(part: String, vararg lines: String) = styled(""""$part": [${lines.joinToString { "{$it}" }}]""").height
        for (part in listOf("card", "name")) {
            assertEquals("$part: padding", height(part, """"padding": "20px 0""""), height(part, """"padding": "20px 0 !important"""", """"padding-top": "2px""""))
            assertEquals("$part: an important side", height(part, """"padding": "2px 0 20px"""") , height(part, """"padding-top": "2px !important"""", """"padding": "20px 0""""))
        }
        assertEquals("margin", height("name", """"margin": "20px 0""""), height("name", """"margin": "20px 0 !important"""", """"margin-top": "2px""""))
        fun border(vararg lines: String) = all(styled(""""card": [${lines.joinToString { "{$it}" }}]""")).filterIsInstance<CardSurface>().first().activeCardMod.borderWidthDp
        assertEquals("border", 6f, border(""""border": "6px solid red !important"""", """"border-width": "1px""""))
        assertEquals("no style", 0f, border(""""border-style": "none !important"""", """"border": "6px solid red""""))
    }

    /** `--icon-…` is what other cards set on themselves. On a button-card one that isn't there is missing. */
    @Test fun aNameAnotherCardSetsIsMissingOnAButtonCard() {
        val ink = text(styled(""), "Lamp").currentTextColor
        for (name in listOf("icon-missing-brand", "state-missing-brand", "tile-color", "title-color"))
            assertEquals(name, ink, icon(styled(""""icon": [{"color": "var(--$name)"}]""")).tintColor)
        assertEquals("a fallback", 0xFF0000FF.toInt(), icon(styled(""""icon": [{"color": "var(--icon-missing-brand, #0000ff)"}]""")).tintColor)
        val fill = all(styled(""""card": [{"background": "var(--icon-missing-brand)"}]""")).filterIsInstance<CardSurface>().first().activeCardMod.backgroundColor
        assertEquals("the card's fill", 0, fill)
    }

    /** `#overlay` is beside `ha-card`: what the card's list sets isn't there, the host's own is. */
    @Test fun theLockHasTheHostsVariables() {
        fun lock(card: String, lock: String) = all(styled(""""card": [$card], "lock": [{"color": "$lock"}]""", """"lock": {"enabled": true},"""))
            .filterIsInstance<MdiIconView>().single { it.icon == "mdi:lock-outline" }.tintColor
        assertEquals("not the card's", 0xFFFF00FF.toInt(), lock("""{"--ink": "#00ff00"}""", "var(--ink, #ff00ff)"))
        assertEquals("the host's", 0xFFFF0000.toInt(), lock("""{"--button-card-color": "#00ff00"}""", "var(--button-card-color)"))
        assertEquals("missing: the text's around the card", lock("", "inherit"), lock("""{"color": "#00ff00"}""", "var(--not-there)"))
    }

    /** `--button-card-color` is on the host, so a name of the card's list can be made of it, and it follows the state. */
    @Test fun aNameMadeOfTheButtonsColorFollowsIt() {
        put("light.a", "on", "friendly_name" to "Lamp")
        val card = button("""{"type": "custom:button-card", "entity": "light.a", "state": [{"value": "on", "color": "#ff0000"}, {"value": "off", "color": "#00ff00"}],
            "styles": {"card": [{"--my-ink": "var(--button-card-color)"}], "name": [{"color": "var(--my-ink, #0000ff)"}]}}""")
        assertEquals(0xFFFF0000.toInt(), text(card, "Lamp").currentTextColor)
        put("light.a", "off", "friendly_name" to "Lamp")
        layout(card, 200)
        assertEquals(0xFF00FF00.toInt(), text(card, "Lamp").currentTextColor)
        assertEquals("the card's own goes over the host's", 0xFF0000FF.toInt(),
            text(styled(""""card": [{"--button-card-color": "#0000ff"}], "name": [{"color": "var(--button-card-color)"}]"""), "Lamp").currentTextColor)
    }

    @Test fun theCardsDisplayOverflowAndAnimationTakeVariables() {
        fun surface(lines: List<String>) = all(styled(""""card": [${lines.joinToString { "{$it}" }}]""")).filterIsInstance<CardSurface>().first()
        assertEquals("display", View.GONE, surface(listOf(""""--d": "none"""", """"display": "var(--d)"""")).visibility)
        assertEquals("missing", View.VISIBLE, surface(listOf(""""display": "var(--d)"""")).visibility)
        // What runs out of the card shows, or is cut at its edge.
        fun shows(vararg lines: String) = surface(lines.toList()).contentSpills
        assertTrue("overflow", shows(""""--o": "visible"""", """"overflow": "var(--o)""""))
        assertTrue("missing: visible, its first value", shows(""""overflow": "var(--o)""""))
        assertFalse(shows(""""--o": "hidden"""", """"overflow": "var(--o)""""))
        val turning = styled(""""card": [{"--a": "rotating 2s linear infinite"}, {"animation": "var(--a)"}]""")
        shadowOf(Looper.getMainLooper()).idleFor(500, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertTrue("animation", all(turning).filterIsInstance<CardSurface>().first().rotation != 0f)
    }

    /** The icon's list and the picture's are one style: a later `inherit` takes the icon's value back. */
    @Test fun thePicturesListGoesOverTheIconsBeforeItsNamesCount() {
        fun width(picture: String): Int {
            val card = styled(""""card": [{"--x": "30px"}], "icon": [{"--x": "80px"}], "entity_picture": [$picture{"width": "var(--x)"}]""", """"show_entity_picture": true, "entity_picture": "/local/a.png",""")
            return all(card).filterIsInstance<android.widget.ImageView>().first { it.visibility == View.VISIBLE }.width
        }
        assertEquals("the icon's", 80, width(""))
        assertEquals("inherit: the card's", 30, width("""{"--x": "inherit"}, """))
        assertEquals("its own", 50, width("""{"--x": "50px"}, """))
    }

    /** `var(--missing, unset)` is the keyword, not a value that says "unset". */
    @Test fun aKeywordAsAFallbackIsThatKeyword() {
        fun name(vararg lines: String) = text(styled(""""card": [{"color": "#00ff00"}, {"font-size": "24px"}], "name": [${lines.joinToString { "{$it}" }}]"""), "Lamp")
        for (word in listOf("unset", "inherit", "revert")) {
            assertEquals(word, 0xFF00FF00.toInt(), name(""""color": "var(--no, $word)"""").currentTextColor)
            assertEquals(word, 24f, name(""""font-size": "var(--no, $word)"""").textSize, 0.01f)
        }
        assertEquals("medium", 16f, name(""""font-size": "var(--no, initial)"""").textSize, 0.01f)
        assertEquals("no padding", name().height, name(""""padding": "var(--no, initial)"""").height)
        val ink = text(styled(""), "Lamp").currentTextColor
        assertEquals("an icon's too", ink, icon(styled(""""icon": [{"color": "var(--no, unset)"}]""")).tintColor)
        assertEquals("a width", icon(styled(""""icon": [{"width": "auto"}]""")).width, icon(styled(""""icon": [{"width": "var(--no, unset)"}]""")).width)
    }

    /** `margin: auto` keeps the icon in the middle of its cell, whatever the cell says. A picture goes where it says, to the start if that's missing. */
    @Test fun aMissingAlignmentIsTheStartForAPictureAndNothingForAnIcon() {
        fun place(cell: String, more: String = "", part: String = """"icon": [{"width": "24px"}, {"height": "24px"}]"""): Rect {
            val card = styled(""""img_cell": [{"height": "90px"}, $cell], $part""", more)
            return box(card, if (more.isEmpty()) icon(card) else all(card).filterIsInstance<android.widget.ImageView>().first { it.visibility == View.VISIBLE })
        }
        val middle = place("""{"opacity": "1"}""")
        for (value in listOf("flex-start", "flex-end", "var(--not-there)")) for (name in listOf("justify-content", "align-items")) assertEquals("$name: $value", middle, place("""{"$name": "$value"}"""))
        val picture = """"show_entity_picture": true, "entity_picture": "/local/a.png","""
        fun left(value: String) = place("""{"justify-content": "$value"}""", picture, """"entity_picture": [{"width": "40px"}]""").left
        assertEquals(left("flex-start"), left("var(--not-there)"))
        assertTrue(left("center") > left("flex-start"))
        fun lock(name: String, value: String): Rect {
            val card = styled(""""lock": [{"$name": "$value"}]""", """"lock": {"enabled": true},""")
            return box(card, all(card).filterIsInstance<MdiIconView>().single { it.icon == "mdi:lock-outline" })
        }
        assertEquals("a lock's start", lock("justify-content", "flex-start"), lock("justify-content", "var(--not-there)"))
        assertEquals("it stretches, so the middle", lock("align-items", "center"), lock("align-items", "var(--not-there)"))
    }

    /** Most cards name no variable. Their lists are handed on as they are, and nothing is worked out for them. */
    @Test fun aListWithoutAVariableCostsNothing() {
        val around = lazy<Map<String, String>> { throw AssertionError("worked out for nothing") }
        val list = dev.glassworks.engine.vitro.cards.ButtonCardCss.part(JSONObject("""{"styles": {"name": [{"color": "red"}, {"padding": "4px"}]}}"""), null, "name")
        val kit = dev.glassworks.engine.vitro.cards.ButtonCardVars
        org.junit.Assert.assertSame(list, kit.filled(list, around))
        org.junit.Assert.assertSame(around, kit.inside(list, around))
    }

    /** The lines of a wrapping name in just the room [fits] takes, without what no reader sees. */
    private fun lines(name: String, fits: String, style: String = """{"white-space": "normal"}"""): List<String> {
        put("light.a", "on")
        val card = button(JSONObject("""{"type": "custom:button-card", "entity": "light.a", "styles": {"name": [$style]}}""").put("name", name).toString(), 400)
        val tv = text(card, name)
        val w = kotlin.math.ceil(android.text.Layout.getDesiredWidth(fits, tv.paint)).toInt() + 1 + tv.paddingLeft + tv.paddingRight
        tv.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        val l = tv.layout
        return (0 until l.lineCount).map { l.text.substring(l.getLineStart(it), l.getLineEnd(it)).filterNot { c -> c in "\u200b\u200e\u200f" }.trim() }
    }

    private fun aWrappedNameBreaksAfterAHyphen() {
        assertEquals(listOf("Long name that", "wraps when white-", "space is missing"), lines("Long name that wraps when white-space is missing", "wraps when white-"))
        assertEquals("semi-", lines("semi-automatic", "automatic").first())
        assertEquals("no room for the hyphen", listOf("a", "white-", "space"), lines("a white-space", "white-"))
        // Not where Unicode's rules keep them together.
        assertEquals(listOf("Room", "10-12"), lines("Room 10-12", "Room 10-"))
        assertEquals(listOf("Set", "-5"), lines("Set -5", "Set -"))
        assertEquals("a no-break hyphen", listOf("a", "white\u2011space"), lines("a white\u2011space", "white\u2011space"))
        assertEquals("after a Hebrew letter", listOf("\u05d0", "\u05d1\u05d9\u05ea-\u05e1\u05e4\u05e8"), lines("\u05d0 \u05d1\u05d9\u05ea-\u05e1\u05e4\u05e8", "\u05d1\u05d9\u05ea-\u05e1\u05e4\u05e8"))
        assertEquals("between characters", listOf("\u5ba2\u5385", "\u706f\u5149"), lines("\u5ba2\u5385\u706f\u5149", "\u5ba2\u5385"))
        assertEquals("on one line, a hyphen is no break", 1, lines("white-space", "white-space", "").size)
    }

    @Test fun aWrappedNameBreaksAfterAHyphenAt1() = aWrappedNameBreaksAfterAHyphen()
    @Test @Config(qualifiers = "tvdpi") fun aWrappedNameBreaksAfterAHyphenAt133() = aWrappedNameBreaksAfterAHyphen()
    @Test @Config(qualifiers = "hdpi") fun aWrappedNameBreaksAfterAHyphenAt15() = aWrappedNameBreaksAfterAHyphen()
    @Test @Config(qualifiers = "xhdpi") fun aWrappedNameBreaksAfterAHyphenAt2() = aWrappedNameBreaksAfterAHyphen()
    @Test @Config(qualifiers = "420dpi") fun aWrappedNameBreaksAfterAHyphenAt2625() = aWrappedNameBreaksAfterAHyphen()

    /** The break is in what's drawn: the text stays, for TalkBack, and a state that keeps it on one line cuts it as before. */
    @Test fun aHyphensBreakGoesWithTheWrapping() {
        put("light.a", "on")
        val card = button("""{"type": "custom:button-card", "entity": "light.a", "name": "An extra-long name for this-and-that room",
            "styles": {"name": [{"white-space": "normal"}]}, "state": [{"value": "off", "styles": {"name": [{"white-space": "nowrap"}]}}]}""", 120)
        val name = text(card, "An extra-long name for this-and-that room")
        assertTrue(name.lineCount > 1)
        put("light.a", "off")
        layout(card, 120)
        assertEquals(1, name.lineCount)
        assertTrue("cut: ${name.layout.text}", '\u200b' !in name.layout.text && (name.layout.getEllipsisCount(0) > 0 || '\u2026' in name.layout.text))
        assertEquals("An extra-long name for this-and-that room", name.text.toString())
        put("light.a", "on")
        layout(card, 120)
        assertTrue(name.lineCount > 1 && '\u200b' in name.layout.text)
    }

    private fun layout(v: View, width: Int) {
        shadowOf(Looper.getMainLooper()).idle()
        v.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, width, v.measuredHeight)
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** [v]'s box in [root]'s coordinates (translation included). */
    private fun box(root: View, v: View): Rect {
        var x = 0f; var y = 0f
        var cur: View? = v
        while (cur != null && cur !== root) {
            x += cur.left + cur.translationX
            y += cur.top + cur.translationY
            cur = cur.parent as? View
        }
        return Rect(x.toInt(), y.toInt(), (x + v.width).toInt(), (y + v.height).toInt())
    }

    private fun text(root: View, t: String) = all(root).filterIsInstance<TextView>().single { it.visibility == View.VISIBLE && it.text.toString() == t }
    private fun icon(root: View) = all(root).filterIsInstance<MdiIconView>().first { it.visibility == View.VISIBLE }

    private fun near(what: String, expected: Float, actual: Int, tol: Float = 1.5f) =
        assertTrue("$what: HA $expected, Vitro $actual", abs(expected - actual) <= tol)

    @Test
    fun theDefaultVerticalCardMatchesHa() {
        put("light.desk_lamp", "on", "friendly_name" to "Desk lamp", "brightness" to 180)
        val card = button("""{"type": "custom:button-card", "entity": "light.desk_lamp"}""")
        // HA: card 200 x 117.19; icon 79.19 square at y 9; name 20 tall at y 88.19 (Chromium). GeckoView's name line is 22.
        near("height", 119.19f, card.measuredHeight)
        val ic = box(card, icon(card))
        near("icon width", 79.19f, ic.width())
        near("icon top", 9f, ic.top)
        val name = box(card, text(card, "Desk lamp"))
        near("name top", 88.19f, name.top)
        near("name height", 22f, name.height())
        // Amber, the light's state color (button-card ignores its rgb unless `color: auto`).
        assertEquals(0xFFFFC107.toInt(), icon(card).tintColor)
    }

    @Test
    fun stateLabelAndLayoutsMatchHa() {
        put("sensor.outdoor_temp", "7.4", "friendly_name" to "Outdoor temperature", "unit_of_measurement" to "°C", "state_class" to "measurement", "device_class" to "temperature")
        val vertical = button("""{"type": "custom:button-card", "entity": "sensor.outdoor_temp", "show_state": true}""")
        // Chromium: 137.19, the state at 108.19; the name's line and the state's are 2 px taller each in GeckoView.
        near("height", 141.19f, vertical.measuredHeight)
        near("state top", 110.19f, box(vertical, text(vertical, "7.4 °C")).top)
        // A sensor's icon is the text color: button-card's color for a domain HA doesn't color.
        assertEquals(0xFFE1E1E1.toInt(), icon(vertical).tintColor)
        val second = button("""{"type": "custom:button-card", "entity": "sensor.outdoor_temp", "layout": "icon_name_state2nd",
            "show_state": true, "show_label": true, "label": "Outside"}""", 300)
        // HA (Chromium): 300 x 86; columns 119.19 / 178.81; rows 20, 20, 20 from y 13. GeckoView's rows are 22.
        near("height", 92f, second.measuredHeight)
        near("name top", 13f, box(second, text(second, "Outdoor temperature")).top)
        near("state top", 35f, box(second, text(second, "7.4 °C")).top)
        near("label top", 57f, box(second, text(second, "Outside")).top)
        near("icon width", 47.67f, box(second, icon(second)).width())
    }

    @Test
    fun nameStateJoinsAndNoIconRowsShareTheHeight() {
        put("light.floor_lamp", "off", "friendly_name" to "Floor lamp")
        val joined = button("""{"type": "custom:button-card", "entity": "light.floor_lamp", "layout": "icon_name_state", "show_state": true}""", 300)
        text(joined, "Floor lamp: Off")
        near("height", 73.67f, joined.measuredHeight)
        val noIcon = button("""{"type": "custom:button-card", "entity": "light.floor_lamp", "show_icon": false, "show_state": true, "show_label": true, "label": "Lbl"}""")
        // HA (Chromium): 78 tall, name / state / label 20 each from y 9. GeckoView's lines are 22.
        near("height", 84f, noIcon.measuredHeight)
        near("label top", 53f, box(noIcon, text(noIcon, "Lbl")).top)
        // Inactive: button-card's --state-inactive-color is --state-icon-color.
        val off = button("""{"type": "custom:button-card", "entity": "light.floor_lamp"}""")
        assertEquals(0xFF44739E.toInt(), icon(off).tintColor)
    }

    @Test
    fun cardStylesSizeTheCard() {
        put("switch.coffee_maker", "off", "friendly_name" to "Coffee maker")
        val tiny = button("""{"type": "custom:button-card", "entity": "switch.coffee_maker", "show_icon": false,
            "styles": {"card": [{"height": "24px"}, {"font-size": "14px"}, {"padding": "3px"}]}}""")
        near("height", 24f, tiny.measuredHeight)
        near("name top", 4f, box(tiny, text(tiny, "Coffee maker")).top)
        val square = button("""{"type": "custom:button-card", "entity": "switch.coffee_maker", "aspect_ratio": "1/1"}""")
        near("height", 200f, square.measuredHeight)
        // Chromium: 171, over a 20 px line; GeckoView's is 22, so its top is 2 px higher above the bottom padding.
        near("name top", 169f, box(square, text(square, "Coffee maker")).top)
        val fixed = button("""{"type": "custom:button-card", "entity": "switch.coffee_maker", "styles": {"card": [{"height": "100px"}]}}""")
        near("height", 100f, fixed.measuredHeight)
        near("name top", 69f, box(fixed, text(fixed, "Coffee maker")).top)
        // `transform: translate(-0%, 12%)` moves the card by 12% of its height.
        val moved = button("""{"type": "custom:button-card", "entity": "switch.coffee_maker", "styles": {"card": [{"transform": "translate(-0%, 12%)"}]}}""")
        near("moved", 14.06f, box(moved, moved.getChildAt(0)).top)
    }

    /**
     * ha-card is `box-sizing: border-box`: a `height` under its padding and border leaves no content box, and the card
     * is the padding and border tall. The name's row shrinks to nothing (`.ellipsis` hides its overflow, so its minimum
     * is 0), the name is centered on it, and it shows in the card's padding: `#container` doesn't clip. HA 2026.12 with
     * button-card v7.1.1 (`x-census-button-card-template-header`, 500 CSS px): card 42, "Garden" 16 tall at y 13.
     */
    @Test
    fun aHeightUnderThePaddingKeepsThePaddingAndShowsTheName() {
        val card = button("""{"type": "custom:button-card", "name": "Garden", "show_icon": false, "color_type": "card",
            "color": "rgb(32, 34, 56)", "styles": {"card": [{"font-size": "14px"}, {"font-weight": "bold"}, {"height": "24px"}]}}""", 500)
        near("height", 42f, card.measuredHeight)
        val name = text(card, "Garden")
        assertTrue("the name is laid out", name.height > 0 && name.width > 0)
        near("name top", 13f, box(card, name).top)
        // Chromium's line for 14 px bold Roboto is 16 px; GeckoView's is 18, centered on the same row.
        near("name height", 18f, box(card, name).height())
        // Drawn: its grid is 0 tall, and neither the grid nor the card's padding cuts it.
        val bmp = android.graphics.Bitmap.createBitmap(500, card.measuredHeight, android.graphics.Bitmap.Config.ARGB_8888)
        card.draw(android.graphics.Canvas(bmp))
        val bg = bmp.getPixel(5, 21)
        val inked = (13 until 29).any { y -> (200 until 300).any { x -> bmp.getPixel(x, y) != bg } }
        assertTrue("the name's ink shows in the card", inked)
    }

    private fun cellLeft(track: Float, justify: String = "center", padding: String = "0", split: Boolean = false): Int {
        val config = JSONObject("""{"type":"custom:button-card","icon":"mdi:home-floor-1",
            "styles":{"icon":[{"width":"24px"}],"img_cell":[{"width":"48px"},{"height":"48px"},
            {"justify-self":"$justify"}],"card":[{"padding":"$padding"}]}}""")
        if (split) config.getJSONObject("styles").put("grid", org.json.JSONArray(
            """[{"grid-template-areas":"'i .'"},{"grid-template-columns":"82px 1fr"}]"""))
        val ctx = ctx()
        val card = CustomButtonCardView(ctx, LovelaceParser.parseCard(config))
        val slot = ContainedCard(ctx, "custom:button-card", card) { error("unexpected fallback") }
        slot.layoutParams = HaGridLayout.LayoutParams(12).apply { exactWidthCss = track }
        layout(slot, Math.round(track * 1.5f))
        return box(card, icon(card).parent as View).left
    }

    @Test
    @Config(sdk = [29], qualifiers = "hdpi")
    fun aFixedColumnKeepsItsOwnCenterOnAFractionalTrack() {
        // An 82 CSS px column has 51 device px free, regardless of the adjacent fr track.
        assertEquals(27, cellLeft(497.8f, split = true))
    }

    @Test
    @Config(sdk = [29], qualifiers = "hdpi")
    fun aFractionalTrackKeepsTheStartAndEndAgainstTheBorder() {
        assertEquals(1, cellLeft(497.8f, "start"))
        assertEquals(674, cellLeft(497.8f, "end"))
        // The two 1.5 px paddings occupy three pixels altogether.
        assertEquals(3, cellLeft(324f, "start", "0 1px"))
        assertEquals(412, cellLeft(324f, "end", "0 1px"))
    }

    @Test
    @Config(sdk = [29], qualifiers = "hdpi")
    fun centerUsesTheUnroundedDifferenceBetweenSidePaddings() {
        // A 1 CSS px inset is 1.5 device px. Round after centering in the remaining space.
        assertEquals(77, cellLeft(150f, padding = "0 0 0 1px"))
        assertEquals(76, cellLeft(150f, padding = "0 1px 0 0"))
        assertEquals(207, cellLeft(324f, padding = "0 1px"))
        assertEquals(338, cellLeft(497.8f, padding = "0 0 0 1px"))
        assertEquals(337, cellLeft(497.8f, padding = "0 1px 0 0"))
    }

    @Test
    @Config(sdk = [29], qualifiers = "hdpi")
    fun theCenteredIconCellUsesTheFractionalSectionWidth() {
        // GeckoView, x-census-button-card-nav-icon-styles. Both 150 and 497.8 have odd device widths,
        // but only the former puts the left edge of the cell exactly on the half pixel.
        val config = LovelaceParser.parseCard(JSONObject("""{"type":"custom:button-card","icon":"mdi:home-floor-1",
            "styles":{"icon":[{"width":"24px"}],"img_cell":[{"width":"48px"},{"height":"48px"}],
            "card":[{"padding":"0"}]}}"""))
        for ((track, x) in listOf(150f to 95, 324f to 225, 497.8f to 355, 672f to 486)) {
            val ctx = ctx()
            val card = CustomButtonCardView(ctx, config)
            val slot = ContainedCard(ctx, config.type, card) { error("unexpected fallback") }
            slot.layoutParams = HaGridLayout.LayoutParams(12).apply { exactWidthCss = track }
            layout(slot, Math.round(track * 1.5f))
            val glyph = icon(card)
            val cell = glyph.parent as View
            assertEquals("cell at $track", x - 18, box(card, cell).left)
            assertEquals(Rect(x, 1, x + 36, 73), box(card, glyph))
        }
    }

    /**
     * A value that ends in `;` applies: lit's styleMap writes button-card's first render as the `style` attribute's text
     * (`width:24px;;`). HA 2026.12 with button-card v7.1.1 (`x-census-button-card-nav-icon-styles`, 500 CSS px): no
     * padding, a 48 px icon cell and a 24 px icon, so the card is 48 plus its 1 px borders.
     */
    @Test
    fun stylesThatEndInASemicolonApply() {
        val card = button("""{"type": "custom:button-card", "icon": "mdi:home-floor-1",
            "tap_action": {"action": "navigate", "navigation_path": "#upstairs"},
            "styles": {"icon": [{"width": "24px;"}, {"color": "var(--primary-text-color);"}],
              "img_cell": [{"width": "48px;"}, {"height": "48px;"}], "card": [{"background": "none;"}, {"padding": "0;"}]}}""", 500)
        near("height", 50f, card.measuredHeight)
        val ic = box(card, icon(card))
        near("icon width", 24f, ic.width())
        near("icon left", 238f, ic.left)
        assertEquals(0xFFE1E1E1.toInt(), icon(card).tintColor)
    }

    /**
     * The card is as tall as GeckoView, the panels' engine, makes it. Device parity run 47030787609 (HA 2026.12,
     * button-card v7.1.1, API 29 at 1.5x), `x-census-button-card-icon-name-size` and `-states-size`: 4% of the width each
     * way in app units (26.867 CSS px at 672, not 26.88), a 1 device px border each way, the icon, and the name's
     * `line-height: normal` line, 33 device px, with its 31 px of text 1 px down. Vitro was 1.5 to 2.7 CSS px shorter:
     * Blink's 30 px line, and each padding rounded on its own.
     */
    @Test
    @Config(sdk = [29], qualifiers = "w960dp-h480dp-land-hdpi")
    fun theCardIsAsTallAsGeckoViewMakesIt() {
        val dp = activity.resources.displayMetrics.density
        assertEquals(1.5f, dp)
        // CSS width to HA's card height and its name's top, device px (HA's 498 column is 497.8 wide).
        val haIconName = mapOf(150 to (128f to 86f), 324 to (148.85f to 96.42f), 498 to (169.7f to 106.85f), 672 to (190.6f to 117.3f))
        for ((w, ha) in haIconName) {
            val card = button("""{"type": "custom:button-card", "icon": "mdi:power", "size": "50px", "name": "All off",
                "tap_action": {"action": "none"}}""", Math.round(w * dp))
            near("w$w height", ha.first, card.measuredHeight, 0.5f)
            val name = text(card, "All off")
            near("w$w name line", 33f, name.height, 0f)
            // HA's text box is the font's 24 px ascent and 7 px descent (Roboto's, rounded out): its baseline 24 px down.
            near("w$w name baseline", ha.second + 24f, box(card, name).top + name.baseline, 0.5f)
            near("w$w icon", 75f, box(card, icon(card)).width(), 0f)
        }
        // A 25 px icon is 37.5 device px in GeckoView and 38 in Vitro, whose grid rows are whole px: under a px over
        // (0.65 at 324, where the padding's 38.85 rounds up too), where it was 2.2 to 3.4 px under.
        put("binary_sensor.side_gate", "off", "friendly_name" to "Side gate", "device_class" to "door")
        val haStatesSize = mapOf(150 to 90.5f, 324 to 111.35f, 498 to 132.2f, 672 to 153.1f)
        for ((w, ha) in haStatesSize) {
            val card = button("""{"type": "custom:button-card", "entity": "binary_sensor.side_gate", "name": "Side gate", "size": "25px",
                "state": [{"value": "off", "color": "rgb(0, 190, 0)", "icon": "mdi:gate"}]}""", Math.round(w * dp))
            near("states-size w$w height", ha, card.measuredHeight, 1f)
        }
    }

    /** The padding in app units, a percentage floored to one, and the card's edges rounded once. */
    @Test
    fun thePaddingIsGeckosAndTheCardRoundsItsEdgesOnce() {
        val four = dev.glassworks.engine.vitro.cards.ButtonCardCss.Length(4f, "%")
        // 4% of 672 CSS px is 1612.8 app units, floored to 1612: 40.3 device px at 1.5x.
        assertEquals(40.3f, dev.glassworks.engine.vitro.cards.geckoPaddingPx(four, 672f, 1.5f), 1e-4f)
        assertEquals(29.85f, dev.glassworks.engine.vitro.cards.geckoPaddingPx(four, 497.8f, 1.5f), 1e-4f)
        // A whole result stays whole (4% of 150 is 6 CSS px, not 5.983).
        assertEquals(9f, dev.glassworks.engine.vitro.cards.geckoPaddingPx(four, 150f, 1.5f), 1e-4f)
        assertEquals(4.5f, dev.glassworks.engine.vitro.cards.geckoPaddingPx(dev.glassworks.engine.vitro.cards.ButtonCardCss.Length(3f, "px"), 300f, 1.5f), 1e-4f)
        // 40.3 + 40.3 is 81 px of padding: 40 before the content, 41 after it.
        assertEquals(40 to 41, dev.glassworks.engine.vitro.cards.snapSides(40.3f, 40.3f))
        assertEquals(5 to 4, dev.glassworks.engine.vitro.cards.snapSides(4.5f, 4.5f))
        assertEquals(9 to 9, dev.glassworks.engine.vitro.cards.snapSides(9f, 9f))
    }

    @Test
    fun colorTypeCardPaintsTheCardAndPicksTheTextColor() {
        put("light.kitchen_spots", "on", "friendly_name" to "Kitchen spots", "brightness" to 255, "rgb_color" to listOf(80, 160, 255))
        val card = button("""{"type": "custom:button-card", "entity": "light.kitchen_spots", "color": "auto", "color_type": "card"}""")
        // HA: the card rgb(80, 160, 255), its text and icon dark (28, 28, 28).
        assertEquals(0xFF1C1C1C.toInt(), text(card, "Kitchen spots").currentTextColor)
        assertEquals(0xFF1C1C1C.toInt(), icon(card).tintColor)
    }

    @Test
    fun statesStyleTheMatchedEntry() {
        put("sensor.outdoor_temp", "7.4", "friendly_name" to "Outdoor temperature", "unit_of_measurement" to "°C")
        val card = button("""{"type": "custom:button-card", "entity": "sensor.outdoor_temp", "show_state": true, "state": [
            {"value": 5, "operator": "<", "color": "blue", "name": "Cold"},
            {"value": 15, "operator": "<", "color": "rgb(0,200,0)", "name": "Mild", "styles": {"name": [{"color": "orange"}]}},
            {"operator": "default", "color": "red"}]}""")
        assertEquals(0xFF00C800.toInt(), icon(card).tintColor)
        assertEquals(0xFFFFA500.toInt(), text(card, "Mild").currentTextColor)
    }

    @Test
    fun tapRunsTheDefaultActionAndHoldNothingByDefault() {
        put("light.desk_lamp", "on", "friendly_name" to "Desk lamp")
        val card = button("""{"type": "custom:button-card", "entity": "sensor.none", "tap_action": {"action": "call-service", "service": "light.turn_on", "data": {"entity_id": "entity"}}}""")
        val surface = card.getChildAt(0)
        val down = android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, 10f, 10f, 0)
        val up = android.view.MotionEvent.obtain(0, 50, android.view.MotionEvent.ACTION_UP, 10f, 10f, 0)
        surface.dispatchTouchEvent(down)
        surface.dispatchTouchEvent(up)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(calls.toString(), 1, calls.size)
        assertTrue(calls.toString(), calls.single().startsWith("light.turn_on") && "sensor.none" in calls.single())
    }

    @Test
    fun accessibilityClicksRunTheTapButNeverAProtectedAction() {
        put("light.desk_lamp", "on", "friendly_name" to "Desk lamp")
        val card = button("""{"type": "custom:button-card", "entity": "light.desk_lamp", "tap_action": {"action": "call-service", "service": "light.turn_off", "data": {"entity_id": "entity"}}}""")
        assertTrue(card.getChildAt(0).performClick())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(calls.toString(), 1, calls.size)
        assertTrue(calls.toString(), calls.single().startsWith("light.turn_off") && "light.desk_lamp" in calls.single())
        calls.clear()
        // Natively (no script resource for the island), a PIN-protected action never runs unprotected.
        val guarded = button("""{"type": "custom:button-card", "entity": "light.desk_lamp", "tap_action": {"action": "call-service", "service": "light.turn_off", "protect": {"pin": "1234"}}}""")
        guarded.getChildAt(0).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(calls.toString(), calls.isEmpty())
    }

    @Test
    fun paddingFollowsDeclarationOrderAndTheLockStopsEveryAction() {
        put("switch.coffee_maker", "off", "friendly_name" to "Coffee maker")
        // A later shorthand resets the side a longhand set before it; a later longhand changes only its side.
        val later = button("""{"type": "custom:button-card", "entity": "switch.coffee_maker", "styles": {"name": [{"padding-left": "20px"}, {"padding": "4px"}]}}""")
        assertEquals(4, text(later, "Coffee maker").paddingLeft)
        val longhand = button("""{"type": "custom:button-card", "entity": "switch.coffee_maker", "styles": {"name": [{"padding": "4px"}, {"padding-left": "20px"}]}}""")
        assertEquals(20, text(longhand, "Coffee maker").paddingLeft)
        // Locked, no gesture runs the action, an accessibility click included.
        val locked = button("""{"type": "custom:button-card", "entity": "switch.coffee_maker", "lock": {"enabled": true},
            "tap_action": {"action": "call-service", "service": "switch.turn_on"}}""")
        locked.getChildAt(0).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(calls.toString(), calls.isEmpty())
        // Without touch, the lock is a "Locked" button; activating it unlocks the card and runs nothing.
        val overlay = locked.getChildAt(1)
        assertEquals("Locked", overlay.contentDescription)
        assertTrue(overlay.performClick())
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(calls.toString(), calls.isEmpty())
        assertEquals(null, overlay.contentDescription)
        locked.getChildAt(0).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(calls.toString(), 1, calls.size)
    }

    /** `_finishSetup` puts its default under the card's own keys: a `tap_action` that's there is the card's, even empty (#3645). */
    @Test
    fun aTapActionThatIsNotAnActionDoesNothing() {
        put("light.desk_lamp", "on", "friendly_name" to "Desk lamp")
        fun taps(rest: String, templates: String = "{}"): List<String> {
            val merged = dev.glassworks.engine.vitro.cards.ButtonCardTemplates.expand(
                JSONObject("""{"type": "custom:button-card", "entity": "light.desk_lamp"$rest}"""), JSONObject(templates))!!
            val surface = button(merged.toString()).getChildAt(0)
            calls.clear()
            assertEquals("a button only with something to do: $rest", rest.isEmpty() || "template" in rest && "null" !in rest, surface.isClickable)
            surface.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            return calls.toList()
        }
        assertEquals("no tap_action: the default", 1, taps("").size)
        assertTrue(taps(""", "tap_action": {"action": "none", "data": {"brightness": "[[[ return 127 ]]]"}}""").isEmpty())
        for (action in listOf("null", "\"none\"", "\"\"", "\"toggle\"", "{}", "{\"action\": null}", "[]", "true")) {
            assertEquals(action, emptyList<String>(), taps(""", "tap_action": $action"""))
        }
        val template = """{"dim": {"tap_action": {"action": "call-service", "service": "light.turn_off"}}}"""
        assertEquals("a template's action", 1, taps(""", "template": "dim"""", template).size)
        assertEquals("blanked by the card", emptyList<String>(), taps(""", "template": "dim", "tap_action": null""", template))
    }

    @Test
    fun aNullActionEntityFallsBackToTheCardsEntity() {
        put("light.desk_lamp", "on", "friendly_name" to "Desk lamp")
        val moreInfo = button("""{"type": "custom:button-card", "entity": "light.desk_lamp",
            "tap_action": {"action": "more-info", "entity": null}}""")
        calls.clear()
        moreInfo.getChildAt(0).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("more-info light.desk_lamp"), calls.toList())

        val toggle = button("""{"type": "custom:button-card", "entity": "light.desk_lamp",
            "tap_action": {"action": "toggle", "entity": null}}""")
        calls.clear()
        toggle.getChildAt(0).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(calls.toString(), 1, calls.size)
        assertTrue(calls.toString(), calls.single().startsWith("light.turn_off") && "light.desk_lamp" in calls.single())
    }

    /** `_evalActions`: the card's `confirmation` for an action whose own is falsy (#3646). */
    @Test
    fun theCardsConfirmationAsksUnlessTheActionHasItsOwn() {
        put("light.desk_lamp", "on", "friendly_name" to "Desk lamp")
        fun asks(own: String, ofCard: String): String? {
            dev.glassworks.engine.vitro.cards.HaConfirmDialog.lastShown?.dismiss()
            calls.clear()
            val card = button("""{"type": "custom:button-card", "entity": "light.desk_lamp"$ofCard,
                "tap_action": {"action": "call-service", "service": "light.turn_off"$own}}""")
            val before = dev.glassworks.engine.vitro.cards.HaConfirmDialog.lastShown
            card.getChildAt(0).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            val dialog = dev.glassworks.engine.vitro.cards.HaConfirmDialog
            val asked = dialog.lastShown !== before
            assertEquals("asks or runs", if (asked) 0 else 1, calls.size)
            return if (asked) dialog.lastView!!.textView.text.toString() else null
        }
        val sure = """, "confirmation": {"text": "Sure?"}"""
        for (own in listOf("", """, "confirmation": false""", """, "confirmation": null""", """, "confirmation": """"", """, "confirmation": 0""")) {
            assertEquals("the card's, with$own", "Sure?", asks(own, sure))
            assertEquals("none, with$own", null, asks(own, ""))
            assertEquals("none, with$own", null, asks(own, """, "confirmation": false"""))
        }
        assertEquals("the action's own", "Off?", asks(""", "confirmation": {"text": "Off?"}""", sure))
        assertEquals("the action's own", "Off?", asks(""", "confirmation": {"text": "Off?"}""", ""))
    }

    @Test
    fun aReleaseOutsideTheCardDoesNotSwallowTheNextClick() {
        put("light.desk_lamp", "on", "friendly_name" to "Desk lamp")
        val card = button("""{"type": "custom:button-card", "entity": "light.desk_lamp",
            "tap_action": {"action": "call-service", "service": "light.turn_off"}, "double_tap_action": {"action": "more-info"}}""")
        val surface = card.getChildAt(0)
        // A touch that slides off the card and lets go there: no click, no action.
        surface.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, 10f, 10f, 0))
        surface.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 20, android.view.MotionEvent.ACTION_MOVE, -500f, -500f, 0))
        surface.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 40, android.view.MotionEvent.ACTION_UP, -500f, -500f, 0))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(calls.toString(), calls.isEmpty())
        // The next keyboard or accessibility click still runs the tap, once.
        surface.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(calls.toString(), 1, calls.size)
        assertTrue(calls.toString(), calls.single().startsWith("light.turn_off"))
    }

    @Test
    fun entityButtonWithoutAnEntityIsHasErrorCard() {
        val err = HaErrorCardView(ctx(), "Entity must be specified")
        layout(err, 300)
        near("height", 56f, err.measuredHeight)
        assertTrue(all(err).filterIsInstance<TextView>().isEmpty())
        // HA titles the card "Configuration error" for an administrator: the message shows only in the editor's preview.
        val admin = HaErrorCardView(ctx(admin = true), "Entity must be specified")
        layout(admin, 300)
        assertEquals("Configuration error", all(admin).filterIsInstance<TextView>().single().text.toString())
        assertEquals("Entity must be specified", admin.message)
    }

    @Test
    fun swipeCardIsAsTallAsItsTallestCard() {
        put("light.desk_lamp", "on", "friendly_name" to "Desk lamp")
        put("light.floor_lamp", "off", "friendly_name" to "Floor lamp")
        val config = LovelaceParser.parseCard(JSONObject("""{"type": "custom:swipe-card", "parameters": {"pagination": {"type": "bullets"}},
            "cards": [{"type": "custom:button-card", "entity": "light.desk_lamp"}, {"type": "custom:button-card", "entity": "light.floor_lamp", "show_state": true}]}"""))
        val c = ctx()
        val swipe = SwipeCardView(c, config) { child -> CustomButtonCardView(c, child) }
        activity.setContentView(swipe, ViewGroup.LayoutParams(300, ViewGroup.LayoutParams.WRAP_CONTENT))
        layout(swipe, 300)
        // HA (Chromium): 185.19, the second card's height; the first page shows the first card. Its name and state lines
        // are 2 px taller each in GeckoView.
        near("height", 189.19f, swipe.measuredHeight)
        assertEquals(0, swipe.getChildAt(0).left)
        assertEquals(300, swipe.getChildAt(1).left)
    }

    /** On a screen over 460 px, where weather-card has its large text. */
    @Config(qualifiers = "w600dp-mdpi")
    @Test
    fun weatherCardLaysOutCurrentAndDetails() {
        put("weather.studio_forecast", "partlycloudy", "temperature" to 8.6, "humidity" to 72, "pressure" to 1014,
            "wind_speed" to 11, "wind_bearing" to 240, "visibility" to 16)
        val pendingBefore = VitroCardContext.pendingImageLoads.get()
        val folder = "http://127.0.0.1:${icons.address.port}/icons/"
        val card = LegacyWeatherCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "custom:weather-card", "entity": "weather.studio_forecast", "name": "Studio", "icons": "$folder"}""")))
        activity.setContentView(card, ViewGroup.LayoutParams(460, ViewGroup.LayoutParams.WRAP_CONTENT))
        layout(card, 460)
        awaitImageLoads(pendingBefore)
        assertEquals("the condition's icon, from the card's own folder", listOf("/icons/cloudy-day-3.svg"), iconRequests.toList())
        val icon = all(card).single { it.javaClass.simpleName == "SvgView" }
        assertNotNull("the icon is drawn", icon.javaClass.getDeclaredMethod("getSvg").apply { isAccessible = true }.invoke(icon))
        layout(card, 460)
        // HA (no sun.sun here): 1 + 18.2 + 33.6 + 49 + 2 rows of 24 + 18.2 + 1.
        near("height", 168.97f, card.measuredHeight)
        near("title left", 127f, box(card, text(card, "Studio")).left)
        near("temp right", 403f, box(card, text(card, "8.6")).right.toFloat().toInt())
        assertTrue(all(card).filterIsInstance<TextView>().any { it.text.toString() == "WSW 11 km/h" })
    }

    @Test
    fun weatherCardReloadsIconAfterDetachBeforeLoadAndKeepsLoadedIcon() {
        put("weather.studio_forecast", "partlycloudy", "temperature" to 8.6)
        val folder = "http://127.0.0.1:${icons.address.port}/icons-gated/"
        val gate = dev.glassworks.engine.vitro.ui.CardGate(null, shown = false)
        val base = ctx()
        val card = LegacyWeatherCardView(
            VitroCardContext(base.session, base.scope.withGate(gate)),
            LovelaceParser.parseCard(JSONObject("""{"type": "custom:weather-card", "entity": "weather.studio_forecast", "name": "Studio", "icons": "$folder"}""")),
        )
        val icon = all(card).single { it.javaClass.simpleName == "SvgView" }
        val getSvg = icon.javaClass.getDeclaredMethod("getSvg").apply { isAccessible = true }
        val host = android.widget.FrameLayout(activity)
        activity.setContentView(host, ViewGroup.LayoutParams(460, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Attached while hidden, detached before the icon ever loads, then reattached.
        host.addView(card)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("closed gate must not fetch icon", emptyList<String>(), iconRequests.toList())
        assertNull(getSvg.invoke(icon))
        host.removeView(card)
        host.addView(card)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("reattach while still hidden must not fetch icon", emptyList<String>(), iconRequests.toList())

        // Opening the gate loads the icon once.
        val pendingBefore = VitroCardContext.pendingImageLoads.get()
        gate.show()
        awaitImageLoads(pendingBefore)
        assertEquals("opening gate after detach/reattach must load icon once", listOf("/icons-gated/cloudy-day-3.svg"), iconRequests.toList())
        assertNotNull("icon must be drawn once loaded", getSvg.invoke(icon))

        // Once loaded, detaching and reattaching must not fetch the icon again, even with an empty cache.
        dev.glassworks.engine.vitro.ui.VitroImageCache.clear()
        val pendingAfter = VitroCardContext.pendingImageLoads.get()
        host.removeView(card)
        host.addView(card)
        awaitImageLoads(pendingAfter)
        assertEquals("loaded icon must not be fetched again after detach/reattach", listOf("/icons-gated/cloudy-day-3.svg"), iconRequests.toList())
        assertNotNull("loaded icon must remain drawn", getSvg.invoke(icon))
    }

    /** The card's `ha-card`, the view TalkBack reads. */
    private fun haCard(card: View) = all(card).first { it.javaClass.simpleName == "Surface" }

    private fun spoken(card: View) = haCard(card).contentDescription?.toString()

    @Test
    fun aNameAStateStyleHidesIsSpokenWhileHidden() {
        // `display: none` on the name for one state: `ha-card` shows no text then, so TalkBack reads the card's name.
        put("switch.coffee", "off", "friendly_name" to "Coffee machine")
        val card = button("""{"type": "custom:button-card", "entity": "switch.coffee", "name": "Brew", "state": [{"value": "on", "styles": {"name": [{"display": "none"}]}}]}""")
        assertNull("the name shows while off: TalkBack reads it", spoken(card))
        put("switch.coffee", "on", "friendly_name" to "Coffee machine")
        layout(card, 200)
        assertEquals("Brew", spoken(card))
    }

    @Test
    fun aCardShowingNoTextIsSpokenByItsPerStateName() {
        put("switch.coffee", "on", "friendly_name" to "Coffee machine")
        val card = button("""{"type": "custom:button-card", "entity": "switch.coffee", "show_name": false, "name": "Coffee", "state": [{"value": "on", "name": "Brewing"}]}""")
        assertEquals("Brewing", spoken(card))
        put("switch.coffee", "off", "friendly_name" to "Coffee machine")
        layout(card, 200)
        assertEquals("Coffee", spoken(card))
    }

    @Test
    fun aBlankNameIsNoTextAndNoName() {
        // A name of blanks draws nothing TalkBack could read: the card is read by its entity's name.
        put("switch.coffee", "on", "friendly_name" to "Coffee machine")
        assertEquals("Coffee machine", spoken(button("""{"type": "custom:button-card", "entity": "switch.coffee", "name": "  "}""")))
        assertEquals("Coffee machine", spoken(button("""{"type": "custom:button-card", "entity": "switch.coffee", "show_name": false, "name": " "}""")))
    }

    @Test
    fun aNameOfEncodedBlanksIsNoName() {
        // `&nbsp;` and other character references to blanks draw nothing: the card is read by its entity's name, else
        // its icon's words, as a name of plain blanks is.
        put("switch.coffee", "on", "friendly_name" to "Coffee machine")
        for (name in listOf("&nbsp;", "&nbsp;&nbsp;", " &nbsp; ", "&#160;", "&#xA0;", "&#32;", "&#x2003;", "&#8201;")) {
            assertEquals(name, "Coffee machine", spoken(button("""{"type": "custom:button-card", "entity": "switch.coffee", "name": "$name"}""")))
            assertEquals(name, "Coffee machine", spoken(button("""{"type": "custom:button-card", "entity": "switch.coffee", "show_name": false, "name": "$name"}""")))
            assertEquals(name, "Home floor 1", spoken(button("""{"type": "custom:button-card", "icon": "mdi:home-floor-1", "show_name": false, "name": "$name"}""")))
        }
        // A per-state name of encoded blanks gives way to the card's own name.
        assertEquals("Coffee", spoken(button("""{"type": "custom:button-card", "entity": "switch.coffee", "show_name": false, "name": "Coffee", "state": [{"value": "on", "name": "&nbsp;"}]}""")))
        // A name that decodes to words is read decoded.
        assertEquals("Tea & coffee", spoken(button("""{"type": "custom:button-card", "entity": "switch.coffee", "show_name": false, "name": "Tea &amp; coffee"}""")))
    }

    @Test fun aFailedWeatherCardReleasesItsPendingIcon() {
        put("weather.studio_forecast", "sunny", "temperature" to 8.6)
        val gate = dev.glassworks.engine.vitro.ui.CardGate(null, shown = false)
        val base = ctx()
        val card = LegacyWeatherCardView(
            VitroCardContext(base.session, base.scope.withGate(gate)),
            LovelaceParser.parseCard(JSONObject("""{"type":"custom:weather-card","entity":"weather.studio_forecast","icons":"/icons/"}""")),
        )
        assertTrue(gate.holds > 0)
        card.showErrorTile()
        assertEquals(0, gate.holds)
    }
}
