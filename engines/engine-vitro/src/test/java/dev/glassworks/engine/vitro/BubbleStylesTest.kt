/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import kotlin.math.floor
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.cards.BubbleCardView
import dev.glassworks.engine.vitro.cards.BubbleColors
import dev.glassworks.engine.vitro.cards.BubbleLook
import dev.glassworks.engine.vitro.cards.BubblePopUpSheet
import dev.glassworks.engine.vitro.cards.BubbleSliderFrame
import dev.glassworks.engine.vitro.cards.BubbleStyles
import dev.glassworks.engine.vitro.cards.BubbleSubButtonView
import dev.glassworks.engine.vitro.cards.BubbleTextLine
import dev.glassworks.engine.vitro.cards.BubbleUses
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.compat.IslandBudget
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.BubblePopUp
import dev.glassworks.engine.vitro.model.BubblePopUps
import dev.glassworks.engine.vitro.model.BubbleSubButtons
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.PopUpCards
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.fallbackDecision
import dev.glassworks.engine.vitro.ui.viewTheme
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.time.Duration

/** A Bubble Card's own plain CSS (#3545): which rule wins, against Bubble's own and in the theme there is now. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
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

    private fun inlineFill(type: String, host: String, entity: String, extra: String = "", css: String = ""): Int {
        val sub = """{"entity":"$entity","sub_button_type":"slider","always_visible":true}"""
        val json = card(css, """"entity":"$host","sub_button":[$sub],$extra""", type)
        return build(json).first<BubbleSliderFrame>().track.paintedColor
    }

    @Test fun inlineLightClassBelongsToTheButtonOrPopUpHeader() {
        store.putLocal(EntityState("number.level", "0", emptyMap()))
        val plain = inlineFill("button", "switch.fan", "number.level")
        val lit = inlineFill("button", "light.lamp", "number.level")
        assertEquals(Color.argb(179, 225, 225, 210), lit)
        assertEquals(lit, inlineFill("pop-up", "light.lamp", "number.level"))
        assertEquals(plain, inlineFill("button", "light.lamp", "number.level", """"use_accent_color":true,"""))
        assertEquals(plain, inlineFill("button", "light.lamp", "number.level", """"button_type":"name","""))
        store.putLocal(EntityState("light.lamp", "level 1", emptyMap()))
        assertEquals(plain, inlineFill("button", "light.lamp", "number.level"))
        store.putLocal(EntityState("light.lamp", "on", mapOf("unit_of_measurement" to "°C")))
        assertEquals(plain, inlineFill("button", "light.lamp", "number.level"))
    }

    @Test fun inlineFillAndOpacityCompeteWithTheHostLightClassAndTheSlidersOwnOnColor() {
        store.putLocal(EntityState("number.level", "0", emptyMap()))
        store.putLocal(EntityState("light.other", "off", emptyMap()))
        val css = ".bubble-range-fill { background: #f00; opacity: 0.4 }"
        fun painted(host: String, id: String) = inlineFill("button", host, id, css = css)
        assertEquals(Color.argb(179, 225, 225, 210), painted("light.lamp", "number.level"))
        assertEquals(Color.argb(102, 255, 0, 0), painted("switch.fan", "light.other"))
        assertEquals(255, Color.alpha(painted("switch.fan", "light.lamp")))
        store.putLocal(EntityState("number.level", "50", emptyMap()))
        assertEquals(102, Color.alpha(painted("switch.fan", "number.level")))
    }

    @Test fun standaloneContainerVariablesWinOverTheSharedOnes() {
        val css = ":host { --bubble-sub-buttons-main-background-color: #00f; --bubble-main-background-color: #f00; --bubble-sub-buttons-border-radius: 7px; --bubble-border-radius: 20px }"
        val json = card(css, type = "sub-buttons")
        val view = all(host(themes(), json)).filterIsInstance<BubbleCardView>().single()
        assertEquals(BLUE, fill(view.container()))
        assertEquals(7f, (view.container().background as GradientDrawable).cornerRadius, 0f)
    }

    @Test fun hiddenStandaloneFrameIgnoresAnUnsupportedThemeBorderOrShadow() {
        val hidden = card("", """"hide_main_background":true,""", "sub-buttons")
        val visible = card("", type = "sub-buttons")
        for (property in listOf("bubble-sub-buttons-border" to "2px dashed red", "bubble-box-shadow" to "inset 0 0 2px red")) {
            val host = host(themes(property), "$hidden, $visible")
            assertEquals(property.first, 1 to 1, host.bubble() to host.web())
            assertEquals(property.first, 1, host.lastMetrics.webIslandCards)
        }
    }

    @Test fun standaloneStylesSeeTheBaseContainerAndOnlyTheBottomControls() {
        val theme = theme("glow" to "linear-gradient(90deg, red, blue)")
        val buttons = """"sub_button":{"main":[{"entity":"light.lamp"}],"bottom":[{"icon":"mdi:home"}]},"""
        fun web(css: String, extra: String = "") =
            BubbleLook.of(LovelaceParser.parseCard(JSONObject(card(css, buttons + extra, "sub-buttons"))), theme).unreadable
        val hidden = """"hide_main_background":true,"""
        assertFalse(web(".bubble-container { background: var(--glow) }", hidden))
        assertFalse(web(".bubble-container { border: 1px solid var(--glow) }", hidden))
        assertTrue(web(".bubble-container { background: var(--glow) }"))
        assertTrue(web(".bubble-sub-button { background: var(--glow) }", hidden))
        assertFalse(web(".bubble-button-card-container { background: var(--glow) }"))
        assertFalse(web(".bubble-name { color: var(--glow) }"))
        assertFalse(web(".bubble-range-fill { background: var(--glow) }", """"button_type":"slider","entity":"light.lamp","""))
        assertTrue(web(".bubble-sub-button-1 { background: var(--glow) }"))
        assertFalse(web(".bubble-sub-button-2 { background: var(--glow) }"))
        assertTrue(web(":host { --bubble-main-background-color: var(--glow) }"))
        assertFalse(web(":host { --bubble-main-background-color: var(--glow) }", """"hide_main_background":true,"""))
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

    @Test fun ordinarySubButtonsCompareAgainstTheComputedSliderFill() {
        val number = EntityState("input_number.level", "30", emptyMap())
        val fan = EntityState("switch.fan", "on", emptyMap())
        val card = JSONObject("""{"card_type":"button","button_type":"slider","entity":"input_number.level"}""")
        val accent = Color.rgb(51, 102, 204)
        for (icon in listOf(false, true)) {
            val vars = mutableMapOf("bubble-accent-color" to "#3366cc", "bubble-button-accent-color" to "#c62828")
            if (icon) vars["bubble-icon-color"] = "#2e7d32"
            val colors = BubbleColors(context(theme()), vars)
            val behind = colors.behindOnSlider(number, card)
            fun background(s: EntityState) = colors.subButton(s, JSONObject(), card, s == number, behind).background
            assertEquals(if (icon) Color.rgb(46, 125, 50) else accent, background(number))
            assertEquals(accent, background(fan))
        }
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

    private fun conditionalHost(value: String, replies: MutableList<(JSONObject) -> Unit>): VitroView {
        val css = "{% if is_state(entity, 'on') %}\n.bubble-button-background { background: var(--my-glow) }\n{% endif %}"
        val styled = card(css, """"entity":"switch.fan",""")
        val host = VitroView(activity, store, Color.BLACK)
        host.holdFirstBuildForStatesMs = 0
        host.useTestSession(testSession(store, accessToken = { FakeHaServer.TOKEN }, subscribeWs = { msg, reply, _ ->
            if (msg.optString("type") == "render_template") replies.add(reply)
            val stop: () -> Unit = {}
            stop
        }))
        host.resourcesList = bubbleScript
        host.setThemes(themes("my-glow" to value))
        host.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"cards": [$styled]}]}""")), null)
        ShadowLooper.idleMainLooper()
        return host
    }

    @Test fun unreadableRenderedColorsUseTheWebCardIncludingAfterAThemeChange() {
        val replies = mutableListOf<(JSONObject) -> Unit>()
        val host = conditionalHost("#123456", replies)
        fun render() {
            replies.last()(JSONObject().put("result", ".bubble-button-background { background: var(--my-glow) }"))
            ShadowLooper.idleMainLooper()
        }
        render()
        assertEquals(1 to 0, host.bubble() to host.web())
        host.setThemes(themes("my-glow" to gradient))
        ShadowLooper.idleMainLooper()
        render()
        assertEquals(0 to 1, host.bubble() to host.web())
    }

    @Test fun unsupportedRenderedDeclarationsUseTheWebCard() {
        val replies = mutableListOf<(JSONObject) -> Unit>()
        val host = conditionalHost("#123456", replies)
        replies.single()(JSONObject().put("result", ""))
        ShadowLooper.idleMainLooper()
        assertEquals(1, host.bubble())
        replies.single()(JSONObject().put("result", ".bubble-name { transform: rotate(12deg) }"))
        ShadowLooper.idleMainLooper()
        assertEquals(0 to 1, host.bubble() to host.web())
    }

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
        for ((dark, web) in listOf(true to true, false to false)) {
            val theme = ThemeResolver.resolve(themes("my-glow" to "#123456", dark = mapOf("my-glow" to gradient)), dark, "mine")
            assertEquals("dark $dark", web, BubbleLook.of(BubbleStyles.of(view.cards[0]), theme).unreadable)
        }
    }

    @Test fun separatorStylesFollowItsEntityIconAndFriendlyName() {
        val icon = ".bubble-icon { color: red; opacity: 0.5; --mdc-icon-size: 30px }"
        val name = ".bubble-name { color: blue; opacity: 0.75; font-size: 18px }"
        fun separator(css: String, more: String = "") =
            build(card(css, """"entity": "light.lamp", $more""", "separator"))
        for (css in listOf(icon, name, "$icon $name")) {
            val view = separator(css)
            if (icon in css) {
                val glyph = view.first<MdiIconView>()
                assertEquals(RED, glyph.tintColor)
                assertEquals(30, glyph.width)
                assertEquals(0.5f, glyph.alpha, 0.001f)
            }
            if (name in css) {
                val title = view.first<android.widget.TextView>()
                assertEquals("Desk Lamp", title.text.toString())
                assertEquals(BLUE, title.currentTextColor)
                assertEquals(18f, title.textSize, 0.01f)
                assertEquals(0.75f, title.alpha, 0.001f)
            }
        }
        val named = separator("$icon $name", """"button_type": "name",""")
        assertEquals(RED, named.first<MdiIconView>().tintColor)
        assertTrue(all(named).none { it is android.widget.TextView })
    }

    @Test fun onlyColorsForPartsTheSeparatorCanShowRequireTheWebView() {
        val entity = """"entity": "light.lamp","""
        val named = """"button_type": "name", $entity"""
        fun web(part: String, more: String): Int {
            val styled = card(".bubble-$part { color: var(--my-glow) }", more, "separator")
            val view = host(themes("my-glow" to gradient), styled)
            assertEquals(1, view.bubble() + view.web())
            assertEquals(view.web(), view.lastMetrics.webIslandCards)
            return view.web()
        }
        for (part in listOf("icon", "name")) {
            assertEquals(1, web(part, entity))
            assertEquals(0, web(part, ""))
        }
        assertEquals(1, web("icon", named))
        assertEquals(0, web("name", named))
        assertEquals(1, web("name", """"name": "Office", $named"""))
    }

    @Test fun aSeparatorCountsInheritedCardModColorsBeforeItsEntityArrives() {
        val styled = card(".bubble-name { color: var(--my-panel) }", """"entity": "light.pending",""", "separator")
        fun view(color: String) = host(themes(emptyMap()),
            """{"type": "vertical-stack", "card_mod": {"style": ":host { --my-panel: $color }"}, "cards": [$styled]}""")
        val unreadable = view(gradient)
        assertEquals(1, unreadable.web())
        assertEquals(1, unreadable.lastMetrics.webIslandCards)
        assertEquals(1, view("#123456").bubble())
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

    // ---- #3545: .bubble-container, .bubble-range-fill, .bubble-sub-button/-N, cursor, and pop-up styles

    @Test fun bubbleContainerAliasesButtonContainerAndStylesMediaPlayerAndSeparator() {
        val fanCard = """"entity": "switch.fan","""
        // On a button, .bubble-container and .bubble-button-card-container compete by !important and rule order.
        assertEquals(BLUE, fill(build(card(".bubble-container { background: #f00 } .bubble-button-card-container { background: #00f }", fanCard)).container()))
        assertEquals(RED, fill(build(card(".bubble-button-card-container { background: #00f } .bubble-container { background: #f00 }", fanCard)).container()))
        assertEquals(BLUE, fill(build(card(".bubble-button-card-container { background: #00f !important } .bubble-container { background: #f00 }", fanCard)).container()))
        // box-shadow: none clears the theme's --bubble-box-shadow.
        val shadowed = theme("bubble-box-shadow" to "0 2px 6px rgba(0, 0, 0, 0.3)")
        assertNotNull(build(card(".bubble-name { color: #fff }", fanCard), shadowed).castShadow)
        assertNull(build(card(".bubble-container { box-shadow: none; cursor: pointer }", fanCard), shadowed).castShadow)
        // Media player carries .bubble-container (not .bubble-button-card-container).
        store.putLocal(EntityState("media_player.tv", "playing", mapOf("friendly_name" to "TV")))
        val mp = build(card(".bubble-button-card-container { background: #f00 } .bubble-container { background: #00f; border: 2px solid #0f0 }", """"entity": "media_player.tv",""", "media-player"))
        assertEquals(BLUE, fill(mp.container()))
        assertEquals(2, (mp.container() as ViewGroup).getChildAt(0).left)
        // Separator carries .bubble-container, keeps overflow visible (no clipToOutline), and needs !important for border-radius in large layout.
        val sep = build(card(".bubble-container { background: #00f; border-radius: 8px }", """"name": "Den", "card_layout": "normal",""", "separator"))
        assertEquals(BLUE, fill(sep.container()))
        assertEquals(8f, (sep.container().background as GradientDrawable).cornerRadius, 0f)
        assertFalse(sep.container().clipToOutline)
        val sepLarge = build(card(".bubble-container { background: #00f; border-radius: 8px }", """"name": "Den", "card_layout": "large",""", "separator"))
        assertEquals(28f, (sepLarge.container().background as GradientDrawable).cornerRadius, 0f)
        val sepLargeImp = build(card(".bubble-container { background: #00f; border-radius: 8px !important }", """"name": "Den", "card_layout": "large",""", "separator"))
        assertEquals(8f, (sepLargeImp.container().background as GradientDrawable).cornerRadius, 0f)
        // Unreadable var on .bubble-container overridden by .bubble-button-card-container does not trigger fallback.
        val glow = theme("my-glow" to gradient)
        assertFalse(BubbleLook.of(context(glow), LovelaceParser.parseCard(JSONObject(card(".bubble-container { background: var(--my-glow) } .bubble-button-card-container { background: #00f }", fanCard)))).unreadable)
        assertTrue(BubbleLook.of(context(glow), LovelaceParser.parseCard(JSONObject(card(".bubble-container { background: var(--my-glow) }", """"entity": "media_player.tv",""", "media-player")))).unreadable)
    }

    @Test fun sliderRangeFillRespectsBubble343Specificity() {
        store.putLocal(EntityState("input_number.dim", "50", mapOf("friendly_name" to "Dim", "min" to 0, "max" to 100)))
        store.putLocal(EntityState("input_number.zero", "0", mapOf("friendly_name" to "Zero", "min" to 0, "max" to 100)))
        val lightOn = """"entity": "light.lamp", "button_type": "slider","""
        val numOn = """"entity": "input_number.dim", "button_type": "slider","""
        val numOff = """"entity": "input_number.zero", "button_type": "slider", "invert_slider_value": true,"""

        fun fillColor(css: String, more: String) = build(card(css, more)).first<BubbleSliderFrame>().track.paintedColor

        // On light: .slider-use-light-color sets background-color !important and .is-light .bubble-range-fill is 2 classes for opacity.
        val defaultLight = fillColor(".bubble-name { color: #fff }", lightOn)
        assertEquals("without !important loses to .slider-use-light-color", defaultLight, fillColor(".bubble-range-fill { background: #00f; opacity: 0.4 }", lightOn))
        val forcedLight = fillColor(".bubble-range-fill { background: #00f !important; opacity: 0.4 !important }", lightOn)
        assertEquals(Color.argb(102, 0, 0, 255), forcedLight)

        // On non-light: .slider-use-accent-color sets background-color !important (needs !important), opacity is 1-class (wins without !important).
        val defaultNum = fillColor(".bubble-name { color: #fff }", numOn)
        val nonImpNum = fillColor(".bubble-range-fill { background: #00f; opacity: 0.5 }", numOn)
        assertEquals("bg stays accent without !important", Color.rgb(Color.red(defaultNum), Color.green(defaultNum), Color.blue(defaultNum)), Color.rgb(Color.red(nonImpNum), Color.green(nonImpNum), Color.blue(nonImpNum)))
        assertEquals("opacity wins without !important on non-light", 128, Color.alpha(nonImpNum))
        assertEquals(Color.argb(128, 0, 0, 255), fillColor(".bubble-range-fill { background: #00f !important; opacity: 0.5 }", numOn))

        // Off non-light slider: neither .slider-use-*-color nor .is-light is set, so 1-class background wins without !important.
        assertEquals(BLUE, fillColor(".bubble-range-fill { background: #00f }", numOff))

        // Color slider (hue): .is-color-slider .bubble-range-fill is 2 classes + !important -> ignores 1-class .bubble-range-fill, even unreadable vars.
        val glow = theme("my-glow" to gradient)
        assertTrue(BubbleLook.of(context(glow), LovelaceParser.parseCard(JSONObject(card(".bubble-range-fill { background: var(--my-glow) !important }", lightOn)))).unreadable)
        assertFalse(BubbleLook.of(context(glow), LovelaceParser.parseCard(JSONObject(card(".bubble-range-fill { background: var(--my-glow) !important }", """$lightOn "light_slider_type": "hue",""")))).unreadable)
    }

    @Test fun subButtonsFollowBubble343NumberingCascadeAndMenuSpecificity() {
        store.putLocal(EntityState("select.mode", "auto", mapOf("friendly_name" to "Mode", "options" to listOf("auto", "off"))))
        store.putLocal(EntityState("select.idle", "off", mapOf("friendly_name" to "Idle", "options" to listOf("off", "on"))))

        // Bubble 3.4.3 changes.js numbering: explicit main groups first, then loose main buttons, then bottom groups, then loose bottom.
        val mixedRaw = JSONObject("""{"sub_button": {"main": [{"name": "LooseMain"}, {"group": [{"name": "Grp1"}, {"name": "Grp2"}]}], "bottom": [{"name": "LooseBot"}, {"group": [{"name": "BotGrp"}]}]}}""")
        val byName = BubbleSubButtons.of(mixedRaw)!!.all.associate { it.raw.getString("name") to it.index }
        assertEquals(mapOf("Grp1" to 1, "Grp2" to 2, "LooseMain" to 3, "BotGrp" to 4, "LooseBot" to 5), byName)

        // Generic .bubble-sub-button vs indexed .bubble-sub-button-2: same specificity, later rule / !important wins.
        val subs = """"entity": "switch.fan", "sub_button": [{"entity": "switch.fan", "name": "one", "show_name": true}, {"entity": "switch.fan", "name": "two", "show_name": true}],"""
        val v = build(card(".bubble-sub-button { background: #f00; color: #0f0; opacity: 0.8; border: 1px solid #fff; border-radius: 6px; text-transform: uppercase } .bubble-sub-button-2 { background: #00f }", subs))
        val views = v.subLayer!!.views.values.toList()
        assertEquals(RED, fill(views[0]))
        assertEquals(BLUE, fill(views[1]))
        assertEquals(0.8f, views[0].alpha, 0f)
        assertEquals("ONE", all(views[0]).filterIsInstance<BubbleTextLine>().first().wholeText.toString())
        assertEquals(GREEN, all(views[0]).filterIsInstance<BubbleTextLine>().first().currentTextColor)
        assertTrue(views[0].background is LayerDrawable)

        // Active menu (.bubble-sub-button.is-select.background-on = 3 classes) needs !important for background; off menu doesn't.
        val menuOn = """"entity": "switch.fan", "sub_button": [{"entity": "select.mode"}],"""
        val menuOff = """"entity": "switch.fan", "sub_button": [{"entity": "select.idle"}],"""
        val plainMenuBg = fill(build(card(".bubble-name { color: #fff }", menuOn)).subLayer!!.views.values.first())
        assertEquals("active menu loses without !important", plainMenuBg, fill(build(card(".bubble-sub-button-1 { background: #00f }", menuOn)).subLayer!!.views.values.first()))
        assertEquals("active menu wins with !important", BLUE, fill(build(card(".bubble-sub-button-1 { background: #00f !important }", menuOn)).subLayer!!.views.values.first()))
        assertEquals("off menu wins without !important", BLUE, fill(build(card(".bubble-sub-button-1 { background: #00f }", menuOff)).subLayer!!.views.values.first()))

        // Unreadable var on unused sub-button index doesn't fall back; used index does; overridden generic doesn't.
        val glow = theme("my-glow" to gradient)
        assertFalse(BubbleLook.of(context(glow), LovelaceParser.parseCard(JSONObject(card(".bubble-sub-button-3 { background: var(--my-glow) }", subs)))).unreadable)
        assertTrue(BubbleLook.of(context(glow), LovelaceParser.parseCard(JSONObject(card(".bubble-sub-button-2 { background: var(--my-glow) }", subs)))).unreadable)
        assertFalse(BubbleLook.of(context(glow), LovelaceParser.parseCard(JSONObject(card(".bubble-sub-button { background: var(--my-glow) } .bubble-sub-button-1 { background: #00f }", """"entity": "switch.fan", "sub_button": [{"entity": "switch.fan"}],""")))).unreadable)
    }

    @Test fun popUpStylesFollowBubble343SpecificityLayeringAndFallback() {
        fun popUpSheet(css: String, more: String = "", theme: ResolvedTheme = theme(), old: Boolean = false): BubblePopUpSheet {
            val raw = JSONObject("""{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#p", "name": "Room", "entity": "switch.fan", $more "styles": ${JSONObject.quote(css)}}""")
            val popUp = BubblePopUp(LovelaceParser.parseCard(raw), "#p", emptyList(), old = old)
            val sheet = BubblePopUpSheet(context(theme), popUp, View(activity), onClose = {}, onClosed = {})
            ShadowLooper.idleMainLooper()
            sheet.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
            sheet.layout(0, 0, 800, 600)
            return sheet
        }

        val named = popUpSheet(".bubble-container { color: #f00 }", """"button_type":"name",""")
        assertEquals(RED, named.header!!.first<MdiIconView>().tintColor)

        // 1. .bubble-pop-up paints behind .bubble-pop-up-background; .bubble-pop-up-background: none reveals .bubble-pop-up.
        val layered = popUpSheet(".bubble-pop-up { background: #f00; border: 2px solid #0f0; opacity: 0.9 } .bubble-pop-up-background { background: #00f; border-radius: 12px; opacity: 0.8 } .bubble-pop-up-container { background: #112233; opacity: 0.7 } .bubble-close-button { background: #223344; border-radius: 50%; opacity: 0.6 } .bubble-close-icon { color: #0f0; opacity: 0.5 } .bubble-backdrop { background: #010203; opacity: 0.4 }")
        assertEquals(RED, fill(layered.shell))
        assertEquals(0.9f, layered.shell.alpha, 0f)
        assertEquals(2, layered.shell.paddingLeft)
        assertEquals(BLUE, fill(layered.popUpBackground))
        assertEquals(12f, (layered.popUpBackground.background as GradientDrawable).cornerRadius, 0f)
        assertEquals(0.8f, layered.popUpBackground.alpha, 0f)
        assertEquals(0xFF112233.toInt(), layered.containerBackgroundColor)
        assertNull("container background draws in onDraw so fading edges fade it", layered.scroller.background)
        assertEquals("layered pop-up keeps the mask", 0, layered.scroller.solidColor)
        assertEquals("default 88% pop-up keeps the mask", 0, popUpSheet("").scroller.solidColor)
        val opaque = popUpSheet("", """"bg_opacity": 100,""")
        assertEquals("Android draws caps in the opaque background color", fill(opaque.shell), opaque.scroller.solidColor)
        assertEquals("no fade when the cards fit", 0, opaque.scroller.verticalFadingEdgeLength)
        assertEquals("the old format always fades", 40, popUpSheet("", old = true).scroller.verticalFadingEdgeLength)
        assertEquals("rounded corners behind the scroller", 0, popUpSheet("", """"bg_opacity": 100, "show_header": false,""").scroller.solidColor)
        assertEquals("theme border", 0, popUpSheet("", """"bg_opacity": 100,""", theme("bubble-border" to "2px solid red")).scroller.solidColor)
        assertEquals(0.7f, layered.scroller.alpha, 0f)
        assertEquals(0xFF223344.toInt(), fill(layered.closeButton))
        assertEquals(GradientDrawable.OVAL, (layered.closeButton.background as GradientDrawable).shape)
        assertEquals(0.6f, layered.closeButton.alpha, 0f)
        assertEquals(GREEN, layered.closeIcon.tintColor)
        assertEquals(0.5f, layered.closeIcon.alpha, 0f)
        assertEquals(0xFF010203.toInt(), (layered.scrim.background as ColorDrawable).color)
        assertFalse("Pop-up scrim does not trigger full-screen alpha saveLayer during fade", layered.scrim.hasOverlappingRendering())
        assertFalse("Borderless separate pop-up background skips alpha saveLayer", layered.popUpBackground.hasOverlappingRendering())
        val borderedBg = popUpSheet(".bubble-pop-up-background { background: #00f; border: 4px solid #fff; opacity: 0.5 }")
        assertTrue("Bordered translucent pop-up background keeps group alpha", borderedBg.popUpBackground.hasOverlappingRendering())
        assertEquals("confined .bubble-backdrop is (0,2,0) after .bubble-backdrop.is-visible -> wins without !important", 0.4f, layered.scrim.alpha, 0f)

        // 2. --bubble-pop-up-background-color is inline on .bubble-pop-up (create.js:356):
        //    :host loses, .bubble-pop-up without !important loses, .bubble-pop-up !important wins, .bubble-pop-up-background wins without !important.
        val defaultBg = fill(popUpSheet("").popUpBackground)
        assertEquals(":host loses to inline", defaultBg, fill(popUpSheet(":host { --bubble-pop-up-background-color: #00f }").popUpBackground))
        assertEquals(".bubble-pop-up without !important loses", defaultBg, fill(popUpSheet(".bubble-pop-up { --bubble-pop-up-background-color: #00f }").popUpBackground))
        assertEquals(".bubble-pop-up with !important wins", BLUE, fill(popUpSheet(".bubble-pop-up { --bubble-pop-up-background-color: #00f !important }").popUpBackground))
        assertEquals(".bubble-pop-up-background wins without !important", BLUE, fill(popUpSheet(".bubble-pop-up-background { --bubble-pop-up-background-color: #00f }").popUpBackground))
        // --bubble-pop-up-main-background-color is not inline and wins from :host or .bubble-pop-up without !important, and reaches close button.
        val mainVar = popUpSheet(":host { --bubble-pop-up-main-background-color: #00f }")
        assertEquals(BLUE, fill(mainVar.popUpBackground))
        assertEquals(BLUE, fill(mainVar.closeButton))

        // 3. Backdrop shadow root: :host reaches .bubble-backdrop, .bubble-pop-up does not.
        assertEquals(BLUE, (popUpSheet(":host { --bubble-backdrop-background-color: #00f }").scrim.background as ColorDrawable).color)
        assertEquals(RED, (popUpSheet(".bubble-backdrop { --bubble-backdrop-background-color: #f00 }").scrim.background as ColorDrawable).color)

        // 4. confineCssToPopupChrome boosts header selectors to (0,2,0): large border-radius & icon opacity win WITHOUT !important; inline icon color still needs !important.
        val header = popUpSheet(".bubble-container { border-radius: 6px } .bubble-icon { opacity: 0.3; color: #00f }", """"card_layout": "large",""").header!!
        assertEquals(6f, (header.container().background as GradientDrawable).cornerRadius, 0f)
        assertEquals(0.3f, header.first<MdiIconView>().alpha, 0f)
        assertFalse("inline icon color still needs !important", header.first<MdiIconView>().tintColor == BLUE)
        val headerImp = popUpSheet(".bubble-icon { color: #00f !important }").header!!
        assertEquals(BLUE, headerImp.first<MdiIconView>().tintColor)

        // 5. --bubble-pop-up-gap adjusts standalone top padding (max(18, 18 + gap - 8)) and container gap adjusts standalone bottom padding (84 + gap).
        val wideGap = popUpSheet(".bubble-pop-up-container { --bubble-pop-up-gap: 24px }")
        assertEquals(34, wideGap.scroller.getChildAt(0).paddingTop)
        assertEquals(108, wideGap.scroller.getChildAt(0).paddingBottom)
        val smallGap = popUpSheet(".bubble-pop-up-container { --bubble-pop-up-gap: 4px }")
        assertEquals(18, smallGap.scroller.getChildAt(0).paddingTop)
        assertEquals(88, smallGap.scroller.getChildAt(0).paddingBottom)
        val explicitGap = popUpSheet(".bubble-pop-up-container { gap: 60px }")
        assertEquals("gap alone leaves paddingTop at default 24", 24, explicitGap.scroller.getChildAt(0).paddingTop)
        assertEquals("gap adds to ::after spacer (84 + 60)", 144, explicitGap.scroller.getChildAt(0).paddingBottom)

        // 6. Fallback (Condition 1): unsupported property/selector OR unreadable var opens in HA's frontend; hidden parts don't.
        val glow = theme("my-glow" to gradient)
        fun reason(css: String, more: String = "", t: ResolvedTheme = glow): String? {
            val raw = JSONObject("""{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#p", "name": "Room", $more "styles": ${JSONObject.quote(css)}}""")
            val card = LovelaceParser.parseCard(raw)
            val popUp = BubblePopUp(card, "#p", emptyList(), old = false)
            return card.unsupportedOptions.firstOrNull() ?: dev.glassworks.engine.vitro.ui.bubblePopUpReason(t, popUp)
        }
        assertNotNull("unsupported property goes to web", reason(".bubble-pop-up { backdrop-filter: blur(8px) }", t = theme()))
        assertNotNull("gradient in bg goes to web", reason(".bubble-pop-up-background { background: var(--my-glow) }"))
        assertNotNull("gradient in backdrop goes to web", reason(".bubble-backdrop { background: var(--my-glow) }"))
        assertNull("hidden backdrop ignored", reason(".bubble-backdrop { background: var(--my-glow) }", """"hide_backdrop": true,"""))
        assertNull("hidden close button ignored", reason(".bubble-close-button { background: var(--my-glow) }", """"show_close_button": false,"""))
        assertNull("plain color stays native", reason(".bubble-pop-up-background { background: var(--my-glow) }", t = theme("my-glow" to "#123456")))
        val shaded = theme("bubble-pop-up-main-background-color" to gradient)
        val close = ".bubble-close-button { background: #123456 }"
        val headerCss = ".bubble-container { background: #0f0 }"
        assertNotNull("the header still needs the gradient", reason(close, t = shaded))
        assertNotNull("the close button still needs the gradient", reason(headerCss, t = shaded))
        assertNull(reason("$headerCss $close", t = shaded))
        assertNull(reason(close, """"show_header":false,""", shaded))
        assertNull(reason(headerCss, """"show_close_button":false,""", shaded))
    }

    @Test @Config(qualifiers = "mdpi") fun popUpAndSubButtonStylesScaleAtMdpi() = assertScaledGeometry(1f, rtl = false)

    @Test @Config(qualifiers = "tvdpi") fun popUpAndSubButtonStylesScaleAtTvdpi() = assertScaledGeometry(activity.resources.displayMetrics.density, rtl = false)

    @Test @Config(qualifiers = "hdpi") fun popUpAndSubButtonStylesScaleAtHdpi() = assertScaledGeometry(1.5f, rtl = false)

    @Test @Config(qualifiers = "xhdpi") fun popUpAndSubButtonStylesScaleAtXhdpi() = assertScaledGeometry(2f, rtl = false)

    @Test @Config(qualifiers = "420dpi") fun popUpAndSubButtonStylesScaleAt420dpi() = assertScaledGeometry(2.625f, rtl = false)

    @Test @Config(qualifiers = "ldrtl-xhdpi") fun popUpAndSubButtonStylesHoldInRtl() = assertScaledGeometry(2f, rtl = true)

    // The slider takes its fill direction from the HA language when the card is built.
    @Test fun scriptColorsComeFromBodyEvenWhenTheViewOrCardHasATheme() {
        val page = theme("bubble-light-color" to "#00ff00")
        val local = context(theme("bubble-light-color" to "#0000ff", "bubble-main-background-color" to "#ff0000"))
        val scoped = VitroCardContext(local.session, local.scope.copy(build = local.scope.build.copy(pageTheme = { page })))
        val colors = BubbleColors(scoped)
        assertEquals(Color.RED, colors.mainBackground())
        val body = BubbleColors(context(page)).buttonBackground("switch", lamp, JSONObject())
        assertEquals(body, colors.buttonBackground("switch", lamp, JSONObject()))
    }

    @Test fun inlinePopupSurfaceReachesAnInnerCardWithoutShellStyles() {
        val inner = """{"type":"custom:bubble-card","card_type":"button","entity":"switch.fan","name":"Check","styles":".bubble-container { background: var(--bubble-pop-up-background-color, #ff0000) }"}"""
        val popUp = """{"type":"custom:bubble-card","card_type":"pop-up","hash":"#surface","name":"Colors","bg_color":"#006400","bg_opacity":50,"cards":[$inner]}"""
        val host = host(themes("bubble-pop-up-background-color" to "#0000ff"), popUp)
        host.popUps.follow(host.dashboard!!.views[0], "https://ha.example/lovelace/0#surface")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        val sheet = host.popUps.sheet!!
        sheet.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        sheet.layout(0, 0, 800, 600)
        val card = all(sheet.scroller).filterIsInstance<BubbleCardView>().single()
        assertEquals(Color.argb(128, 0, 102, 0), fill(card.container()))
    }

    private fun assertSliderCorners(dp: Float) {
        store.putLocal(EntityState("input_number.dim", "60", mapOf("min" to 0, "max" to 100)))
        for (rtl in listOf(false, true)) for ((radius, slider) in listOf(6 to 28, 22 to 6, 6 to 6)) {
            val defaults = theme("bubble-button-border-radius" to "${slider}px")
            for (kind in listOf("plain", "styled", "hue", "saturation", "white_temp")) {
                val opts = if (kind == "plain" || kind == "styled") """"entity":"input_number.dim",""" else """"entity":"light.lamp","light_slider_type":"$kind","""
                val range = if (kind == "styled") ".bubble-range-fill { border-radius: 5px }" else ""
                val json = card(".bubble-container { border-radius: ${radius}px !important } $range", """"button_type":"slider",$opts""")
                val track = sliderTrack(json, (300 * dp).roundToInt(), rtl, defaults)
                val bitmap = Bitmap.createBitmap(track.width, track.height, Bitmap.Config.ARGB_8888)
                track.draw(Canvas(bitmap))
                val edge = (4 * dp).toInt()
                val x = if (rtl) bitmap.width - 1 - edge else edge
                val label = "kind=$kind radius=$radius slider=$slider rtl=$rtl dp=$dp"
                assertTrue(label, Color.alpha(bitmap.getPixel(x, track.height / 2)) > 0)
                assertEquals(label, radius == 6 && slider == 6, Color.alpha(bitmap.getPixel(x, edge)) > 0)
            }
        }
    }

    private fun sliderTrack(json: String, width: Int, rtl: Boolean, t: ResolvedTheme = theme()): View {
        val previous = HaLocale.current
        return try {
            HaLocale.set(previous.copy(language = if (rtl) "he" else "en"), notify = false)
            build(json, t, width).first<BubbleSliderFrame>().track
        } finally {
            HaLocale.set(previous, notify = false)
        }
    }

    private fun assertLayerAndButtonSizes(dp: Float) {
        val css = """
            .bubble-button-background { border: 4px solid red; border-radius: 10px }
            .bubble-icon-container { --mdc-icon-size: 30px }
            .bubble-sub-button { width: 46px; height: 42px }
            .bubble-sub-button-icon { --mdc-icon-size: inherit }
        """.trimIndent()
        val view = build(
            card(css, """"entity": "switch.fan", "sub_button": [{"entity": "switch.fan", "icon": "mdi:fan"}],"""),
            width = (324 * dp).roundToInt(),
        )
        val sub = view.subLayer!!.views.values.single()
        val layer = view.buttonTarget!!
        val edge = floor(4 * dp).toInt()
        assertEquals(view.width + 2 * edge, layer.width)
        assertEquals(-edge, layer.top)
        assertEquals(view.height + 2 * edge, layer.height)
        assertEquals((30 * dp).roundToInt(), view.first<MdiIconView>().width)
        assertEquals(46 * dp, sub.width.toFloat(), 1f)
        assertEquals(42 * dp, sub.height.toFloat(), 1f)
        assertEquals(24 * dp, all(sub).filterIsInstance<MdiIconView>().single().width.toFloat(), 1f)
    }

    @Test fun theMainIconInheritsContainerColorWhenBubbleSetsInherit() {
        store.putLocal(fan.copy(state = "off"))
        val css = ".bubble-container { color: #f00 }"
        for (more in listOf(""""entity":"switch.fan",""", """"button_type":"name","icon":"mdi:desk",""")) {
            assertEquals(more, RED, build(card(css, more)).first<MdiIconView>().tintColor)
        }
    }

    private fun assertScaledGeometry(dp: Float, rtl: Boolean) {
        store.putLocal(fan.copy(state = "off"))
        val off = build(card(".bubble-container { color: #f00 }", """"entity":"switch.fan","""), width = (324 * dp).roundToInt())
        assertEquals(RED, off.first<MdiIconView>().tintColor)
        store.putLocal(fan)
        val slider = build(card(".bubble-sub-button-icon { color: #f00; --mdc-icon-size: 18px }",
            """"entity":"switch.fan","sub_button":[{"entity":"light.lamp","sub_button_type":"slider","always_visible":true,"show_button_info":true,"icon":"mdi:fan"}],"""), width = (324 * dp).roundToInt())
        val glyph = all(slider.subLayer!!).filterIsInstance<MdiIconView>().single { it.icon == "mdi:fan" }
        assertEquals(RED, glyph.tintColor)
        assertEquals((18 * dp).roundToInt(), glyph.measuredWidth)

        // A main group has a min-content width (four times 80px plus gaps). A bottom
        // group in rows has a definite width, so flex-shrink applies there.
        val buttons = List(4) { """{"icon":"mdi:desk"}""" }.joinToString()
        fun widths(buttonsConfig: String): List<Int> {
            val card = build(card(".bubble-sub-button { width: 80px }",
                """"entity":"switch.fan","sub_button":$buttonsConfig,"""), width = (324 * dp).roundToInt())
            return card.subLayer!!.views.values.map { it.width }
        }
        for (width in widths("[$buttons]")) assertEquals(80 * dp, width.toFloat(), 1f)
        for (width in widths("""{"bottom_layout":"rows","bottom":[{"group":[$buttons]}]}""")) {
            assertEquals((324 - 16 - 3 * 8) * dp / 4, width.toFloat(), 1f)
        }
        assertLayerAndButtonSizes(dp)
        if (!rtl) assertSliderCorners(dp)
        val raw = JSONObject("""{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#p", "name": "Room", "entity": "switch.fan", "sub_button": [{"entity": "switch.fan", "name": "A", "show_name": true}], "styles": ".bubble-pop-up { border: 2px solid #0f0 } .bubble-pop-up-background { border-radius: 12px } .bubble-sub-button-1 { background: #00f; border: 2px solid #fff }"}""")
        val popUp = BubblePopUp(LovelaceParser.parseCard(raw), "#p", emptyList(), old = false)
        val sheet = BubblePopUpSheet(context(theme()), popUp, View(activity), onClose = {}, onClosed = {})
        if (rtl) sheet.layoutDirection = View.LAYOUT_DIRECTION_RTL
        ShadowLooper.idleMainLooper()
        val w = (800 * dp).toInt(); val h = (600 * dp).toInt()
        sheet.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        sheet.layout(0, 0, w, h)
        assertEquals(floor(2 * dp).toInt(), sheet.shell.paddingLeft)
        assertEquals(12f * dp, (sheet.popUpBackground.background as GradientDrawable).cornerRadius, 0.01f)
        val sub = sheet.header!!.subLayer!!.views.values.single()
        assertEquals(BLUE, fill(sub))
        assertTrue(sub.background is LayerDrawable)
        assertTrue(sub.measuredWidth > 0 && sub.measuredHeight > 0)

        // Slider fill with border-radius scales cleanly and clips start corner at every density.
        store.putLocal(EntityState("input_number.dim", "60", mapOf("friendly_name" to "Dim", "min" to 0, "max" to 100)))
        val track = sliderTrack(
            card(".bubble-range-fill { background: #0000ff !important; opacity: 1 !important; border-radius: 6px }", """"entity": "input_number.dim", "button_type": "slider","""),
            width = (300 * dp).roundToInt(), rtl = rtl,
        )
        val sBmp = Bitmap.createBitmap(track.width, track.height, Bitmap.Config.ARGB_8888)
        track.draw(Canvas(sBmp))
        val startX = if (rtl) track.width - 2 else 1
        assertEquals("start corner clipped at dp=$dp rtl=$rtl", 0, Color.alpha(sBmp.getPixel(startX, 1)))
        val insideX = if (rtl) (track.width * 0.7f).toInt() else (track.width * 0.3f).toInt()
        assertEquals("fill painted at dp=$dp rtl=$rtl", BLUE, sBmp.getPixel(insideX, track.height / 2))

        // Wide 50% oval avatar sub-button scales border inset and clips oval at every density.
        store.putLocal(EntityState("person.scaled", "home", mapOf("friendly_name" to "Scaled", "entity_picture" to AVATAR_PNG)))
        val avatarCard = build(
            card(".bubble-sub-button { border: 2px solid #00ff00; border-radius: 50% }", """"entity": "switch.fan", "sub_button": [{"entity": "person.scaled", "width": 80}],"""),
            width = (300 * dp).roundToInt(),
        )
        val avatarSub = avatarCard.subLayer!!.views.values.single()
        val avatarPic = all(avatarSub).filterIsInstance<ImageView>().single()
        val until = System.nanoTime() + 5_000_000_000L
        while (avatarPic.visibility != View.VISIBLE && System.nanoTime() < until) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(5)
        }
        avatarCard.measure(View.MeasureSpec.makeMeasureSpec((300 * dp).roundToInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        avatarCard.layout(0, 0, avatarCard.measuredWidth, avatarCard.measuredHeight)
        val borderPx = floor(2 * dp).toInt()
        assertEquals(avatarSub.width - 2 * borderPx, avatarPic.width)
        assertEquals(avatarSub.height - 2 * borderPx, avatarPic.height)
        val aBmp = Bitmap.createBitmap(avatarPic.width, avatarPic.height, Bitmap.Config.ARGB_8888)
        avatarPic.draw(Canvas(aBmp))
        assertEquals("oval center at dp=$dp", AVATAR_PIXEL, aBmp.getPixel(avatarPic.width / 2, avatarPic.height / 2))
        assertEquals("oval corner clipped at dp=$dp", 0, Color.alpha(aBmp.getPixel(1, 1)))
    }

    @Test fun popUpVarsDoNotLeakIntoPageLevelBubbleScriptColors() {
        store.putLocal(
            EntityState(
                "light.rgb_lamp", "on",
                mapOf("friendly_name" to "RGB Lamp", "brightness" to 220, "color_mode" to "rgb", "rgb_color" to listOf(0, 200, 255)),
            ),
        )
        val switchWithSub = """{"type": "custom:bubble-card", "card_type": "button", "entity": "switch.fan", "name": "Fan", "sub_button": [{"entity": "switch.fan", "show_background": true, "state_background": true}]}"""
        val litLight = """{"type": "custom:bubble-card", "card_type": "button", "entity": "light.rgb_lamp", "name": "RGB Lamp"}"""
        val popUp = """{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#colors", "name": "Colors", "styles": ".bubble-pop-up { --bubble-accent-color: #ff0000; --bubble-light-color: #ff0000 }", "cards": [$switchWithSub, $litLight]}"""
        val host = host(themes(emptyMap()), popUp)
        host.popUps.follow(host.dashboard!!.views[0], "https://ha.example/lovelace/0#colors")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        val sheet = host.popUps.sheet!!
        sheet.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        sheet.layout(0, 0, 800, 600)
        val inner = all(sheet.scroller).filterIsInstance<BubbleCardView>()
        assertEquals(2, inner.size)
        // Switch card background inherits pop-up --bubble-accent-color (red), while its same-entity sub-button steps from <body> accent (blue, not red).
        val switchCard = inner[0]
        val switchOnLayer = (switchCard.container() as ViewGroup).getChildAt(0)
        val switchBg = (switchOnLayer.background as? ColorDrawable)?.color ?: fill(switchOnLayer)
        assertEquals("switch card takes pop-up red accent", Color.RED, Color.rgb(Color.red(switchBg), Color.green(switchBg), Color.blue(switchBg)))
        val subBg = fill(switchCard.subLayer!!.views.values.single())
        assertEquals("same-entity sub-button takes the page accent with Bubble's contrast adjustment", 0xff51bfff.toInt(), subBg)
        // Lit RGB light card background computes surface from <body> (its cyan RGB, not pop-up --bubble-light-color red), while icon CSS inherits red.
        val lightCard = inner[1]
        val lightOnLayer = (lightCard.container() as ViewGroup).getChildAt(0)
        val lightBg = (lightOnLayer.background as? ColorDrawable)?.color ?: fill(lightOnLayer)
        assertTrue("lit light background keeps its RGB cyan (got #${Integer.toHexString(lightBg)})", Color.blue(lightBg) > 150 && Color.red(lightBg) < 40)
        assertEquals("lit light icon still inherits pop-up --bubble-light-color via CSS", RED, lightCard.first<MdiIconView>().tintColor)
    }

    @Test fun popUpHeaderBackgroundMatchesBrowserRuleOrder() {
        val innerOff = """{"type": "custom:bubble-card", "card_type": "button", "entity": "switch.off_fan", "name": "Inner"}"""
        store.putLocal(EntityState("switch.off_fan", "off", mapOf("friendly_name" to "Off Fan")))
        fun open(styles: String): Triple<Int, Int, Int> {
            val styleField = if (styles.isEmpty()) "" else """"styles": ${JSONObject.quote(styles)},"""
            val popUp = """{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#hdr", "name": "Hdr", $styleField "cards": [$innerOff]}"""
            val host = host(themes("bubble-main-background-color" to "#ff00ff"), popUp)
            val view = host.dashboard!!.views[0]
            host.popUps.follow(view, "https://ha.example/lovelace/0#hdr")
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
            val sheet = host.popUps.sheet!!
            val headerBg = fill(sheet.header!!.container())
            val innerBg = fill(all(sheet.scroller).filterIsInstance<BubbleCardView>().single().container())
            return Triple(host.viewTheme(view).secondaryBackgroundColor, headerBg, innerBg)
        }
        // 1. Theme bubble-main-background-color reaches inner button, not pop-up header (pop-up/styles.css:856 wins in DOM order).
        open("").let { (secondary, headerBg, innerBg) -> assertEquals(secondary to 0xFFFF00FF.toInt(), headerBg to innerBg) }
        // 2. :host --bubble-button-main-background-color reaches inner button, not pop-up header.
        open(":host { --bubble-button-main-background-color: #00ff00 }").let { (secondary, headerBg, innerBg) ->
            assertEquals(secondary to GREEN, headerBg to innerBg)
        }
        // 3. .bubble-pop-up --bubble-pop-up-main-background-color wins for pop-up header while inner button keeps --bubble-button-main-background-color.
        open(":host { --bubble-button-main-background-color: #00ff00 } .bubble-pop-up { --bubble-pop-up-main-background-color: #ffff00 }").let { (_, headerBg, innerBg) ->
            assertEquals(0xFFFFFF00.toInt() to GREEN, headerBg to innerBg)
        }
    }

    @Test fun sliderRangeFillWithBorderRadiusClipsStartCornersToCardRadius() {
        store.putLocal(EntityState("input_number.dim", "60", mapOf("friendly_name" to "Dim", "min" to 0, "max" to 100)))
        val sliderJson = card(".bubble-range-fill { background: #0000ff !important; opacity: 1 !important; border-radius: 6px }", """"entity": "input_number.dim", "button_type": "slider",""")
        // LTR (Fill.LEFT): start corners at left are rounded to card radius (25px), end corners at x=180 are rounded to 6px.
        val track = sliderTrack(sliderJson, width = 300, rtl = false)
        val bmp = Bitmap.createBitmap(track.width, track.height, Bitmap.Config.ARGB_8888)
        track.draw(Canvas(bmp))
        assertEquals("top-left card corner clipped in software draw", 0, Color.alpha(bmp.getPixel(1, 1)))
        assertEquals("bottom-left card corner clipped in software draw", 0, Color.alpha(bmp.getPixel(1, track.height - 2)))
        assertEquals("fill interior is blue", BLUE, bmp.getPixel(90, track.height / 2))
        val fillEnd = (track.width * 0.6f).toInt()
        assertEquals("fill end top corner rounded to 6px", 0, Color.alpha(bmp.getPixel(fillEnd - 1, 1)))
        assertEquals("fill end middle is blue", BLUE, bmp.getPixel(fillEnd - 1, track.height / 2))
        assertEquals("past fill end is transparent", 0, Color.alpha(bmp.getPixel(fillEnd + 2, track.height / 2)))
        // RTL (Fill.RIGHT): start corners at right are rounded to card radius, end corners at left edge of fill are rounded to 6px.
        val rtl = sliderTrack(sliderJson, width = 300, rtl = true)
        val rtlBmp = Bitmap.createBitmap(rtl.width, rtl.height, Bitmap.Config.ARGB_8888)
        rtl.draw(Canvas(rtlBmp))
        // Mirror pixel indices around the center of the track, including the last filled pixel.
        fun mirroredX(x: Int) = rtl.width - 1 - x
        assertEquals("RTL top-right card corner clipped", 0, Color.alpha(rtlBmp.getPixel(mirroredX(1), 1)))
        assertEquals("RTL fill interior is blue", BLUE, rtlBmp.getPixel(mirroredX(90), rtl.height / 2))
        val rtlEnd = mirroredX(fillEnd - 1)
        assertEquals("RTL fill end top corner rounded to 6px", 0, Color.alpha(rtlBmp.getPixel(rtlEnd, 1)))
        assertEquals("RTL fill end middle is blue", BLUE, rtlBmp.getPixel(rtlEnd, rtl.height / 2))
        assertEquals("past RTL fill end is transparent", 0, Color.alpha(rtlBmp.getPixel(mirroredX(fillEnd + 2), rtl.height / 2)))
    }

    private fun awaitSub(css: String, subExtra: String = ""): Pair<BubbleSubButtonView, ImageView> {
        store.putLocal(EntityState("person.solid", "home", mapOf("friendly_name" to "Solid", "entity_picture" to AVATAR_PNG)))
        val v = build(card(css, """"entity": "switch.fan", "sub_button": [{"entity": "person.solid"$subExtra}],"""), width = 300)
        val sub = v.subLayer!!.views.values.single()
        val pic = all(sub).filterIsInstance<ImageView>().single()
        val until = System.nanoTime() + 5_000_000_000L
        while (pic.visibility != View.VISIBLE && System.nanoTime() < until) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(5)
        }
        v.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        return sub to pic
    }


    @Test @Config(qualifiers = "xhdpi")
    fun fullPictureInheritsTwelvePixelRadiusInsideTenPixelBorder() {
        // The border grammar accepts widths below 10 CSS px. At 2x these are 10 and 12 device pixels.
        val (sub, pic) = awaitSub(".bubble-sub-button { border: 5px solid #00ff00; border-radius: 6px }")
        assertEquals(10, pic.left)
        assertEquals(sub.width - 20, pic.width)
        val bitmap = Bitmap.createBitmap(pic.width, pic.height, Bitmap.Config.ARGB_8888)
        pic.draw(Canvas(bitmap))
        // A 2px radius (subtracting the border) paints (2,2). The inherited radius leaves it clear.
        assertEquals(0, Color.alpha(bitmap.getPixel(2, 2)))
        assertEquals(AVATAR_PIXEL, bitmap.getPixel(12, 2))
    }

    @Test fun fullPictureSubButtonInheritsBorderRadiusAndClipsNonSquareOval() {
        // 1. Thick border (9px, max native <10px) + 11px radius on 36px button -> 18x18 inner picture inherits 11px radius (clamped to 9px circle, NOT 2px!).
        val (_, thickPic) = awaitSub(".bubble-sub-button { border: 9px solid #00ff00; border-radius: 11px }")
        assertEquals(18, thickPic.width)
        assertEquals(18, thickPic.height)
        val thickBmp = Bitmap.createBitmap(thickPic.width, thickPic.height, Bitmap.Config.ARGB_8888)
        thickPic.draw(Canvas(thickBmp))
        assertEquals("center of 18x18 picture is the source pixel", AVATAR_PIXEL, thickBmp.getPixel(9, 9))
        assertEquals("corner (1, 1) outside 9px inherited circle is transparent", 0, Color.alpha(thickBmp.getPixel(1, 1)))
        assertEquals("corner (16, 16) outside 9px inherited circle is transparent", 0, Color.alpha(thickBmp.getPixel(16, 16)))

        // 2. Non-square wide (80x36) 50% oval sub-button with border clips image via BitmapShader without relying on pre-API-33 oval outline clip.
        val (_, wideBorderPic) = awaitSub(".bubble-sub-button { border: 2px solid #00ff00; border-radius: 50% }", """, "width": 80""")
        assertEquals(76, wideBorderPic.width)
        assertEquals(32, wideBorderPic.height)
        val wideBmp = Bitmap.createBitmap(wideBorderPic.width, wideBorderPic.height, Bitmap.Config.ARGB_8888)
        wideBorderPic.draw(Canvas(wideBmp))
        assertEquals("center of wide oval picture is the source pixel", AVATAR_PIXEL, wideBmp.getPixel(38, 16))
        assertEquals("top-left corner outside wide oval is transparent", 0, Color.alpha(wideBmp.getPixel(2, 2)))
        assertEquals("bottom-right corner outside wide oval is transparent", 0, Color.alpha(wideBmp.getPixel(73, 29)))

        // 3. Non-square wide (80x36) 50% oval sub-button WITHOUT border also clips via BitmapShader.
        val (_, widePlainPic) = awaitSub(".bubble-sub-button { border-radius: 50% }", """, "width": 80""")
        assertEquals(80, widePlainPic.width)
        assertEquals(36, widePlainPic.height)
        val plainBmp = Bitmap.createBitmap(widePlainPic.width, widePlainPic.height, Bitmap.Config.ARGB_8888)
        widePlainPic.draw(Canvas(plainBmp))
        assertEquals("center of unbordered wide oval is the source pixel", AVATAR_PIXEL, plainBmp.getPixel(40, 18))
        assertEquals("corner outside unbordered wide oval is transparent", 0, Color.alpha(plainBmp.getPixel(2, 2)))
    }

    @Test fun popUpVarsReachInnerCardsStacksWebCardsAndThemedBubbles() {
        val innerButton = """{"type": "custom:bubble-card", "card_type": "button", "entity": "switch.fan", "name": "Fan"}"""
        val stack = """{"type": "vertical-stack", "cards": [{"type": "markdown", "content": "One"}, {"type": "markdown", "content": "Two"}]}"""
        val hstack = """{"type": "horizontal-stack", "cards": [{"type": "markdown", "content": "A"}, {"type": "markdown", "content": "B"}]}"""
        val webCard = """{"type": "custom:acme-card", "entity": "switch.fan"}"""
        val popUp = """{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#kitchen", "name": "Kitchen", "styles": ".bubble-pop-up { --bubble-accent-color: #ff0000; --bubble-main-background-color: #222222; --bubble-pop-up-gap: 24px }", "cards": [$innerButton, $stack, $hstack, $webCard]}"""
        val host = host(themes(emptyMap()), popUp)
        host.popUps.follow(host.dashboard!!.views[0], "https://ha.example/lovelace/0#kitchen")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        val sheet = host.popUps.sheet!!
        sheet.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        sheet.layout(0, 0, 800, 600)
        // Inner Bubble button receives --bubble-main-background-color and --bubble-accent-color, while the pop-up header reads --bubble-pop-up-main-background-color (styles.css:856).
        assertEquals("pop-up header ignores --bubble-main-background-color", host.viewTheme(host.dashboard!!.views[0]).secondaryBackgroundColor, fill(sheet.header!!.container()))
        val innerBubble = all(sheet.scroller).filterIsInstance<BubbleCardView>().single()
        assertEquals(0xFF222222.toInt(), fill(innerBubble.container()))
        val onBgLayer = (innerBubble.container() as ViewGroup).getChildAt(0)
        val onBg = (onBgLayer.background as? ColorDrawable)?.color ?: fill(onBgLayer)
        assertEquals(Color.RED, Color.rgb(Color.red(onBg), Color.green(onBg), Color.blue(onBg)))
        // Nested vertical-stack and horizontal-stack receive derived --vertical-stack-card-gap / --horizontal-stack-card-gap (24px).
        val vStack = all(sheet.scroller).filterIsInstance<LinearLayout>().single { it.javaClass.simpleName == "ExactStackColumn" }
        val hStack = all(sheet.scroller).filterIsInstance<LinearLayout>().single { it.javaClass.simpleName == "HorizontalStackRow" }
        assertEquals("vertical stack inherits --bubble-pop-up-gap", 24, vStack.getChildAt(1).top - vStack.getChildAt(0).bottom)
        assertEquals("horizontal stack inherits --bubble-pop-up-gap", 24, hStack.getChildAt(1).left - hStack.getChildAt(0).right)
        // Inner web card receives inherited pop-up vars in its context.
        val island = all(sheet.scroller).filterIsInstance<WebIslandCardView>().single()
        val inheritedField = WebIslandCardView::class.java.getDeclaredField("inheritedVars").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val inherited = inheritedField.get(island) as Map<String, String>
        assertEquals("#ff0000", inherited["bubble-accent-color"])
        assertEquals("#222222", inherited["bubble-main-background-color"])
        assertEquals("24px", inherited["bubble-pop-up-gap"])
        assertEquals("24px", inherited["vertical-stack-card-gap"])
        assertEquals("24px", inherited["horizontal-stack-card-gap"])
        assertEquals("24px", inherited["stack-card-gap"])

        // ThemedBubbles counts an inner Bubble card made unreadable through a pop-up's own variable.
        val innerStyled = card(".bubble-name { color: var(--bubble-accent-color) }", """"entity": "switch.fan",""")
        val noHeaderPopUp = """{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#p", "show_header": false, "styles": ".bubble-pop-up { --bubble-accent-color: var(--my-glow) }", "cards": [$innerStyled]}"""
        val gradHost = host(themes("my-glow" to gradient), noHeaderPopUp)
        val gradView = gradHost.dashboard!!.views[0]
        assertNull("with Bubble script, inner card becomes a web island", gradHost.popUps.reason(gradView, gradView.popUps.getValue("#p")))
        gradHost.popUps.follow(gradView, "https://ha.example/lovelace/0#p")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        assertEquals("built as web island inside pop-up", 1, all(gradHost.popUps.sheet!!.scroller).filterIsInstance<WebIslandCardView>().size)
        gradHost.resourcesList = emptyList()
        assertNotNull("without Bubble script, ThemedBubbles routes pop-up to HA frontend", gradHost.popUps.reason(gradView, gradView.popUps.getValue("#p")))
        val plainHost = host(themes("my-glow" to "#123456"), noHeaderPopUp)
        plainHost.resourcesList = emptyList()
        val plainView = plainHost.dashboard!!.views[0]
        assertNull("plain color stays native even without script", plainHost.popUps.reason(plainView, plainView.popUps.getValue("#p")))
    }

    @Test fun onlyRadiusVariablesDeclaredOnThePopUpBackgroundSeparateItsCorners() {
        fun sheet(css: String): BubblePopUpSheet {
            val raw = JSONObject(card(css, """"hash":"#p","name":"Room",""", "pop-up"))
            return BubblePopUpSheet(context(theme()), BubblePopUp(LovelaceParser.parseCard(raw), "#p", emptyList(), old = false),
                View(activity), onClose = {}, onClosed = {})
        }
        for (variable in listOf("--bubble-pop-up-border-radius", "--bubble-border-radius")) {
            val inherited = sheet(".bubble-pop-up { $variable: 28px }")
            assertSame(inherited.shell, inherited.popUpBackground)
            val local = sheet(".bubble-pop-up-background { $variable: 28px }")
            assertFalse("$variable must not clip the header or close button", local.shell.clipToOutline)
            assertTrue(local.shell !== local.popUpBackground)
            assertEquals(28f, (local.popUpBackground.background as GradientDrawable).cornerRadii!![0], 0f)
        }
    }

    @Test fun shellAliasSeesTheInlineBackgroundBeforeTheHostAndBeforeItsFallback() {
        for (host in listOf("", ":host { --bubble-pop-up-background-color: #00f }")) {
            fun alias(extra: String) = look("""
                $host
                .bubble-pop-up { --bubble-pop-up-main-background-color: var(--bubble-pop-up-background-color, #0f0); $extra }
                .bubble-close-button { background: var(--bubble-pop-up-main-background-color) }
            """.trimIndent())
            assertTrue("dynamic inline color, $host", alias("").unreadable)
            assertTrue(alias("--bubble-pop-up-background-color: #00f").unreadable)
            val fixed = alias("--bubble-pop-up-background-color: #f00 !important")
            assertFalse(fixed.unreadable)
            assertEquals(RED, fixed.background(BubbleStyles.CLOSE_BUTTON))
        }
    }

    @Test fun selectorListsResolveColorsAndBordersOnEachElement() {
        val css = """
            .bubble-pop-up { --bubble-pop-up-main-background-color: #00f }
            .bubble-pop-up-background { --bubble-pop-up-main-background-color: #f00 }
            .bubble-container, .bubble-sub-button-1, .bubble-close-button, .bubble-pop-up-background {
                background: var(--bubble-pop-up-main-background-color);
                border: 2px solid var(--bubble-pop-up-main-background-color);
            }
        """.trimIndent()
        val raw = JSONObject(card(css, """"hash":"#p","name":"Room","sub_button":[{"icon":"mdi:lamp"}],""", "pop-up"))
        val button = arrayOf(BubbleStyles.SUB_BUTTON, BubbleStyles.subButton(1))
        for (style in listOf(look(css), BubbleLook.of(LovelaceParser.parseCard(raw), theme()))) {
            assertFalse(style.unreadable)
            assertEquals(RED, style.background(BubbleStyles.POP_UP_BACKGROUND))
            assertEquals(BLUE, style.background(BubbleStyles.CLOSE_BUTTON))
            assertEquals(RED, style.border(BubbleStyles.POP_UP_BACKGROUND)?.color)
            assertEquals(BLUE, style.border(BubbleStyles.CLOSE_BUTTON)?.color)
            for (part in listOf(BubbleStyles.BUTTON_CONTAINERS, button)) {
                assertEquals(BLUE, style.background(part))
                assertEquals(BLUE, style.border(part)?.color)
            }
        }
    }

    @Test fun popUpShellBorderRadiusAloneDoesNotClipSheetOrChangeCorners() {
        for (r in listOf("20px", "60px")) {
            val raw = JSONObject("""{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#p", "name": "Room", "styles": ".bubble-pop-up { border-radius: $r }"}""")
            val sheet = BubblePopUpSheet(context(theme()), BubblePopUp(LovelaceParser.parseCard(raw), "#p", emptyList(), old = false), View(activity), onClose = {}, onClosed = {})
            assertSame("no extra background layer for shell radius alone ($r)", sheet.shell, sheet.popUpBackground)
            assertArrayEquals("keeps 42px top, 0px bottom ($r)", floatArrayOf(42f, 42f, 42f, 42f, 0f, 0f, 0f, 0f), (sheet.popUpBackground.background as GradientDrawable).cornerRadii, 0f)
        }
        // With a shell border + 60px radius, shell does not clip bgLayer (which keeps 42px top, 0px bottom).
        val bordered = JSONObject("""{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#p", "name": "Room", "styles": ".bubble-pop-up { border: 2px solid #0f0; border-radius: 60px }"}""")
        val sheet = BubblePopUpSheet(context(theme()), BubblePopUp(LovelaceParser.parseCard(bordered), "#p", emptyList(), old = false), View(activity), onClose = {}, onClosed = {})
        assertFalse("shell never clips bgLayer/content in CSS", sheet.shell.clipToOutline)
        assertArrayEquals(floatArrayOf(42f, 42f, 42f, 42f, 0f, 0f, 0f, 0f), (sheet.popUpBackground.background as GradientDrawable).cornerRadii, 0f)
    }

    @Test fun fullPictureSubButtonInsetsImageInsideBorderAndReusesBackgroundDrawable() {
        store.putLocal(EntityState("person.ana", "home", mapOf("friendly_name" to "Ana", "entity_picture" to AVATAR_PNG)))
        val subJson = """"entity": "switch.fan", "sub_button": [{"entity": "person.ana"}],"""
        val v = build(card(".bubble-sub-button { border: 2px solid #f00 }", subJson))
        val sub = v.subLayer!!.views.values.single()
        val pic = all(sub).filterIsInstance<ImageView>().single()
        val until = System.nanoTime() + 5_000_000_000L
        while (pic.visibility != View.VISIBLE && System.nanoTime() < until) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(5)
        }
        v.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        assertEquals(View.VISIBLE, pic.visibility)
        assertEquals("inset inside 2px border on all sides", listOf(2, 2, sub.width - 2, sub.height - 2), listOf(pic.left, pic.top, pic.right, pic.bottom))
        val bmp = Bitmap.createBitmap(pic.width, pic.height, Bitmap.Config.ARGB_8888)
        pic.draw(Canvas(bmp))
        assertEquals("center of inset picture is the source pixel", AVATAR_PIXEL, bmp.getPixel(pic.width / 2, pic.height / 2))
        assertEquals("corner outside inherited 18px circle is transparent", 0, Color.alpha(bmp.getPixel(1, 1)))

        // State updates mutate only fill color without allocating a new LayerDrawable.
        val firstBg = sub.background
        assertTrue(firstBg is LayerDrawable)
        store.putLocal(EntityState("person.ana", "not_home", mapOf("friendly_name" to "Ana", "entity_picture" to AVATAR_PNG)))
        ShadowLooper.idleMainLooper()
        assertSame("reuses LayerDrawable across state updates", firstBg, sub.background)
    }

    @Test fun separatorWithBorderAndSubButtonsKeepsEndBorderInset() {
        val json = card(".bubble-container { border: 3px solid #f00 }", """"name": "Den", "card_layout": "normal", "sub_button": [{"entity": "switch.fan", "icon": "mdi:fan"}],""", "separator")
        val sep = build(json, width = 300)
        val outer = sep.container() as ViewGroup
        assertFalse(outer.clipToOutline)
        assertFalse(outer.clipChildren)
        assertEquals(listOf(3, 3, 3, 3), listOf(outer.paddingLeft, outer.paddingTop, outer.paddingRight, outer.paddingBottom))
        val inner = outer.getChildAt(0) as ViewGroup
        assertEquals("inner block sits inside 3px border on both sides", 300 - 6, inner.width)
        val sub = sep.subLayer!!.views.values.single()
        val subRightInOuter = inner.left + sep.subLayer!!.left + sub.right
        assertEquals("sub-button sits 8px inside the 3px end border", 300 - 3 - 8, subRightInOuter)
        val row = inner.getChildAt(0) as ViewGroup
        assertTrue("row keeps end padding for sub-button inside border", row.paddingEnd >= sub.width + 22)
    }

    @Test fun opaquePopUpFadesMatchTheMaskAtEveryDensity() {
        val metrics = activity.resources.displayMetrics
        val saved = metrics.density
        try {
            for (dp in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
                metrics.density = dp
                fun draw(extra: String): Bitmap {
                    val css = ".bubble-pop-up-background { background: #00f } .bubble-pop-up-container { background: #f00 } $extra"
                    val raw = JSONObject(card(css, """"hash":"#p","show_close_button":false,""", "pop-up"))
                    val popUp = BubblePopUp(LovelaceParser.parseCard(raw), "#p", emptyList(), old = false)
                    val sheet = BubblePopUpSheet(context(theme()), popUp, View(activity).apply { minimumHeight = 2000 }, {}, {})
                    val size = (320 * dp).roundToInt()
                    val spec = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)
                    sheet.measure(spec, spec)
                    sheet.layout(0, 0, size, size)
                    val scroll = sheet.scroller
                    scroll.scrollTo(0, (scroll.getChildAt(0).height - scroll.height) / 2)
                    val bitmap = Bitmap.createBitmap(size, scroll.height, Bitmap.Config.ARGB_8888)
                    sheet.shell.draw(Canvas(bitmap).apply { translate(0f, -scroll.top.toFloat()) })
                    return bitmap
                }
                val caps = draw("")
                val mask = draw(".bubble-pop-up { background: #000 }")
                val border = draw(".bubble-pop-up-background { border: 4px solid #0f0 }")
                assertTrue("border shows through at $dp", Color.green(border.getPixel(1, 0)) > 230)
                for (y in 0 until caps.height) {
                    val expected = minOf(1f, (y + 0.5f) / (24 * dp).roundToInt(), (caps.height - y - 0.5f) / (16 * dp).roundToInt())
                    val red = Color.red(caps.getPixel(caps.width / 2, y))
                    assertEquals("cap at $dp, row $y", 255 * expected, red.toFloat(), 3f)
                    assertEquals("mask at $dp, row $y", red.toFloat(), Color.red(mask.getPixel(mask.width / 2, y)).toFloat(), 2f)
                }
            }
        } finally {
            metrics.density = saved
        }
    }

    @Test fun popUpContainerBackgroundFadesInsideScrollerEdges() {
        val raw = JSONObject("""{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#p", "show_header": false, "styles": ".bubble-pop-up-background { background: #0000ff } .bubble-pop-up-container { background: #ff0000 }"}""")
        val sheet = BubblePopUpSheet(context(theme()), BubblePopUp(LovelaceParser.parseCard(raw), "#p", emptyList(), old = true), View(activity).apply { minimumHeight = 600 }, onClose = {}, onClosed = {})
        sheet.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY))
        sheet.layout(0, 0, 400, 500)
        val bmp = Bitmap.createBitmap(400, 500, Bitmap.Config.ARGB_8888)
        sheet.draw(Canvas(bmp))
        val scrollerTop = sheet.shell.top + sheet.scroller.top
        val topEdge = bmp.getPixel(100, scrollerTop + 2)
        val middle = bmp.getPixel(100, scrollerTop + 100)
        assertEquals("middle of scroller is container red", Color.RED, middle)
        assertTrue("top fade edge blends container red toward background blue (blue=${Color.blue(topEdge)}, red=${Color.red(topEdge)})", Color.blue(topEdge) > 150 && Color.red(topEdge) < 100)
    }

    @Test fun openStyledPopUpUpdatesOnThemeChangeReattachOldGapAndHiddenSubButtonNumbering() {
        // 1. Theme change while a styled pop-up is open rebuilds with the new theme variable.
        val styledPopUp = """{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#p", "name": "Room", "styles": ".bubble-pop-up-background { background: var(--my-bg) } .bubble-backdrop { opacity: 0.4 }", "cards": [{"type": "markdown", "content": "Hi"}]}"""
        val host = host(themes("my-bg" to "#112233"), styledPopUp)
        host.popUps.follow(host.dashboard!!.views[0], "https://ha.example/lovelace/0#p")
        ShadowLooper.idleMainLooper()
        val firstSheet = host.popUps.sheet!!
        assertEquals(0xFF112233.toInt(), fill(firstSheet.popUpBackground))
        assertEquals(0.4f, firstSheet.scrim.alpha, 0f)
        host.setThemes(themes("my-bg" to "#445566"))
        ShadowLooper.idleMainLooper()
        val rebuilt = host.popUps.sheet!!
        assertEquals("rebuilt open pop-up takes new theme color", 0xFF445566.toInt(), fill(rebuilt.popUpBackground))
        assertEquals("styled backdrop opacity preserved after theme rebuild", 0.4f, rebuilt.scrim.alpha, 0f)

        // 2. Detaching/reattaching and closing a sheet with styled backdrop opacity keeps styled alpha and closes cleanly.
        val detachMethod = View::class.java.getDeclaredMethod("onDetachedFromWindow").apply { isAccessible = true }
        detachMethod.invoke(rebuilt)
        assertEquals("undismissed detach restores styled backdrop opacity", 0.4f, rebuilt.scrim.alpha, 0f)
        assertTrue(host.popUps.close())
        ShadowLooper.idleMainLooper()
        assertNull(host.popUps.sheet)

        // 3. Old-format pop-up gap sets actual card topMargin in PopUpCards.of.
        val oldRaw = JSONObject("""{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#old", "name": "Old", "styles": ".bubble-pop-up-container { gap: 24px }"}""")
        val oldPopUp = BubblePopUp(LovelaceParser.parseCard(oldRaw), "#old", listOf(LovelaceParser.parseCard(JSONObject("""{"type": "markdown", "content": "A"}"""))), old = true)
        val oldCards = PopUpCards.of(host, oldPopUp, context(theme()))
        oldCards.makeAll()
        val stack = oldCards.view as LinearLayout
        assertEquals("old pop-up card topMargin uses container gap", 24, (stack.getChildAt(0).layoutParams as LinearLayout.LayoutParams).topMargin)

        val oldVarRaw = JSONObject("""{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#oldv", "name": "OldV", "styles": ":host { --bubble-pop-up-gap: 20px }"}""")
        val oldVarPopUp = BubblePopUp(LovelaceParser.parseCard(oldVarRaw), "#oldv", listOf(LovelaceParser.parseCard(JSONObject("""{"type": "markdown", "content": "A"}"""))), old = true)
        val oldVarCards = PopUpCards.of(host, oldVarPopUp, context(theme()))
        oldVarCards.makeAll()
        assertEquals("old pop-up card topMargin uses --bubble-pop-up-gap", 20, ((oldVarCards.view as LinearLayout).getChildAt(0).layoutParams as LinearLayout.LayoutParams).topMargin)

        // 4. Hidden sub-button (visibility condition false) before .bubble-sub-button-2 keeps index 2.
        val hiddenSub = """"entity": "switch.fan", "sub_button": [{"entity": "switch.fan", "name": "Hidden", "show_name": true, "visibility": [{"condition": "state", "entity": "switch.fan", "state": "off"}]}, {"entity": "switch.fan", "name": "Visible", "show_name": true}],"""
        val hiddenCard = build(card(".bubble-sub-button-1 { background: #f00 } .bubble-sub-button-2 { background: #00f }", hiddenSub))
        val subViews = hiddenCard.subLayer!!.views.values.toList()
        assertEquals(View.GONE, subViews[0].visibility)
        assertEquals(View.VISIBLE, subViews[1].visibility)
        assertEquals("second sub-button keeps index 2 when first is hidden", BLUE, fill(subViews[1]))
    }

    private companion object {
        const val AVATAR_PNG = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="
        const val AVATAR_PIXEL = 0x7fff0000
        const val GREEN = 0xFF00FF00.toInt()
        const val RED = 0xFFFF0000.toInt()
        const val BLUE = 0xFF0000FF.toInt()
        const val UNSET = 0x01020304
    }
}
