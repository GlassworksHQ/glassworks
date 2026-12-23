/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.BubbleCardView
import dev.glassworks.engine.vitro.cards.BubbleLook
import dev.glassworks.engine.vitro.cards.BubbleStyles
import dev.glassworks.engine.vitro.cards.BubbleTextLine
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

    private fun theme(vararg vars: Pair<String, String>, dark: Boolean = true): ResolvedTheme = ThemeResolver.resolve(themes(vars.toMap()), dark, "mine")

    private fun look(css: String, theme: ResolvedTheme = theme()) = BubbleLook.of(BubbleStyles.parse(css), theme)

    private fun BubbleLook.name(): Int? = color(BubbleStyles.NAME, "color", unset = UNSET)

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
        assertTrue("the theme's own, without styles", BubbleLook.of(null, bubbles).unreadable)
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
        assertEquals(.5f, under.alpha, 0f)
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
        assertEquals(.5f, name.alpha, 0f)
        assertEquals(10f, state.textSize, 0f)
        assertEquals(.1f, state.letterSpacing, 1e-4f)
        assertEquals("Bubble's own", .7f, state.alpha, 0f)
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
        // The theme's own Bubble color, on a card without styles.
        host.setThemes(themes("bubble-line-background-color" to gradient))
        val plain = """{"type": "custom:bubble-card", "card_type": "separator", "name": "Den"}"""
        assertNotNull(host.fallbackDecision(LovelaceParser.parseView(0, JSONObject("""{"cards": [${List(IslandBudget.LARGE + 1) { plain }.joinToString()}]}"""))))
    }

    private companion object {
        const val RED = 0xFFFF0000.toInt()
        const val BLUE = 0xFF0000FF.toInt()
        const val UNSET = 0x01020304
    }
}
