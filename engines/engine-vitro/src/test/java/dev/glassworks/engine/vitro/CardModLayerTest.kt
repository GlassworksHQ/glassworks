/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** A theme's `ha-card::before` that lies over the card's own background: the color one sees. */
class CardModLayerTest {
    private val placed = "content: ''; position: absolute; top: 2px; left: 1px; width: calc(100% - 2px); height: calc(100% - 3px); z-index: -1;"
    private val stacks = "clip-path: polygon(0% 0%, 100% 4px, 0% 100%);"

    private fun fill(sheet: String, vars: Map<String, String> = emptyMap()): String {
        val theme = JSONObject(mapOf("ha-card-background" to "#445566", "card-mod-theme" to "t", "card-mod-card" to sheet) + vars)
        val t = ThemeResolver.resolve(ThemeCatalog.parse(JSONObject().put("themes", JSONObject().put("t", theme))), true, "t")
        return Integer.toHexString(t.cardBackgroundColor)
    }

    private fun assertNear(what: String, expected: Int, actual: String) {
        val a = actual.toLong(16).toInt()
        for (shift in listOf(24, 16, 8, 0)) assertEquals("$what: $actual", (expected shr shift and 0xFF).toFloat(), (a shr shift and 0xFF).toFloat(), 2f)
    }

    /** Cyberpunk 2077: the red is the edge, and the texts have it too. */
    @Test fun theLayerIsTheFill() {
        assertEquals("ff4a1d1f", fill("ha-card { $stacks } ha-card:before { clip-path: none; } ha-card { background-color: var(--red); } ha-card:hover { background-color: cyan; } ha-card:before { background: var(--dark); $placed }", mapOf("red" to "#F44638", "dark" to "#4A1D1F")))
        assertEquals("ffff0000", fill("ha-card { $stacks background-color: red; }"))
        assertEquals("ff0000ff", fill("ha-card { $stacks background: red; } :host ha-card::before { background-color: blue; content: ''; position: absolute; inset: 0; z-index: -1; }"))
        assertEquals("over the theme's variable", "ff0000ff", fill("ha-card { $stacks } ha-card::before { background: blue; $placed }"))
        assertEquals("in @supports", "ff0000ff", fill("@supports (clip-path: none) { ha-card { $stacks background: red; } ha-card::before { background: blue; $placed } }"))
        assertEquals("the later one", "ff008000", fill("ha-card { $stacks background: red; } ha-card::before { background: blue; $placed } ha-card::before { background: green; }"))
    }

    /** `z-index: -1` goes behind the card's own background unless `ha-card` is a stacking context, which it isn't of its own. */
    @Test fun onlyInAStackingContext() {
        val layer = "ha-card::before { background: blue; $placed }"
        assertEquals("ffff0000", fill("ha-card { background: red; } $layer"))
        for (makes in listOf("isolation: isolate", "clip-path: inset(0)", "transform: translateZ(0)", "opacity: 0.9", "filter: blur(0)", "backdrop-filter: blur(4px)", "z-index: 0", "mix-blend-mode: screen")) {
            assertEquals(makes, "ff0000ff", fill("ha-card { background: red; $makes; } $layer").takeLast(6).let { "ff$it" })
        }
        for (doesnt in listOf("isolation: auto", "clip-path: none", "transform: none", "opacity: 1", "filter: none", "z-index: auto", "position: relative", "mix-blend-mode: normal")) {
            assertEquals(doesnt, "ffff0000", fill("ha-card { background: red; $doesnt; } $layer"))
        }
        // `ha-card` takes its `backdrop-filter` from the theme.
        assertEquals("ff0000ff", fill("ha-card { background: red; } $layer", mapOf("ha-card-backdrop-filter" to "blur(4px)")))
        assertEquals("ffff0000", fill("ha-card { background: red; backdrop-filter: none; } $layer", mapOf("ha-card-backdrop-filter" to "blur(4px)")))
    }

