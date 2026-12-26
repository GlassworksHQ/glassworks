/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.BubbleCardView
import dev.glassworks.engine.vitro.cards.BubbleColors
import dev.glassworks.engine.vitro.cards.BubbleLook
import dev.glassworks.engine.vitro.cards.BubbleStyles
import dev.glassworks.engine.vitro.cards.BubbleTextLine
import dev.glassworks.engine.vitro.cards.BubbleUses
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.compat.IslandBudget
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.fallbackDecision
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** A Bubble Card's own plain CSS (#3545): which rule wins, against Bubble's own and in the theme there is now. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class BubbleStylesTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val lamp = EntityState("light.lamp", "on", mapOf("friendly_name" to "Desk Lamp", "rgb_color" to listOf(255, 0, 0)))
    private val fan = EntityState("switch.fan", "on", mapOf("friendly_name" to "Fan"))
    private val store = EntityStore().apply { putLocal(lamp); putLocal(fan) }

    private fun themes(vararg vars: Pair<String, String>, dark: Map<String, String> = emptyMap()) = themes(vars.toMap(), dark)

    private fun themes(vars: Map<String, String>, dark: Map<String, String> = emptyMap()) =
        ThemeCatalog("mine", themes = mapOf("mine" to ThemeCatalog.ThemeDefinition(vars, dark = dark, hasLight = true, hasDark = true)))

    private fun theme(vars: Map<String, String>): ResolvedTheme = ThemeResolver.resolve(themes(vars), true, "mine")

    private fun theme(vararg vars: Pair<String, String>, dark: Boolean = true): ResolvedTheme = ThemeResolver.resolve(themes(vars.toMap()), dark, "mine")

    private fun look(css: String, theme: ResolvedTheme = theme()) = BubbleLook.of(BubbleStyles.parse(css), theme)

    private fun BubbleLook.name(): Int? = paint(BubbleStyles.NAME, "color", unset = UNSET)

    private fun card(css: String, more: String = "", type: String = "button") =
        """{"type": "custom:bubble-card", "card_type": "$type", $more "styles": ${JSONObject.quote(css)}}"""

    private fun context(theme: ResolvedTheme) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store, theme = theme, resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun build(json: String, theme: ResolvedTheme = theme(), width: Int = 300): BubbleCardView =
        BubbleCardView(context(theme), LovelaceParser.parseCard(JSONObject(json))).also {
            ShadowLooper.idleMainLooper()
            it.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            it.layout(0, 0, it.measuredWidth, it.measuredHeight)
        }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())
    private inline fun <reified T : View> BubbleCardView.first(): T = all(this).filterIsInstance<T>().first()
    private fun BubbleCardView.lines() = all(this).filterIsInstance<BubbleTextLine>()
    private fun fill(v: View): Int = ((v.background as? LayerDrawable)?.getDrawable(0) ?: v.background).let { (it as GradientDrawable).color!!.defaultColor }
    private fun BubbleCardView.container(): View = getChildAt(0)
    private fun BubbleCardView.circle(): View = first<MdiIconView>().parent as View

    @Test fun inOneTextTheLaterRuleWinsAndImportantFirst() {
        assertEquals(BLUE, look(".bubble-name { color: #f00 } .bubble-name { color: #00f }").name())
        assertEquals("in one rule too", BLUE, look(".bubble-name { color: #f00; color: #00f }").name())
        assertEquals("important over a later one", RED, look(".bubble-name { color: #f00 !important } .bubble-name { color: #00f }").name())
        assertEquals("the later of two", BLUE, look(".bubble-name { color: #f00 !important } .bubble-name { color: #00f !important }").name())
        assertEquals("in a list", BLUE, look(".bubble-name { color: #f00 } .bubble-state, .bubble-name { color: #00f }").name())
        assertNull("another element's isn't its", look(".bubble-state { color: #f00 }").name())
    }

    @Test fun backgroundAndBackgroundColorAreOneColor() {
        fun line(css: String) = look(".bubble-line { $css }").background(BubbleStyles.LINE)
        assertEquals(BLUE, line("background: #f00; background-color: #00f"))
        assertEquals(RED, line("background-color: #00f; background: #f00"))
        assertEquals("none is no color", 0, line("background-color: #00f; background: none"))
        assertEquals(BLUE, line("background-color: #00f !important; background: none"))
    }

    @Test fun haCardsVariableBeatsHostsWhateverIsImportant() {
        val inner = "ha-card { --bubble-icon-color: #00f }"
        for (outer in listOf(":host { --bubble-icon-color: #f00 }", ":host { --bubble-icon-color: #f00 !important }")) {
            assertEquals(outer, "#0000ffff", look("$inner $outer").vars["bubble-icon-color"])
            assertEquals(outer, "#0000ffff", look("$outer $inner").vars["bubble-icon-color"])
        }
        assertEquals("#ff0000ff", look(":host { --bubble-icon-color: #f00 } ha-card { --bubble-accent-color: #00f }").vars["bubble-icon-color"])
    }

    @Test fun aCardsVariableNamesAnotherOfItsOwnFirst() {
        val css = "ha-card { --bubble-icon-color: var(--bubble-accent-color); --bubble-accent-color: #00f } .bubble-name { color: var(--bubble-icon-color) }"
        assertEquals("over the theme's", BLUE, look(css, theme("bubble-accent-color" to "#f00")).name())
        // `:host` can't see what the element inside it says.
        val outer = ":host { --bubble-icon-color: var(--bubble-accent-color) } ha-card { --bubble-accent-color: #00f }"
        assertEquals("#ff0000ff", look(outer, theme("bubble-accent-color" to "#f00")).vars["bubble-icon-color"])
        assertTrue("two that name each other", look("ha-card { --bubble-icon-color: var(--bubble-accent-color); --bubble-accent-color: var(--bubble-icon-color) }").unreadable)
    }

    @Test fun aVariableWithNothingBehindItIsAsIfUnset() {
        val v = look(".bubble-name { color: #f00; color: var(--nothing) } .bubble-line { background: var(--nothing) } ha-card { --bubble-icon-color: var(--nothing) }")
        assertFalse(v.unreadable)
        assertEquals("the inherited color, not the rule before it", UNSET, v.name())
        assertEquals(0, v.background(BubbleStyles.LINE))
        assertEquals("", v.vars["bubble-icon-color"])
        assertNull("a border with no color isn't there", look(".bubble-button-card-container { border: 2px solid var(--nothing) }").border())
    }

    @Test fun homeAssistantsOwnColorsAreReadInBothModes() {
        val names = listOf(
            "primary-color", "accent-color", "primary-text-color", "secondary-text-color", "card-background-color", "divider-color",
            "error-color", "warning-color", "success-color", "info-color", "red-color", "blue-color", "green-color", "purple-color",
            "disabled-color", "state-icon-color", "bubble-default-color",
        )
        for (dark in listOf(true, false)) for (name in names) {
            val v = BubbleLook.of(BubbleStyles.parse(".bubble-name { color: var(--$name) }"), ThemeResolver.resolve(ThemeCatalog(), dark))
            assertFalse("$name, dark $dark", v.unreadable)
            assertTrue("$name, dark $dark", v.name().let { it != null && it != UNSET })
        }
        // HA's default theme has none: Vitro's own default for it isn't the page's.
        assertEquals(0, look(".bubble-line { background: var(--ha-card-background) }", ThemeResolver.resolve(ThemeCatalog(), true)).background(BubbleStyles.LINE))
    }

    @Test fun aGradientInTheThemeIsUnreadableWhereAColorIsNamed() {
        val gradient = theme("my-glow" to "linear-gradient(90deg, red, blue)")
        assertTrue(look(".bubble-button-card-container { background: var(--my-glow) }", gradient).unreadable)
        assertTrue(look("ha-card { --bubble-button-main-background-color: var(--my-glow) }", gradient).unreadable)
        assertFalse("not named", look(".bubble-button-card-container { background: red }", gradient).unreadable)
        val bubbles = theme("bubble-button-main-background-color" to "linear-gradient(90deg, red, blue)")
        assertFalse("the card says another", look("ha-card { --bubble-button-main-background-color: red }", bubbles).unreadable)
        assertTrue("by the entity's state", look(".bubble-name { color: var(--bubble-button-background-color) }").unreadable)
    }

    @Test fun onAButtonBubblesInlineIconColorNeedsImportant() {
        val lampCard = """"entity": "light.lamp","""
        val plain = build(card(".bubble-name { color: #fff }", lampCard)).first<MdiIconView>().tintColor
        assertEquals(plain, build(card(".bubble-icon { color: #00f }", lampCard)).first<MdiIconView>().tintColor)
        assertEquals(BLUE, build(card(".bubble-icon { color: #00f !important }", lampCard)).first<MdiIconView>().tintColor)
        assertEquals("a separator's isn't inline", BLUE, build(card(".bubble-icon { color: #00f }", """"icon": "mdi:sofa",""", "separator")).first<MdiIconView>().tintColor)
    }

    @Test fun opacityOfTheIconLosesOnlyToAStateClass() {
        fun alpha(css: String, more: String) = build(card(css, more)).first<MdiIconView>().alpha
        assertEquals(1f, alpha(".bubble-icon { opacity: .3 }", """"entity": "switch.fan","""), 0f)
        assertEquals(.3f, alpha(".bubble-icon { opacity: .3 !important }", """"entity": "switch.fan","""), 0f)
        assertEquals("no state, no class", .3f, alpha(".bubble-icon { opacity: .3 }", """"button_type": "name", "icon": "mdi:sofa","""), 0f)
    }

    @Test fun theLayersOwnColorWinsAndItsOpacityNeedsImportant() {
        fun layer(css: String) = build(card(css, """"entity": "switch.fan",""")).buttonTarget!!
        layer(".bubble-button-background { background: #00f; opacity: .1 }").let { assertEquals(BLUE, fill(it)); assertEquals(1f, it.alpha, 0f) }
        layer(".bubble-button-background { opacity: .1 !important }").let { assertEquals(.1f, it.alpha, 0f) }
        val named = build(card(".bubble-button-background { background: #00f }", """"button_type": "name", "name": "Hall","""))
        val under = (named.container() as ViewGroup).getChildAt(0)
        assertEquals("a name button's too", BLUE, fill(under))
        assertEquals("which Bubble gives no opacity (`handleButton`)", 1f, under.alpha, 0f)
        val faint = build(card(".bubble-button-background { background: #00f; opacity: .3 }", """"button_type": "name", "name": "Hall","""))
        assertEquals(.3f, (faint.container() as ViewGroup).getChildAt(0).alpha, 0f)
    }

    @Test fun theContainersCornersLoseToTheLargeLayouts() {
        fun corner(css: String, layout: String) =
            (build(card(css, """"entity": "switch.fan", "card_layout": "$layout",""")).container().background as GradientDrawable).cornerRadius
        assertEquals(10f, corner(".bubble-button-card-container { border-radius: 10px }", "normal"), 0f)
        assertEquals(28f, corner(".bubble-button-card-container { border-radius: 10px }", "large"), 0f)
        assertEquals(10f, corner(".bubble-button-card-container { border-radius: 10px !important }", "large"), 0f)
        assertEquals("a variable reaches every layer", 10f, corner("ha-card { --bubble-border-radius: 10px }", "large"), 0f)
    }

    @Test fun aBorderTakesItsRoomInside() {
        val v = build(card(".bubble-button-card-container { border: 2px solid #00f; background: #f00 }", """"entity": "switch.fan","""))
        val box = v.container() as ViewGroup
        assertEquals(RED, fill(box))
        assertEquals(50, box.height)
        assertEquals(listOf(2, 2, 298, 48), box.getChildAt(0).let { listOf(it.left, it.top, it.right, it.bottom) })
    }

    @Test fun textTakesItsSizeWeightSpacingAndCase() {
        val v = build(card(".bubble-name { font-size: 20px; text-transform: uppercase; letter-spacing: 1px; opacity: .5 } .bubble-state { font-size: 10px; letter-spacing: .1em; text-transform: capitalize }",
            """"entity": "switch.fan", "name": "front-door fan", "show_state": true,"""))
        val (name, state) = v.lines()
        assertEquals("FRONT-DOOR FAN", name.wholeText.toString())
        assertEquals("what it's called stays as written", "front-door fan", name.line)
        assertEquals(20f, name.textSize, 0f)
        assertEquals(.05f, name.letterSpacing, 1e-4f)
        // In its color, where the marquee's mask doesn't take it twice (#4408).
        assertEquals(.5f, Color.alpha(name.currentTextColor) / 255f, .005f)
        assertEquals(10f, state.textSize, 0f)
        assertEquals(.1f, state.letterSpacing, 1e-4f)
        assertEquals("Bubble's own", .7f, Color.alpha(state.currentTextColor) / 255f, .005f)
        // Larger than its 18 px line, it's drawn past it and the line stays 18 px: the two lines are 36.
        assertEquals(36, (name.parent as View).height)
        assertTrue(name.spill > 0 && name.height == 18 + 2 * name.spill)
        val words = build(card(".bubble-name { text-transform: capitalize }", """"button_type": "name", "name": "front-door, (it's) 3rd ßa","""))
        assertEquals("Front-door, (It's) 3rd Ssa", words.lines().first().wholeText.toString())
    }

    @Test fun aSeparatorsLineAndCircleTakeTheirs() {
        val v = build(card(".bubble-line { background: #00f; height: 2px; opacity: 1; border-radius: 0 } .bubble-icon { --mdc-icon-size: 30px }", """"icon": "mdi:sofa", "name": "Den",""", "separator"))
        val row = v.container() as ViewGroup
        val line = row.getChildAt(row.childCount - 1)
        assertEquals(BLUE, fill(line)); assertEquals(2, line.height); assertEquals(1f, line.alpha, 0f)
        assertEquals(30, v.first<MdiIconView>().width)
        val b = build(card(".bubble-icon-container { background: #00f; border-radius: 4px; opacity: .8 } .bubble-icon { --mdc-icon-size: 30px }", """"entity": "switch.fan","""))
        assertEquals(BLUE, fill(b.circle())); assertEquals(.8f, b.circle().alpha, 0f)
        assertEquals(4f, (b.circle().background as GradientDrawable).cornerRadius, 0f)
        assertEquals(30, b.first<MdiIconView>().width)
        val round = build(card(".bubble-icon-container { border-radius: 50% }", """"entity": "switch.fan","""), theme("bubble-border-radius" to "6px"))
        assertEquals(GradientDrawable.OVAL, (round.circle().background as GradientDrawable).shape)
    }

    @Test fun aSeparatorsLineLeavesRoomForSubButtonsThatAreNotThere() {
        fun line(more: String) = (build(card(".bubble-line { height: 2px }", """"name": "Den", $more""", "separator")).let { v -> all(v).last { it.height == 2 } }).right
        assertEquals(286, line(""))
        assertEquals("an empty list", 278, line(""""sub_button": [],"""))
        assertEquals("only along the bottom", 278, line(""""rows": 2, "card_layout": "large", "sub_button": {"bottom": [{"icon": "mdi:fan"}]},"""))
    }

    @Test fun bubblesScriptsReadTheThemeWhereItsStylesheetsReadTheCard() {
        // The accent a card gives itself paints its "on" background and its icon.
        val fanCard = """"entity": "switch.fan","""
        val v = build(card("ha-card { --bubble-accent-color: #00f }", fanCard))
        assertEquals(BLUE, fill(v.buttonTarget!!))
        assertEquals(BLUE, v.first<MdiIconView>().tintColor)
        // A light's background is worked out from the page's colors: the card's own doesn't reach it, only its icon's.
        val lampCard = """"entity": "light.lamp","""
        val plain = build("""{"type": "custom:bubble-card", "card_type": "button", "entity": "light.lamp"}""")
        val lit = build(card("ha-card { --bubble-light-color: #00f }", lampCard))
        assertEquals(fill(plain.buttonTarget!!), fill(lit.buttonTarget!!))
        assertEquals(BLUE, lit.first<MdiIconView>().tintColor)
    }

    // ---- the theme's own values (#3671 review)

    /** A theme written the way many are: its Bubble colors from its own, by `var()`. */
    private val ordinary = arrayOf(
        "primary-color" to "#3366cc", "card-background-color" to "#223344", "my-red" to "#f00",
        "bubble-accent-color" to "rgb(var(--rgb-primary-color))", "bubble-main-background-color" to "var(--card-background-color)",
        "bubble-icon-color" to "rgba(var(--rgb-my-red), 0.5)", "bubble-line-background-color" to "var(--not-there, var(--primary-color))",
    )
    private val without = listOf(
        """{"type": "custom:bubble-card", "card_type": "button", "entity": "switch.fan"}""",
        """{"type": "custom:bubble-card", "card_type": "button", "entity": "light.lamp", "button_type": "slider"}""",
        """{"type": "custom:bubble-card", "card_type": "button", "button_type": "name", "name": "Hall", "sub_button": [{"entity": "switch.fan"}]}""",
        """{"type": "custom:bubble-card", "card_type": "separator", "name": "Den", "icon": "mdi:sofa"}""",
    )

    @Test fun cardsWithoutStylesDrawAsTheyDidUnderAThemeOfVariables() {
        val names = ordinary.toMap()
        for (json in without) assertFalse(json, BubbleLook.of(context(theme(names)), LovelaceParser.parseCard(JSONObject(json))).unreadable)
        val host = host(themes(names), without.joinToString())
        assertEquals("no web card for one of them", without.size to 0, host.bubble() to host.web())
        assertEquals(0, host.lastMetrics.webIslandCards)
        val fan = build(without[0], theme(names))
        assertEquals(0xFF3366CC.toInt(), fill(fan.buttonTarget!!))
        assertEquals(0xFF223344.toInt(), fill(fan.container()))
        assertEquals(0x80FF0000.toInt(), fan.first<MdiIconView>().tintColor)
    }

    @Test fun aThemesValueIsWorkedOutOnThePageNotOnTheCard() {
        val page = theme("bubble-accent-color" to "#f00", "my-text" to "var(--bubble-accent-color)")
        val card = look("ha-card { --bubble-accent-color: #00f } .bubble-name { color: var(--my-text) } .bubble-state { color: var(--bubble-accent-color) }", page)
        assertEquals("the page's accent", RED, card.name())
        assertEquals("the card's own", BLUE, card.paint(BubbleStyles.STATE, "color", UNSET))
        assertEquals("one of Home Assistant's that names the theme's", BLUE, look(".bubble-name { color: var(--mdc-theme-primary) }", theme("primary-color" to "#00f")).name())
        val red = theme("primary-color" to "#f00")
        val inside = BubbleLook.of(BubbleStyles.parse(".bubble-name { color: var(--mdc-theme-primary) } .bubble-state { color: var(--primary-color) }"), red, outer = mapOf("primary-color" to "#00f"))
        assertEquals("which is worked out on the page too, whatever a card around it sets", RED, inside.name())
        assertEquals("what that card sets is for those in it", BLUE, inside.paint(BubbleStyles.STATE, "color", UNSET))
        val round = theme("my-accent" to "var(--my-other)", "my-other" to "var(--my-accent)")
        assertEquals("an invalid one leaves the fallback", RED, look(".bubble-name { color: var(--my-accent, #f00) }", round).name())
        assertFalse(look(".bubble-name { color: var(--my-accent, #f00) }", round).unreadable)
    }

    @Test fun aCardWithoutStylesNeverAsksTheTheme() {
        val glow = "linear-gradient(90deg, red, blue)"
        val names = BubbleUses(JSONObject("""{"sub_button": [{}]}"""), "light.lamp").names { false }.flatten().toSet() + "bubble-line-background-color"
        val host = host(themes(names.associateWith { glow }), without.joinToString())
        assertEquals("all Vitro's, as before", without.size to 0, host.bubble() to host.web())
        assertNull(host.fallbackDecision(LovelaceParser.parseView(0, JSONObject("""{"cards": [${List(IslandBudget.LARGE + 1) { without[3] }.joinToString()}]}"""))))
        for (json in without) assertTrue(json, BubbleLook.of(context(theme(names.associateWith { glow })), LovelaceParser.parseCard(JSONObject(json))).vars.isEmpty())
    }

    @Test fun aWebCardMovesFromTheTierThatCountedIt() {
        val styled = card(".bubble-button-card-container { background: var(--my-glow) }", """"entity": "switch.fan",""")
        val auto = """{"type": "custom:auto-entities", "card": {"type": "vertical-stack", "cards": [$styled, $styled]}, "filter": {"include": []}, "show_empty": true}"""
        for ((cards, hacs, web) in listOf(Triple("$styled, ${without[3]}", 1, 1), Triple(auto, 1, 0))) {
            val m = host(themes("my-glow" to gradient), cards).lastMetrics
            assertEquals(cards, hacs to web, m.nativeHacsCards to m.webIslandCards)
        }
    }

    @Test fun anEmptyVariableIsThereAndIsNoColor() {
        assertTrue(look(".bubble-name { color: var(--my-ink, #f00) }", theme("my-ink" to " ")).unreadable)
        assertEquals("one that isn't there", RED, look(".bubble-name { color: var(--my-ink, #f00) }").name())
    }

    @Test fun aColorTheCardDoesNotUseIsNoReasonForAWebCard() {
        val glow = "linear-gradient(90deg, red, blue)"
        fun web(css: String, more: String = """"entity": "switch.fan",""", type: String = "button", vararg vars: Pair<String, String>) =
            BubbleLook.of(context(theme(mapOf("my-glow" to glow) + vars)), LovelaceParser.parseCard(JSONObject(card(css, more, type)))).unreadable
        val main = "ha-card { --bubble-button-main-background-color: var(--my-glow) }"
        val line = "ha-card { --bubble-line-background-color: var(--my-glow) }"
        assertTrue(web(main))
        assertFalse("a separator has no container", web(main, """"name": "Den",""", "separator"))
        assertTrue(web(line, """"name": "Den",""", "separator"))
        assertFalse("a button has no line", web(line))
        assertFalse("another rule gives the container its background", web("$main .bubble-button-card-container { background: red }"))
        assertFalse("behind a name that comes first", web("ha-card { --bubble-main-background-color: var(--my-glow); --bubble-button-main-background-color: red }"))
        assertFalse("which the theme can give too", web("ha-card { --bubble-main-background-color: var(--my-glow) }", vars = arrayOf("bubble-button-main-background-color" to "red")))
        val accent = "ha-card { --bubble-accent-color: var(--my-glow) }"
        assertTrue(web(accent))
        assertFalse("nothing in it takes the accent color", web(accent, """"button_type": "name", "name": "Hall","""))
        assertTrue("its sub-button does", web(accent, """"button_type": "name", "name": "Hall", "sub_button": [{"entity": "switch.fan"}],"""))
        assertFalse("a rule for a part it doesn't have", web(".bubble-line { background: var(--my-glow) }"))
        assertFalse("a rule that loses to Bubble's own", web(".bubble-icon { color: var(--my-glow) }"))
        assertTrue(web(".bubble-icon { color: var(--my-glow) !important }"))
    }

    @Test fun threeNumbersBehindRgbaAreThreeNumbers() {
        fun tint(numbers: String) = look(".bubble-name { color: rgba(var(--my-numbers), .5) }", theme("my-numbers" to numbers))
        assertEquals(0x80010203.toInt(), tint("1, 2, 3").name())
        for (other in listOf("1 2 3", "1, 2", "1, 2, 3, .5", "1 2 3 / .5", "red")) assertTrue(other, tint(other).unreadable)
    }

    @Test fun anEntityWithANumberTakesTheIconColorThenItsOwnFallback() {
        val lamp = EntityState("input_number.level", "42", mapOf("friendly_name" to "Level", "min" to 0, "max" to 100))
        val raw = JSONObject("""{"type": "custom:bubble-card", "card_type": "button", "button_type": "slider", "entity": "input_number.level"}""")
        fun colors(css: String) = theme("bubble-accent-color" to "#123456").let { BubbleColors(context(it), look(css, it).vars) }
        fun slider(c: BubbleColors) = c.sliderFill(lamp, raw).first
        fun sub(c: BubbleColors) = c.subButton(lamp, JSONObject(), raw, ownEntity = true, cardColor = null).background
        val accents = colors("ha-card { --bubble-accent-color: #00f; --bubble-button-accent-color: #f00 }")
        assertEquals("the slider's fallback is the button's accent color", RED, slider(accents))
        assertEquals("a sub-button's isn't", BLUE, sub(accents))
        val green = colors("ha-card { --bubble-icon-color: #0f0; --bubble-accent-color: #00f }")
        assertEquals(GREEN, slider(green)); assertEquals(GREEN, sub(green))
        val plain = BubbleColors(context(theme("bubble-accent-color" to "#00f", "bubble-button-accent-color" to "#f00", "bubble-icon-color" to "#0f0")))
        assertEquals("the theme's own (#3677)", GREEN to GREEN, slider(plain) to sub(plain))
        val accented = BubbleColors(context(theme("bubble-accent-color" to "#00f", "bubble-button-accent-color" to "#f00")))
        assertEquals("without an icon color", RED to BLUE, slider(accented) to sub(accented))
        val unset = BubbleColors(context(theme()))
        assertEquals("without any of them, Bubble's blue on both", unset.accentColor() to unset.accentColor(), slider(unset) to sub(unset))
        val off = lamp.copy(state = "0")
        assertEquals("off, the plain fill", BLUE, plain.sliderFill(off, raw).first)
    }

    /** `background-color` of a value that's no color is none at all, not the next name in Bubble's list (#3676). */
    @Test fun aGradientBehindABubbleColorPaintsNothing() {
        fun colors(vararg vars: Pair<String, String>, type: String = "button") = BubbleColors(context(theme("secondary-background-color" to "#0f0", "card-background-color" to "#f00", *vars)), type = type)
        val on = EntityState("switch.pump", "on", emptyMap())
        val raw = JSONObject("""{"type": "custom:bubble-card", "card_type": "button", "button_type": "switch", "entity": "switch.pump"}""")
        assertEquals(GREEN, colors().mainBackground()); assertEquals(RED, colors().iconBackground())
        for (image in listOf(gradient, "url(/local/a.png)", "none")) {
            assertEquals("the card", 0, colors("bubble-button-main-background-color" to image).mainBackground())
            assertEquals("further down the list", 0, colors("background-color-2" to image).mainBackground())
            assertEquals("one before it is a color", BLUE, colors("bubble-main-background-color" to "#00f", "background-color-2" to image).mainBackground())
            assertEquals("its icon's circle", 0, colors("bubble-icon-background-color" to image).iconBackground())
            assertEquals("the theme's own card background", 0, colors("card-background-color" to image).iconBackground())
            assertEquals("a separator's line", 0, colors("bubble-line-background-color" to image, type = "separator").lineColor())
            assertEquals("a media player's slider", 0, colors("bubble-media-player-slider-background-color" to image, type = "media-player").mediaSliderBackground())
            assertEquals("a button that's on", 0, colors("bubble-button-accent-color" to image).buttonBackground("switch", on, raw).first)
            assertEquals("a slider's fill", 0, colors("bubble-accent-color" to image).sliderFill(on, raw).first)
            val off = colors("bubble-sub-button-background-color" to image).subButton(on.copy(state = "off"), JSONObject(), raw, ownEntity = false, cardColor = null)
            assertEquals("a sub-button", 0, off.background)
            val lit = colors("bubble-accent-color" to image).subButton(on, JSONObject(), raw, ownEntity = true, cardColor = null)
            assertEquals("one that's on, its text the theme's", 0 to context(theme()).theme.primaryTextColor, lit.background to lit.text)
            assertEquals("a menu", 0, colors("bubble-select-list-background-color" to image).menu().background)
            assertEquals("an icon's color is the text's then", context(theme()).theme.primaryTextColor, colors("bubble-icon-color" to image).iconColor(on, raw))
        }
        assertEquals("a mix is a color", 0xFF800080.toInt(), colors("bubble-main-background-color" to "color-mix(in srgb, red, blue)").mainBackground())
        assertEquals("a color Vitro can't read is still one: the next, as before", GREEN, colors("bubble-main-background-color" to "oklch(0.7 0.1 150)").mainBackground())
    }

    /** A pop-up's close button has `background`, which does draw a gradient. */
    @Test fun aPopUpWithAGradientOfItsOwnOpensInHomeAssistant() {
        fun reason(vararg vars: Pair<String, String>) = dev.glassworks.engine.vitro.ui.bubblePopUpReason(theme(*vars))
        assertNull(reason()); assertNull(reason("bubble-pop-up-main-background-color" to "#123"))
        assertNotNull(reason("bubble-pop-up-main-background-color" to gradient))
        assertNotNull(reason("bubble-secondary-background-color" to gradient))
        assertNull("one before it is a color", reason("bubble-pop-up-main-background-color" to "#123", "bubble-secondary-background-color" to gradient))
    }

    // ---- where the card goes, by the theme there is now

    private val gradient = "linear-gradient(90deg, red, blue)"
    private val bubbleScript = listOf(LovelaceResource("/hacsfiles/Bubble-Card/bubble-card.js", "module"))

    private fun host(catalog: ThemeCatalog, cards: String): VitroView {
        val host = VitroView(activity, store, android.graphics.Color.BLACK)
        host.holdFirstBuildForStatesMs = 0
        host.useTestSession(accessToken = { FakeHaServer.TOKEN })
        host.resourcesList = bubbleScript
        host.setThemes(catalog)
        host.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"cards": [$cards]}]}""")), null)
        ShadowLooper.idleMainLooper()
        return host
    }

    private fun VitroView.bubble() = all(this).filterIsInstance<BubbleCardView>().size
    private fun VitroView.web() = all(this).filterIsInstance<WebIslandCardView>().size

    @Test fun aCardWhoseThemeHasAGradientIsAWebCardAndBackWhenTheThemeChanges() {
        val styled = card(".bubble-button-card-container { background: var(--my-glow) }", """"entity": "switch.fan",""")
        for (cards in listOf(styled, """{"type": "vertical-stack", "cards": [$styled]}""")) {
            val host = host(themes("my-glow" to "#123456"), cards)
            assertEquals(1 to 0, host.bubble() to host.web())
            host.setThemes(themes("my-glow" to gradient)); ShadowLooper.idleMainLooper()
            assertEquals("while it's shown", 0 to 1, host.bubble() to host.web())
            assertEquals(1, host.lastMetrics.webIslandCards)
            host.setThemes(themes("my-glow" to "#654321")); ShadowLooper.idleMainLooper()
            assertEquals(1 to 0, host.bubble() to host.web())
        }
    }

    @Test fun aGradientInOneModeOnlyCountsInThatMode() {
        val styled = card("ha-card { --bubble-button-main-background-color: var(--my-glow) }", """"entity": "switch.fan",""")
        val view = LovelaceParser.parseView(0, JSONObject("""{"cards": [$styled]}"""))
        val host = VitroView(activity, store, android.graphics.Color.BLACK)
        for ((dark, web) in listOf(true to true, false to false)) {
            host.setThemes(themes("my-glow" to "#123456", dark = mapOf("my-glow" to gradient)))
            val theme = ThemeResolver.resolve(themes("my-glow" to "#123456", dark = mapOf("my-glow" to gradient)), dark, "mine")
            assertEquals("dark $dark", web, BubbleLook.of(BubbleStyles.of(view.cards[0]), theme).unreadable)
        }
    }

    @Test fun withoutBubblesScriptTheViewGoesToTheFrontendAndItsWebCardsCountToTheBudget() {
        val styled = card(".bubble-line { background: var(--my-glow) }", """"name": "Den",""", "separator")
        fun view(n: Int) = LovelaceParser.parseView(0, JSONObject("""{"cards": [${List(n) { styled }.joinToString()}]}"""))
        val bare = VitroView(activity, store, android.graphics.Color.BLACK)
        bare.setThemes(themes("my-glow" to gradient))
        assertEquals("custom:bubble-card", bare.fallbackDecision(view(1))?.cardType)
        bare.setThemes(themes("my-glow" to "#123456"))
        assertNull(bare.fallbackDecision(view(1)))
        val host = host(themes("my-glow" to gradient), styled)
        assertNull(host.fallbackDecision(view(IslandBudget.SMALL)))
        assertNotNull(host.fallbackDecision(view(IslandBudget.LARGE + 1)))
    }

    @Test fun theViewCountsWhatACardAroundThemSetsWithCardMod() {
        val styled = card(".bubble-line { background: var(--my-panel) }", """"name": "Den",""", "separator")
        fun stack(value: String, n: Int, type: String = "vertical-stack") =
            """{"type": "$type", "card_mod": {"style": ":host { --my-panel: $value }"}, "cards": [${List(n) { styled }.joinToString()}]}"""
        fun view(cards: String) = LovelaceParser.parseView(0, JSONObject("""{"cards": [$cards]}"""))
        val bare = VitroView(activity, store, android.graphics.Color.BLACK)
        assertEquals("no script to draw it with", "custom:bubble-card", bare.fallbackDecision(view(stack("linear-gradient(red, blue)", 1)))?.cardType)
        assertNull(bare.fallbackDecision(view(stack("#123456", 1))))
        val host = host(themes(emptyMap()), stack("linear-gradient(red, blue)", 2))
        assertEquals("built and counted alike", 0 to 2, host.bubble() to host.web())
        assertEquals(2, host.lastMetrics.webIslandCards)
        assertNotNull(host.fallbackDecision(view(stack("linear-gradient(red, blue)", IslandBudget.LARGE + 1))))
        // One it sets from the theme's: only the two together say what it is.
        val alias = stack("var(--my-glow)", 2)
        for ((glow, web) in listOf(gradient to 2, "#123456" to 0)) {
            val themed = host(themes("my-glow" to glow), alias)
            assertEquals("built, $glow", 2 - web to web, themed.bubble() to themed.web())
            assertEquals("counted", web, themed.lastMetrics.webIslandCards)
            themed.resourcesList = emptyList()
            assertEquals("no script to draw it with", web > 0, themed.fallbackDecision(themed.dashboard!!.views[0])?.cardType == "custom:bubble-card")
        }
        // The nearer card's value is the one in force.
        assertNull(bare.fallbackDecision(view("""{"type": "vertical-stack", "card_mod": {"style": ":host { --my-panel: linear-gradient(red, blue) }"}, "cards": [${stack("#123456", 1)}]}""")))
    }

    @Test fun aNameBehindAMissingOneLeavesTheFallback() {
        for (element in listOf(":host", "ha-card")) {
            val css = "$element { --bubble-accent-color: var(--not-there); --bubble-icon-color: var(--bubble-accent-color, #f00) } .bubble-name { color: var(--bubble-icon-color) }"
            assertEquals(element, RED, look(css).name())
            assertFalse(element, look(css).unreadable)
        }
        // Home Assistant's `--mdc-theme-primary: var(--primary-color)`, under a theme whose own color is invalid, and one where it's empty.
        val alias = ".bubble-name { color: var(--mdc-theme-primary, #f00) }"
        assertEquals("missing with it", RED, look(alias, theme("primary-color" to "var(--not-there)")).name())
        assertFalse(look(alias, theme("primary-color" to "var(--not-there)")).unreadable)
        assertTrue("an empty one is there", look(alias, theme("primary-color" to " ")).unreadable)
    }

    @Test fun aPartThatNeverShowsIsNoReasonForAWebCard() {
        fun web(css: String, more: String, type: String = "button") =
            BubbleLook.of(context(theme("my-glow" to gradient)), LovelaceParser.parseCard(JSONObject(card(css, more, type)))).unreadable
        val fan = """"entity": "switch.fan","""
        val icon = ".bubble-icon { color: var(--my-glow) !important }"
        val circle = ".bubble-icon-container { background: var(--my-glow) }"
        val name = ".bubble-name { color: var(--my-glow) }"
        val state = ".bubble-state { color: var(--my-glow) }"
        for (css in listOf(icon, circle)) { assertTrue(css, web(css, fan)); assertFalse(css, web(css, """$fan "show_icon": false,""")) }
        assertTrue(web(name, fan)); assertFalse(web(name, """$fan "show_name": false,"""))
        assertFalse("a switch says no state unless it's asked to", web(state, fan))
        assertTrue(web(state, """$fan "show_state": true,""")); assertTrue(web(state, """$fan "button_type": "state","""))
        assertTrue("a line that may say something later", web(state, """$fan "show_attribute": true, "attribute": "brightness","""))
        assertTrue(web(icon, """"icon": "mdi:sofa",""", "separator")); assertFalse(web(icon, """"name": "Den",""", "separator"))
        assertTrue(web(name, """"name": "Den",""", "separator")); assertFalse(web(name, """"icon": "mdi:sofa",""", "separator"))
        val accent = "ha-card { --bubble-accent-color: var(--my-glow) }"
        assertTrue("a switch's background", web(accent, """$fan "show_icon": false,"""))
        assertFalse("a state button has none", web(accent, """$fan "show_icon": false, "button_type": "state","""))
    }

    @Test fun aCardAutoEntitiesMakesCountsWithTheEntityItGets() {
        val rule = JSONObject("""{"type": "custom:bubble-card", "card_type": "button", "styles": "ha-card { --bubble-accent-color: var(--my-glow) }"}""")
        val auto = """{"type": "custom:auto-entities", "card_param": "cards", "card": {"type": "vertical-stack"}, "filter": {"include": [{"domain": "switch", "options": $rule}]}}"""
        val view = LovelaceParser.parseView(0, JSONObject("""{"cards": [$auto]}"""))
        val bare = VitroView(activity, store, android.graphics.Color.BLACK)
        for ((glow, away) in listOf(gradient to true, "#123456" to false)) {
            bare.setThemes(themes("my-glow" to glow))
            assertEquals("no script, $glow", away, bare.fallbackDecision(view)?.cardType == "custom:bubble-card")
            val host = host(themes("my-glow" to glow), auto)
            assertEquals("built, $glow", if (away) 0 to 1 else 1 to 0, host.bubble() to host.web())
        }
    }

    /** A view and a pop-up without a theme of their own have the one the person picked, not the server's default. */
    @Test fun theUsersOwnThemeIsTheOneCounted() {
        val styled = card(".bubble-line { background: var(--my-glow) }", """"name": "Den",""", "separator")
        fun catalog(server: String, own: String) = ThemeCatalog("server", themes = mapOf("server" to server, "own" to own).mapValues { ThemeCatalog.ThemeDefinition(mapOf("my-glow" to it.value)) })
        val popUp = """{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#den", "name": "Den", "cards": [$styled]}"""
        for ((server, own, web) in listOf(Triple("#123456", gradient, 1), Triple(gradient, "#123456", 0))) {
            val host = host(catalog(server, own), "$styled, $popUp")
            host.setUserTheme("own", null); ShadowLooper.idleMainLooper()
            assertEquals("built, own $own", 1 - web to web, host.bubble() to host.web())
            assertEquals("counted", web, host.lastMetrics.webIslandCards)
            host.resourcesList = emptyList()
            val view = host.dashboard!!.views[0]
            assertEquals("the view, with no script", web == 1, host.fallbackDecision(view) != null)
            assertEquals("its pop-up", web == 1, host.popUps.reason(view, view.popUps.getValue("#den")) != null)
        }
    }

    private companion object {
        const val GREEN = 0xFF00FF00.toInt()
        const val RED = 0xFFFF0000.toInt()
        const val BLUE = 0xFF0000FF.toInt()
        const val UNSET = 0x01020304
    }
}
