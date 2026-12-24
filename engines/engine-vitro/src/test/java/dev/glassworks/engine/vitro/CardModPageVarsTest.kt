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
}