    @Test fun anotherLayerIsntTheFill() {
        for (not in listOf(
            "position: absolute; inset: 0; z-index: -1", // no content: it isn't there
            "content: none; position: absolute; inset: 0; z-index: -1", "content: normal; position: absolute; inset: 0; z-index: -1",
            "content: ''; inset: 0; z-index: -1", "content: ''; position: absolute; inset: 0; z-index: 0", "content: ''; position: absolute; inset: 0",
            "content: ''; position: absolute; inset: 0 0 auto 0; height: 8px; z-index: -1", "content: ''; position: absolute; left: 0; top: 0; width: 3px; height: 100%; z-index: -1",
            "content: ''; position: absolute; inset: 20px; z-index: -1", "content: ''; position: absolute; top: 0; left: 0; width: 100%; height: calc(100% - 20px); z-index: -1",
        )) assertEquals(not, "ffff0000", fill("ha-card { $stacks background: red; } ha-card::before { background: blue; $not; }"))
        assertEquals("not one the browser has", "ffff0000", fill("ha-card { $stacks background: red; } @supports not (display: grid) { ha-card::before { background: blue; $placed } }"))
        assertEquals("some cards only", "ffff0000", fill("ha-card { $stacks background: red; } ha-card.type-tile::before { background: blue; $placed }"))
        assertEquals("a layer without a color", "ffff0000", fill("ha-card { $stacks background: red; } ha-card::before { $placed }"))
        for (all in listOf("inset: 0", "inset: 0px 4px", "inset: 1px 2px 3px 4px", "left: 0; right: 0; top: 0; bottom: 0", "right: 0; bottom: 0; width: 100%; height: 100%")) {
            assertEquals(all, "ff0000ff", fill("ha-card { $stacks background: red; } ha-card::before { background: blue; content: ''; position: absolute; z-index: -1; $all; }"))
        }
    }

    /** A tint at `opacity: 0.1` isn't the card's full color, and one that isn't displayed is none at all. */
    @Test fun aLayerThatDoesntShowAsWrittenIsntTheFill() {
        for (not in listOf("opacity: 0.1", "opacity: 10%", "opacity: 0", "display: none", "visibility: hidden", "transform: translateX(-100%)", "filter: blur(20px)", "mix-blend-mode: overlay")) {
            assertEquals(not, "ffff0000", fill("ha-card { $stacks background: red; } ha-card::before { background: blue; $placed $not; }"))
        }
        for (still in listOf("opacity: 1", "opacity: 100%", "display: block", "visibility: visible", "transform: none", "filter: none", "mix-blend-mode: normal")) {
            assertEquals(still, "ff0000ff", fill("ha-card { $stacks background: red; } ha-card::before { background: blue; $placed $still; }"))
        }
        assertEquals("the later one", "ff0000ff", fill("ha-card { $stacks background: red; } ha-card::before { background: blue; $placed opacity: 0; } ha-card::before { opacity: 1; }"))
    }

    /** One that lets something through lies on the card's own color, and one Vitro can't draw takes that with it: both rules or neither. */
    @Test fun seeThroughAndUnreadable() {
        assertNear("over the card's own", 0xFF7F0080.toInt(), fill("ha-card { $stacks background: rgb(255, 0, 0); } ha-card::before { background: rgba(0, 0, 255, 0.5); $placed }"))
        assertEquals("ffff0000", fill("ha-card { $stacks background: red; } ha-card::before { background: transparent; $placed }"))
        assertEquals("800000ff", fill("ha-card { $stacks background: transparent; } ha-card::before { background: rgba(0, 0, 255, 0.5); $placed }"))
        // visionOS: its layer is there for the blur alone, and the card's color is the theme's.
        assertEquals("ff445566", fill("ha-card { $stacks } ha-card::before { background: transparent; $placed }"))
        assertEquals("4d000000", fill("ha-card { backdrop-filter: blur(4px); } ha-card::before { background: transparent; $placed }", mapOf("ha-card-background" to "rgba(0, 0, 0, 0.3)")))
        assertNear("over the theme's", 0xFF222AB2.toInt(), fill("ha-card { $stacks } ha-card::before { background: rgba(0, 0, 255, 0.5); $placed }"))
        assertEquals("the theme's variable", "ff445566", fill("ha-card { $stacks background: red; } ha-card::before { background: linear-gradient(blue, green); $placed }"))
    }

