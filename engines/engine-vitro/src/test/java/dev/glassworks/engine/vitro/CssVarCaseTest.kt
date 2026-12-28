/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.HaStateColor
import dev.glassworks.engine.vitro.cards.LiveColors
import dev.glassworks.engine.vitro.cards.MdCascade
import dev.glassworks.engine.vitro.cards.MiniGraphCompat
import dev.glassworks.engine.vitro.compat.CardCompat
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.CardModUnset
import dev.glassworks.engine.vitro.theme.CssPaint
import dev.glassworks.engine.vitro.theme.CssRadiusReader
import dev.glassworks.engine.vitro.theme.CssShadow
import dev.glassworks.engine.vitro.theme.CssVarCalls
import dev.glassworks.engine.vitro.theme.ThemeBackground
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.headerBorder
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** CSS `var()` ASCII case-insensitivity, custom-property case sensitivity, and string/`url()` isolation (#4700). */
class CssVarCaseTest {

    @Test
    fun resolveValueHandlesUpperAndMixedCaseVar() {
        val vars = mapOf("accent-color" to "#ff9800", "ring" to "3px")
        assertEquals("0 0 0 3px #ff9800", ThemeResolver.resolveValue("0 0 0 VAR(--ring) VAR(--accent-color)", vars, 0))
        assertEquals("#ff9800", ThemeResolver.resolveValue("Var(--accent-color)", vars, 0))
        assertEquals("#ff9800", ThemeResolver.resolveValue("vAr(--accent-color)", vars, 0))
        assertEquals("#ff9800", ThemeResolver.resolveValue("VaR( --accent-color )", vars, 0))
    }

    @Test
    fun nestedFallbacksResolveAcrossMixedCase() {
        val vars = mapOf("found" to "#123456", "rgb" to "10, 20, 30")
        assertEquals(
            "#123456",
            ThemeResolver.resolveValue("VAR(--missing, Var(--also-missing, vAr(--found, #000000)))", vars, 0),
        )
        assertEquals(
            "#abcdef",
            ThemeResolver.resolveValue("VAR(--missing, Var(--also-missing, #abcdef))", vars, 0),
        )
        assertEquals(
            "rgba(10, 20, 30, 0.5)",
            ThemeResolver.resolveValue("VAR(--missing, rgba(VaR(--rgb), 0.5))", vars, 0),
        )
        assertEquals("\")\"", ThemeResolver.resolveValue("VAR(--missing, \")\")", vars, 0))
    }

    @Test
    fun customPropertyNamesRemainCaseSensitive() {
        val vars = mapOf("foo" to "#111111", "Foo" to "#222222", "FOO" to "#333333")
        assertEquals("#111111", ThemeResolver.resolveValue("VAR(--foo)", vars, 0))
        assertEquals("#222222", ThemeResolver.resolveValue("VAR(--Foo)", vars, 0))
        assertEquals("#333333", ThemeResolver.resolveValue("Var(--FOO)", vars, 0))
        assertEquals("#999999", ThemeResolver.resolveValue("VAR(--Bar, #999999)", mapOf("bar" to "#111111"), 0))

        val mod = ThemeResolver.parseCardMod("ha-card { --Foo: #224466; --foo: #888888; color: VAR(--Foo); }", emptyMap())
        assertEquals(0xFF224466.toInt(), mod.textColor)
        val missed = ThemeResolver.parseCardMod("ha-card { --foo: #888888; color: VAR(--Foo, #113355); }", emptyMap())
        assertEquals(0xFF113355.toInt(), missed.textColor)
    }

    @Test
    fun stringsCommentsUrlAndPrefixedFunctionsStayUntouched() {
        val vars = mapOf("accent-color" to "#ff9800", "img" to "pic.png")
        assertEquals("\"VAR(--accent-color)\"", ThemeResolver.resolveValue("\"VAR(--accent-color)\"", vars, 0))
        assertEquals("'Var(--accent-color)'", ThemeResolver.resolveValue("'Var(--accent-color)'", vars, 0))
        assertEquals(
            "\"a\\\"VAR(--accent-color)\\\"b\" #ff9800",
            ThemeResolver.resolveValue("\"a\\\"VAR(--accent-color)\\\"b\" VAR(--accent-color)", vars, 0),
        )
        assertEquals("url(VAR(--img))", ThemeResolver.resolveValue("url(VAR(--img))", vars, 0))
        assertEquals("URL(var(--img))", ThemeResolver.resolveValue("URL(var(--img))", vars, 0))
        assertEquals("url(\"VAR(--img)\")", ThemeResolver.resolveValue("url(\"VAR(--img)\")", vars, 0))
        assertEquals("URL('Var(--img)')", ThemeResolver.resolveValue("URL('Var(--img)')", vars, 0))
        assertEquals(
            "url(VAR(--img)) #ff9800",
            ThemeResolver.resolveValue("url(VAR(--img)) VAR(--accent-color)", vars, 0),
        )
        assertEquals(
            "url(\"a)b.png\"), #ff9800",
            ThemeResolver.resolveValue("url(\"a)b.png\"), VAR(--accent-color)", vars, 0),
        )
        assertEquals(
            "/* VAR(--accent-color) */ #ff9800",
            ThemeResolver.resolveValue("/* VAR(--accent-color) */ VAR(--accent-color)", vars, 0),
        )
        assertEquals("my-var(--accent-color)", ThemeResolver.resolveValue("my-var(--accent-color)", vars, 0))
        assertEquals("foobar(--accent-color)", ThemeResolver.resolveValue("foobar(--accent-color)", vars, 0))
        assertFalse(CssVarCalls.contains("\"VAR(--accent-color)\""))
        assertFalse(CssVarCalls.contains("url(VAR(--img))"))
        assertFalse(CssVarCalls.contains("my-var(--accent-color)"))
        // Bad unquoted url() ends at the first unescaped ')', so later var() calls still resolve.
        assertEquals(
            "url(/local/a(1.png); color: #ff9800",
            ThemeResolver.resolveValue("url(/local/a(1.png); color: var(--accent-color)", vars, 0),
        )
        assertEquals(
            "url(/local/a(1.png); color: #ff9800",
            ThemeResolver.resolveValue("url(/local/a(1.png); color: VAR(--accent-color)", vars, 0),
        )
    }

    @Test
    fun escapedCustomPropertyNamesKeepFallbackAndMissingDetection() {
        assertEquals("red", ThemeResolver.resolveValue("""var(--my\.color, red)""", emptyMap(), 0))
        assertEquals("#123456", ThemeResolver.resolveValue("""VAR(--my\.color, red)""", mapOf("my.color" to "#123456"), 0))
        assertEquals("#654321", ThemeResolver.resolveValue("""Var(--a\2e b, red)""", mapOf("a.b" to "#654321"), 0))
        assertTrue(ThemeResolver.needsMissing("""var(--my\.color)""") { false })
        assertFalse(ThemeResolver.needsMissing("""var(--my\.color)""") { it == "my.color" })
        assertFalse(ThemeResolver.needsMissing("""var(--my\.color, red)""") { false })
        assertEquals("my.color", CssVarCalls.nameAt("""VAR(--my\.color, red)"""))
        val seen = ArrayList<String>()
        CssVarCalls.forEachName("""var(--my\.color, VAR(--other\:one))""") { seen += it }
        assertEquals(listOf("my.color", "other:one"), seen)
        // Shared native-options whitespace contract: NBSP trims like Kotlin trim(), BOM and NEL do not.
        assertEquals("red", ThemeResolver.resolveValue("var(\u00a0--x, red)", emptyMap(), 0))
        assertEquals("var(\ufeff--x, red)", ThemeResolver.resolveValue("var(\ufeff--x, red)", emptyMap(), 0))
        assertEquals("var(\u0085--x, red)", ThemeResolver.resolveValue("var(\u0085--x, red)", emptyMap(), 0))
    }

    @Test
    fun parseBackgroundRefusesUnquotedUrlWithOpenParen() {
        val fallback = 0xFF112233.toInt()
        assertEquals(ThemeBackground.Solid(fallback), ThemeResolver.parseBackground("url(var(--bg)) center / cover", fallback))
        assertEquals(ThemeBackground.Solid(fallback), ThemeResolver.parseBackground("url(var(--bg, /local/a.png))", fallback))
        assertEquals(ThemeBackground.Solid(fallback), ThemeResolver.parseBackground("url(var(--bg)", fallback))
        assertEquals(ThemeBackground.Solid(fallback), ThemeResolver.parseBackground("URL(VAR(--bg)) center / cover", fallback))
        // Quoted URLs containing parentheses still work.
        val quoted = ThemeResolver.parseBackground("url('/local/a(1).png') center / cover", fallback) as ThemeBackground.ImageUrl
        assertEquals("/local/a(1).png", quoted.url)
    }

    @Test
    fun cardModBoxShadowRadiusBorderAndPageVarsWorkWithUpperCaseVar() {
        val theme = ThemeResolver.resolve(ThemeCatalog(), dark = false)
        val css = """
            ha-card {
                box-shadow: 0 0 0 3px VAR(--accent-color);
                border-radius: Var(--ha-border-radius-lg);
                border: 2px solid VaR(--primary-color);
            }
        """.trimIndent()
        val mod = ThemeResolver.parseCardMod(css, theme.vars, theme)
        assertNotNull(mod.boxShadow)
        assertFalse(CssVarCalls.contains(mod.boxShadow!!))
        assertTrue(mod.boxShadow!!.startsWith("0 0 0 3px "))
        assertNotNull(mod.borderRadiusDp)
        assertEquals(2f, mod.borderWidthDp)
        assertEquals(theme.primaryColor, mod.borderColor)
        assertTrue(CssRadiusReader.validDeclaration("VAR(--r)"))
        assertEquals(CssShadow.Kind.READ, CssShadow.kind("0 0 0 3px VAR(--accent-color)"))
    }

    @Test
    fun missingCyclesReachedAndSheetUnsetHandleUpperCaseVar() {
        assertTrue(ThemeResolver.needsMissing("VAR(--missing, Var(--also-missing))") { false })
        assertFalse(ThemeResolver.needsMissing("VAR(--missing, Var(--present))") { it == "present" })
        assertFalse(ThemeResolver.needsMissing("VAR(--missing, \"VAR(--also-missing)\")") { false })
        assertEquals(
            setOf("a", "b"),
            ThemeResolver.cyclicNames(mapOf("a" to "VAR(--b)", "b" to "Var(--a)")),
        )
        assertEquals(
            emptySet<String>(),
            ThemeResolver.cyclicNames(mapOf("a" to "\"VAR(--a)\"", "b" to "url(VAR(--b))")),
        )
        val reached = ThemeResolver.reachedThrough(
            raw = mapOf("x" to "VAR(--ha-a)"),
            ha = mapOf("ha-a" to "Var(--ha-b)", "ha-b" to "#112233"),
        )
        assertEquals("#112233", reached["ha-b"])
        val rewritten = CardModUnset.inSheet("ha-card { background: VAR(--nope); color: #111; }") { false }
        assertTrue("background: transparent" in rewritten)
    }

    @Test
    fun markdownCascadeHandlesMixedCaseAndKeepsStringsAndUrls() {
        val custom = mapOf("Foo" to "#112233", "foo" to "#445566", "a" to "VAR(--b)", "b" to "Var(--a)")
        assertEquals("#112233", MdCascade.resolveVars("VAR(--Foo)", custom, emptyMap()))
        assertEquals("#445566", MdCascade.resolveVars("Var(--foo)", custom, emptyMap()))
        assertEquals("#112233", MdCascade.resolveVars("VAR(--missing, Var(--Foo))", custom, emptyMap()))
        assertEquals("\"VAR(--Foo)\"", MdCascade.resolveVars("\"VAR(--Foo)\"", custom, emptyMap()))
        assertEquals("url(VAR(--Foo))", MdCascade.resolveVars("url(VAR(--Foo))", custom, emptyMap()))
        assertEquals("#abcdef", MdCascade.resolveVars("VAR(--a, #abcdef)", custom, emptyMap()))
        assertNull(MdCascade.resolveVars("VAR(--missing)", custom, emptyMap()))
    }

    @Test
    fun otherVitroReadersHandleUpperCaseVar() {
        // CssPaint: VAR() and rgba(VAR(--rgb), alpha)
        val rgbPaint = CssPaint.parse("rgba(VAR(--rgb-red), 0.5)")
        assertNotNull(rgbPaint)
        val resolvedRgb = rgbPaint!!.resolve({ if (it == "rgb-red") "255, 0, 0" else null }) as CssPaint.Outcome.Color
        assertEquals(0x80FF0000.toInt(), resolvedRgb.argb)

        val directPaint = CssPaint.parse("VAR(--Ink, #123456)")
        assertNotNull(directPaint)
        val resolvedDirect = directPaint!!.resolve({ if (it == "Ink") "#654321" else null }) as CssPaint.Outcome.Color
        assertEquals(0xFF654321.toInt(), resolvedDirect.argb)

        // HaStateColor.badgeColor
        val theme = ThemeResolver.resolve(ThemeCatalog(), dark = false)
        assertEquals(
            HaStateColor.badgeColor(theme, "var(--amber-color)"),
            HaStateColor.badgeColor(theme, "VAR(--amber-color)"),
        )
        assertEquals(
            HaStateColor.badgeColor(theme, "var(--primary-color)"),
            HaStateColor.badgeColor(theme, "Var(--primary-color)"),
        )

        // LiveColors alias resolution
        val parent = LiveColors(null, mapOf("brand" to "#224466"))
        val child = LiveColors(parent, mapOf("ink" to "VAR(--brand)"))
        assertEquals("#224466", child["ink"])

        // headerBorder
        assertEquals(
            headerBorder("1px solid var(--divider-color)", "#123456"),
            headerBorder("1px solid VAR(--divider-color)", "#123456"),
        )

        // MiniGraphCompat: accepts VAR() with and without fallback, and detects card_mod own var
        val mgOk = JSONObject().put("type", "custom:mini-graph-card").put("entities", org.json.JSONArray().put("sensor.t"))
            .put("line_color", org.json.JSONArray().put("VAR(--accent-color)").put("Var(--missing, #123456)"))
        val okReasons = LinkedHashSet<String>()
        MiniGraphCompat.check(mgOk, okReasons)
        assertTrue(okReasons.isEmpty())

        val mgOwn = JSONObject().put("type", "custom:mini-graph-card").put("entities", org.json.JSONArray().put("sensor.t"))
            .put("line_color", "VAR(--my-line)")
            .put("card_mod", JSONObject().put("style", "ha-card { --my-line: red; }"))
        val ownReasons = LinkedHashSet<String>()
        MiniGraphCompat.check(mgOwn, ownReasons)
        assertTrue(ownReasons.any { "own card_mod" in it })

        // WebFallback analog clock face background deferUnresolvedVar
        val clock = CardConfig(
            type = "clock",
            raw = JSONObject().put("type", "clock").put("clock_style", "analog")
                .put("card_mod", JSONObject().put("style", "ha-card { --ha-clock-card-analog-face-background: VAR(--missing-bg); }")),
        )
        assertFalse(
            WebFallback.hasUnsupportedAnalogFaceBackground(
                clock,
                themeVars = mapOf("ha-clock-card-analog-face-background" to "url(/local/a.png)"),
                deferUnresolvedVar = true,
            ),
        )

        // CardCompat: url(var(--img)) is NOT a real var() call, so url() is still flagged
        val urlCard = CardConfig(
            type = "tile",
            raw = JSONObject().put("type", "tile").put("entity", "light.a")
                .put("card_mod", JSONObject().put("style", "ha-card { background: url(var(--img)); }")),
        )
        assertTrue(CardCompat.cardModReasons(urlCard).any { "background images" in it })
    }

    @Test
    fun refusedBackgroundReasonOmitsDeclarationValue() {
        val signedCard = CardConfig(
            type = "tile",
            raw = JSONObject().put("type", "tile").put("entity", "light.a")
                .put(
                    "card_mod",
                    JSONObject().put(
                        "style",
                        """ha-card { background: url(/local/a.png), \75rl(https://192.0.2.10/cam/front.jpg?sig=secret-token-99) "var(--x)"; }""",
                    ),
                ),
        )
        val reasons = CardCompat.cardModReasons(signedCard)
        assertTrue(reasons.any { "background images" in it })
        assertTrue(reasons.none { "192.0.2.10" in it || "secret-token-99" in it || "front.jpg" in it || "sig=" in it || "var(--x)" in it })
    }

    @Test
    fun cssShadowStripsCommentsBeforeParsing() {
        val withComment = "0px 2px 6px red /* var( */"
        assertEquals(CssShadow.Kind.READ, CssShadow.kind(withComment))
        assertEquals(1, CssShadow.read(withComment)?.size)
        assertEquals(5f, ThemeResolver.parseBoxShadowElevationDp(withComment), 0.01f)
    }

    @Test
    fun viewImageBackgroundRefusesNestedUnquotedUrl() {
        val fallback = 0xFF112233.toInt()
        assertEquals(ThemeBackground.Solid(fallback), ThemeResolver.parseBackground("url(/local/url(bg.png))", fallback))
        assertEquals(ThemeBackground.Solid(fallback), ThemeResolver.parseBackground("center url(/local/url(bg.png))", fallback))
    }

    @Test
    fun escapesCrlfAndUnicodeIdentifiersWorkAcrossScanner() {
        // Escaped quotes, commas, and parens inside var() names don't split boundaries
        assertEquals("red", ThemeResolver.resolveValue("""var(--a\'b, red)""", emptyMap(), 0))
        assertEquals("#112233", ThemeResolver.resolveValue("""var(--a\'b, red)""", mapOf("a'b" to "#112233"), 0))
        assertEquals("red", ThemeResolver.resolveValue("""VAR(--a\,b, red)""", emptyMap(), 0))
        assertEquals("#445566", ThemeResolver.resolveValue("""VAR(--a\,b, red)""", mapOf("a,b" to "#445566"), 0))
        assertEquals("red", ThemeResolver.resolveValue("""var(--a\)b, red)""", emptyMap(), 0))
        assertEquals("red", ThemeResolver.resolveValue("""var(--a\(b, red)""", emptyMap(), 0))

        // Backslash + CRLF in strings and after hex escapes
        val crlfQuoted = "\"hello\\\r\nvar(--x)\""
        assertFalse(CssVarCalls.contains(crlfQuoted))
        val names = ArrayList<String>()
        CssVarCalls.forEachName("$crlfQuoted var(--after)", names::add)
        assertEquals(listOf("after"), names)
        assertEquals("abc", CssVarCalls.singleName("VAR(--a\\62\r\nc)"))
        assertEquals("abc", CssVarCalls.singleName("VAR(--a\\62\nc)"))

        // Unicode chars >= U+0080 (including U+1680 and U+00A0 NBSP) stay valid inside property names
        assertEquals("#123456", ThemeResolver.resolveValue("var(--a\u1680b, red)", mapOf("a\u1680b" to "#123456"), 0))
        assertEquals("#654321", ThemeResolver.resolveValue("var(--a\u00a0b, red)", mapOf("a\u00a0b" to "#654321"), 0))
        // Outer trimming before `--` keeps existing NBSP behavior
        assertEquals("red", ThemeResolver.resolveValue("var(\u00a0--x, red)", emptyMap(), 0))
    }

    @Test
    fun miniGraphCompatDecodesEscapedOwnCardModAndThemeVarNames() {
        val escapedOwn = JSONObject().put("type", "custom:mini-graph-card")
            .put("entities", org.json.JSONArray().put("sensor.t"))
            .put("line_color", "VAR(--foo)")
            .put("card_mod", JSONObject().put("style", """ha-card { --\66 oo: red; }"""))
        val ownReasons = LinkedHashSet<String>()
        MiniGraphCompat.check(escapedOwn, ownReasons)
        assertTrue(ownReasons.any { "own card_mod" in it })

        val escapedTheme = JSONObject().put("type", "custom:mini-graph-card")
            .put("entities", org.json.JSONArray().put("sensor.t"))
            .put("line_color", """VAR(--my\2d color)""")
        val themeReasons = LinkedHashSet<String>()
        MiniGraphCompat.check(escapedTheme, themeReasons)
        assertTrue(themeReasons.isEmpty())
    }
}
