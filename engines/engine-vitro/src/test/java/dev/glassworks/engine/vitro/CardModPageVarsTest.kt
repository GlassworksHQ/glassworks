/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.CardModStyle
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.cardModAround
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A card_mod that names one of the variables Home Assistant's page declares itself (#3984). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CardModPageVarsTest {
    private fun theme(vars: Map<String, String> = emptyMap(), dark: Boolean = true): ResolvedTheme =
        ThemeResolver.resolve(ThemeCatalog.parse(JSONObject().put("themes", JSONObject().put("T", JSONObject(vars))).put("default_theme", "T")), dark, "T")

    private fun parse(body: String, theme: ResolvedTheme = theme(), vars: Map<String, String> = theme.vars): CardModStyle =
        ThemeResolver.parseCardMod("ha-card { $body }", vars, theme)

    /** What `--x` holds; an invalid one holds nothing. */
    private fun own(body: String, theme: ResolvedTheme = theme(), vars: Map<String, String> = theme.vars): String? =
        parse(body, theme, vars).customProperties["x"]?.ifEmpty { null }

    @Test fun aVariableMayBeSetFromHomeAssistantsOwn() {
        assertEquals("calc(20px * 1)", own("--x: var(--ha-font-size-xl);"))
        assertEquals("12px", own("--x: var(--ha-border-radius-lg);"))
        assertEquals("a chain of theirs", theme().pageVar("ha-color-neutral-80"), own("--x: var(--ha-color-text-secondary);"))
        assertEquals("a property too", 12f, parse("border-radius: var(--ha-border-radius-lg);").borderRadiusDp)
    }

    @Test fun theModeIsTheThemes() {
        val (dark, light) = listOf(true, false).map { own("--x: var(--ha-color-text-secondary);", theme(dark = it)) }
        assertEquals("#ccc" to "#5e5e5e", dark to light)
    }

    @Test fun theNearestOneCounts() {
        val set = theme(mapOf("ha-border-radius-lg" to "3px", "primary-color" to "#ff0000"))
        assertEquals("the theme's before Home Assistant's", "3px", own("--x: var(--ha-border-radius-lg);", set))
        assertEquals("the card's before both", "5px", own("--ha-border-radius-lg: 5px; --x: var(--ha-border-radius-lg);", set))
        assertEquals("a card's around it before the theme's", "7px", own("--x: var(--ha-border-radius-lg);", set, set.vars + ("ha-border-radius-lg" to "7px")))
        assertEquals("one of theirs that names a theme's", "#ff0000", own("--x: var(--mdc-theme-primary);", set))
        assertEquals("which it took on the page, not in the card", "#ff0000", own("--primary-color: #00ff00; --x: var(--mdc-theme-primary);", set))
    }

    @Test fun aStackHandsTheValueDownToTheCardsInIt() {
        val theme = theme()
        fun of(json: String) = cardModAround(LovelaceParser.parseCard(JSONObject(json)), theme, theme.vars, inModCard = false).customProperties
        val stack = of("""{"type": "vertical-stack", "cards": [], "card_mod": {"style": ":host { --x: var(--ha-border-radius-lg); }"}}""")
        assertEquals("12px", stack["x"])
        // The card inside reads the stack's own, and names Home Assistant's beside it.
        assertEquals("12px 16px", own("--x: var(--x-from-stack) var(--ha-space-4);", theme, theme.vars + ("x-from-stack" to stack.getValue("x"))))
    }

    @Test fun aLoopEndsAndAFallbackStays() {
        assertNull("a loop", own("--ha-space-4: var(--x); --x: var(--ha-space-4);"))
        assertEquals("with a fallback", "9px", own("--ha-space-4: var(--ha-space-4); --x: var(--ha-space-4, 9px);"))
        assertNull("a theme's loop hides Home Assistant's", own("--x: var(--ha-space-4);", theme(mapOf("ha-space-4" to "var(--ha-space-4)"))))
        assertEquals("one that isn't there", "9px", own("--x: var(--not-there, 9px);"))
        assertNull(own("--x: var(--not-there);"))
        assertEquals("a fallback of theirs", "16px", own("--x: var(--not-there, var(--ha-space-4));"))
        assertEquals("not needed", "12px", own("--x: var(--ha-border-radius-lg, 9px);"))
    }

    @Test fun aStyleThatNamesNoneIsParsedOnceForItsTheme() {
        val t = theme()
        assertSame(parse("--x: 4px; padding: 3px;", t), parse("--x: 4px; padding: 3px;", t))
        assertSame(parse("--x: var(--ha-space-4);", t), parse("--x: var(--ha-space-4);", t))
    }

    /** `background: var(--not-there)`: invalid at computed-value time, so `unset`, and not a line that isn't there (#4293). */
    @Test fun aPropertyWhoseVariableIsMissingIsUnset() {
        for (name in listOf("background", "background-color")) {
            assertEquals("$name is transparent", 0, parse("$name: var(--not-there);").backgroundColor)
            assertEquals("$name after another", 0, parse("background: red; $name: var(--not-there) !important;").backgroundColor)
            assertEquals("$name with a fallback", 0xFFFF0000.toInt(), parse("$name: var(--not-there, red);").backgroundColor)
            assertEquals("$name set back", 0, parse("$name: unset;").backgroundColor)
        }
        assertEquals("a later one wins", 0xFFFF0000.toInt(), parse("background: var(--not-there); background: red;").backgroundColor)
        assertEquals("one the card sets itself", 0xFFFF0000.toInt(), parse("--x: red; background: var(--x);").backgroundColor)
        assertEquals("one the theme sets", 0xFFFF0000.toInt(), parse("background: var(--x);", theme(mapOf("x" to "#ff0000"))).backgroundColor)
        val m = parse("border-radius: var(--no); opacity: var(--no); padding: var(--no); margin: var(--no); box-shadow: var(--no);")
        assertEquals(listOf(0f, 1f, 0f, 0f, 0f), listOf(m.borderRadiusDp, m.opacity, m.paddingInsets?.left, m.marginInsets?.top, m.elevationDp))
        assertEquals("an inherited one is the text's around it", CardModStyle(), parse("color: var(--no); font-size: var(--no); font-weight: var(--no); text-align: var(--no);"))
        assertNull("a variable whose name a template gives", parse("background: var(--{{ 'x' }}-bg);").backgroundColor)
        for (template in listOf("background: var({{ 'x' }});", "background: var(--x-{{ 1 }});", "{% if true %}background: var(--no);{% endif %}"))
            assertNull("before the template's answer: $template", parse(template).backgroundColor)
    }

    /** The same in a theme's sheet for every card, `card-mod-card` (#4293). */
    @Test fun aThemesSheetWithAMissingVariableIsUnsetToo() {
        fun sheet(body: String, vararg vars: Pair<String, String>) =
            theme(mapOf("card-mod-theme" to "T", "ha-card-background" to "#102030", "ha-card-border-radius" to "7px", "card-mod-card" to "ha-card { $body }", *vars))
        val own = 0xFF102030.toInt()
        assertEquals("transparent", 0, sheet("background: var(--not-there);").cardBackgroundColor)
        assertEquals("important too", 0, sheet("background-color: var(--not-there) !important;").cardBackgroundColor)
        assertEquals("its fallback", 0xFFFF0000.toInt(), sheet("background: var(--not-there, red);").cardBackgroundColor)
        assertEquals("one the theme sets", 0xFFFF0000.toInt(), sheet("background: var(--bg);", "bg" to "#ff0000").cardBackgroundColor)
        assertEquals("a line of another kind", own, sheet("transition: var(--not-there);").cardBackgroundColor)
        assertEquals("one a card sets itself", own, sheet("background: rgba(var(--tile-color), 0.2);").cardBackgroundColor)
        assertEquals("one the sheet sets, which isn't followed", own, sheet("--x: red; background: var(--x);").cardBackgroundColor)
        assertEquals("no template is read", own, sheet("background: {{ 'var(--no)' }};").cardBackgroundColor)
        assertEquals(0f, sheet("border-radius: var(--not-there);").cardBorderRadiusDp)
        assertEquals("no style, so no border", 0f, sheet("border: var(--not-there);").cardBorderWidthDp)
        val without = theme(mapOf("card-mod-theme" to "T", "card-mod-card" to "ha-card { background: var(--ha-card-background); }"))
        assertEquals("a name only ha-card reads", 0, without.cardBackgroundColor)
    }

    /** And in a theme's rules for one kind of card or one class, in `@supports` too (#4293, #5640). */
    @Test fun aThemesRuleForAClassWithAMissingVariableIsUnset() {
        fun tile(rule: String, vararg vars: Pair<String, String>): CardModStyle {
            val t = theme(mapOf("card-mod-theme" to "T", "ha-card-background" to "#102030", "card-mod-card" to rule) + vars)
            val raw = JSONObject("""{"type": "tile", "entity": "light.a", "card_mod": {"class": "mine"}}""")
            return ThemeResolver.cardStyle(raw, t.vars, theme = t)?.let { ThemeResolver.parseCardMod(it, t.vars, t) } ?: CardModStyle()
        }
        // A standard card has its classes on the element around its ha-card (card-mod 4.2.1, patch/hui-card.ts).
        for (selector in listOf(":host(.type-tile) ha-card", ":host(.mine) ha-card", ":host(.mine) > ha-card")) {
            assertEquals(selector, 0, tile("$selector { background: var(--not-there); }").backgroundColor)
            assertEquals("$selector, its radius", 0f, tile("$selector { border-radius: var(--not-there); }").borderRadiusDp)
            assertEquals("$selector, a fallback", 0xFFFF0000.toInt(), tile("$selector { background: var(--not-there, red); }").backgroundColor)
            assertEquals("$selector, one the theme has", 0xFFFF0000.toInt(), tile("$selector { background: var(--bg); }", "bg" to "#ff0000").backgroundColor)
            assertEquals("$selector in @supports", 0xFFFF0000.toInt(), tile("@supports (display: grid) { $selector { background: red; } }").backgroundColor)
        }
        for (not in listOf("@supports not (display: grid)", "@SUPPORTS  NOT (display: grid)", "@supports (not (display: grid))", "@supports ( not (display: grid) )")) {
            assertNull(not, tile("$not { :host(.mine) ha-card { background: red; } }").backgroundColor)
            fun sheet(rule: String) = theme(mapOf("card-mod-theme" to "T", "ha-card-background" to "#102030", "card-mod-card" to rule)).cardBackgroundColor
            assertEquals("$not, every card", 0xFF102030.toInt(), sheet("$not { ha-card { background: red; } }"))
            assertEquals("every card without it", 0xFFFF0000.toInt(), sheet("@supports (display: grid) { ha-card { background: red; } }"))
        }
        assertNull("another card's", tile("@supports (display: grid) { :host(.type-button) ha-card { background: red; } }").backgroundColor)
        assertNull("not on a panel", tile("@media (hover: hover) { :host(.type-tile) ha-card { background: red; } }").backgroundColor)
        // In the sheet's order, wherever a rule is.
        assertEquals(0xFF0000FF.toInt(), tile("@supports (display: grid) { :host(.mine) ha-card { background: red; } } :host(.mine) ha-card { background: blue; }").backgroundColor)
    }

    /** On the page these have a value, so the card isn't see-through there: without it the line is left out, as before. */
    @Test fun aVariableACardSetsOnItselfIsNotAMissingOne() {
        for (name in listOf("tile-color", "rgb-red", "icon-color", "shape-color", "card-primary-color", "bubble-button-background-color", "button-card-color", "mmp-accent-color"))
            assertNull(name, parse("background: rgba(var(--$name), 0.2);").backgroundColor)
        assertEquals("a name of the author's own", 0, parse("background: var(--bg);").backgroundColor)
        // Mushroom only reads this one, and a theme sets it.
        assertEquals(0, parse("background: rgba(var(--mush-rgb-red), 0.2);").backgroundColor)
        assertEquals(0x33010203, parse("background: rgba(var(--mush-rgb-red), 0.2);", theme(mapOf("mush-rgb-red" to "1, 2, 3"))).backgroundColor)
    }

    /** Home Assistant's page declares none of the names `ha-card` reads with a fallback, so without a theme they're missing too. */
    @Test fun haCardsOwnNamesAreMissingUntilSomethingSetsThem() {
        assertEquals(0, parse("background: var(--ha-card-background);").backgroundColor)
        assertEquals("its fallback", 0xFFFF0000.toInt(), parse("background: var(--ha-card-background, red);").backgroundColor)
        assertEquals(0f, parse("border-radius: var(--ha-card-border-radius);").borderRadiusDp)
        val set = theme(mapOf("ha-card-background" to "#102030", "ha-card-border-radius" to "7px"))
        assertEquals("the theme sets it", 0xFF102030.toInt(), parse("background: var(--ha-card-background);", set).backgroundColor)
        assertEquals(7f, parse("border-radius: var(--ha-card-border-radius);", set).borderRadiusDp)
        val theme = theme()
        assertEquals("a card around it sets it", 0xFF102030.toInt(), parse("background: var(--ha-card-background);", theme, theme.vars + ("ha-card-background" to "#102030")).backgroundColor)
        assertEquals("a card that names none keeps the card's color", null, parse("opacity: 1;").backgroundColor)
    }
}