    /** Themes come from outside: nothing in a sheet may throw. */
    @Test fun aBrokenLineIsNoLine() {
        for (broken in listOf("inset: !important", "left: !important", "background: !important", "background-color:", ": 3px", "inset", "opacity: !important")) {
            assertEquals(broken, "ff0000ff", fill("ha-card { $stacks background: red; } ha-card::before { background: blue; $placed $broken; }"))
        }
        for (unread in listOf("width: calc(", "z-index: -", "top: px", "inset: calc(1px", "background: rgb(")) {
            assertEquals("$unread, so no layer to go by", true, fill("ha-card { $stacks background: red; } ha-card::before { background: blue; $placed $unread; }") in listOf("ffff0000", "ff445566"))
        }
        assertEquals("nothing but such lines", "ffff0000", fill("ha-card { $stacks background: red; } ha-card::before { background: blue; content: ''; position: absolute; z-index: -1; inset: !important; }"))
    }

    @Test fun aStripBetweenTwoSidesDoesntCover() {
        val between = "content: ''; position: absolute; z-index: -1; inset: 0;"
        for (size in listOf("width: 3px", "height: 8px", "width: 50%", "height: calc(100% - 20px)", "max-width: 3px", "max-height: 8px", "margin: 20px", "margin-left: 20px", "margin-inline-end: 20px")) {
            assertEquals(size, "ffff0000", fill("ha-card { $stacks background: red; } ha-card::before { background: blue; $between $size; }"))
        }
        for (size in listOf("width: 100%", "height: auto", "width: calc(100% - 2px)")) {
            assertEquals(size, "ff0000ff", fill("ha-card { $stacks background: red; } ha-card::before { background: blue; $between $size; }"))
        }
    }

    @Test fun aKeywordForNoneMakesNoStackingContext() {
        for (keyword in listOf("unset", "initial", "revert", "revert-layer", "inherit")) {
            for (name in listOf("backdrop-filter", "transform", "filter", "clip-path", "perspective", "mix-blend-mode", "isolation", "z-index", "opacity")) {
                assertEquals("$name: $keyword", "ffff0000", fill("ha-card { background: red; $name: $keyword; } ha-card::before { background: blue; $placed }", mapOf(name to "x")))
            }
            assertEquals("the layer's content: $keyword", "ffff0000", fill("ha-card { $stacks background: red; } ha-card::before { background: blue; $placed content: $keyword; }"))
            assertEquals("the layer's background: $keyword", "ffff0000", fill("ha-card { $stacks background: red; } ha-card::before { background: $keyword; $placed }"))
        }
        assertEquals("over the theme's blur", "ffff0000", fill("ha-card { background: red; backdrop-filter: unset; } ha-card::before { background: blue; $placed }", mapOf("ha-card-backdrop-filter" to "blur(4px)")))
    }

    /** An important line and a later one for a part of the same thing: not worked out. */
    @Test fun importantAcrossAShorthandIsLeftAlone() {
        for (lines in listOf(
            "background-color: blue !important; background: green", "background: blue !important; background-color: green", "background: blue; inset: 0 !important; left: 9px", "background: blue; left: 0 !important; inset: 9px",
        )) assertEquals(lines, "ffff0000", fill("ha-card { $stacks background: red; } ha-card::before { content: ''; position: absolute; z-index: -1; inset: 0; $lines; }"))
    }

    @Test fun oneOfSomethingInTheCardIsntTheCards() {
        for (inside in listOf("ha-card ::before", "ha-card *::before", ":host ha-card :before", "ha-card > ::before", "::before", ":host ::before")) {
            assertEquals(inside, "ffff0000", fill("ha-card { $stacks background: red; } $inside { background: blue; $placed }"))
        }
    }

    /** What would paint a card in a color it doesn't have. */
    @Test fun whatWouldPaintWronglyIsLeftAlone() {
        fun layer(css: String) = fill("ha-card { $stacks background: red; } ha-card::before { content: ''; position: absolute; z-index: -1; $css }")
        assertEquals("a color under a gradient", "ff445566", layer("inset: 0; background: linear-gradient(blue, green); background-color: blue;"))
        assertEquals("8 px open at one side", "ffff0000", layer("background: blue; left: 0; top: 0; width: calc(100% - 8px); height: 100%;"))
        assertEquals("4 px at each", "ff0000ff", layer("background: blue; left: 4px; top: 4px; width: calc(100% - 8px); height: calc(100% - 8px);"))
        for (shape in listOf("inset(50%)", "circle(10px)", "url(#a)", "none; clip: rect(0, 0, 0, 0)")) assertEquals(shape, "ffff0000", layer("background: blue; inset: 0; clip-path: $shape;"))
        assertEquals("ff0000ff", layer("background: blue; inset: 0; clip-path: polygon(0% 0%, 100% 4px, 0% 100%);"))
        assertEquals("two rules of different weight", "ffff0000", fill("ha-card { $stacks background: red; } :host ha-card::before { background: blue; $placed } ha-card::before { background: green; }"))
        assertEquals("the same one twice", "ff008000", fill("ha-card { $stacks background: red; } ha-card::before { background: blue; $placed } ha-card:before { background: green; }"))
    }

    @Test fun overACardWithoutABackgroundOfItsOwn() {
        assertNear("the theme's next one", 0xFF7F0080.toInt(), fill("ha-card { $stacks } ha-card::before { background: rgba(0, 0, 255, 0.5); $placed }", mapOf("ha-card-background" to "initial", "card-background-color" to "#ff0000")))
    }

    @Test fun aSheetWithNothingButTheLayer() {
        assertEquals("ff0000ff", fill("ha-card::before { background: blue; $placed }", mapOf("ha-card-backdrop-filter" to "blur(4px)")))
        assertEquals("behind the card", "ff445566", fill("ha-card::before { background: blue; $placed }"))
    }

    @Test fun anImageOrAConditionIsLeftAlone() {
        val layer = "ha-card::before { background: blue; $placed }"
        assertEquals("ffff0000", fill("ha-card { $stacks background: red; } ha-card::before { background: blue; background-image: linear-gradient(red, green); $placed }"))
        assertEquals("ff0000ff", fill("ha-card { $stacks background: red; } ha-card::before { background-image: linear-gradient(red, green); background: blue; $placed }"))
        for (media in listOf("@media (hover: hover) { ha-card::before { background: green; } }", "@media (max-width: 600px) { ha-card:before { display: none; } }")) {
            assertEquals(media, "ffff0000", fill("ha-card { $stacks background: red; } $layer $media"))
        }
        assertEquals("one that's about something else", "ff0000ff", fill("ha-card { $stacks background: red; } $layer @media (hover: hover) { ha-card:hover { opacity: 0.8; } }"))
        assertEquals("a rule nested in it", "ffff0000", fill("ha-card { $stacks background: red; } ha-card::before { background: blue; $placed &:hover { opacity: 0; } }"))
    }

    @Test fun importantWinsAsInTheCascade() {
        assertEquals("ff0000ff", fill("ha-card { $stacks background: red !important; } ha-card::before { background: blue !important; $placed } ha-card::before { background: green; }"))
    }
}
