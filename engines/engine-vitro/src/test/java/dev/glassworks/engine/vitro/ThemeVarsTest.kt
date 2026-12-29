/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AreaCardView
import dev.glassworks.engine.vitro.cards.HeadingCardView
import dev.glassworks.engine.vitro.cards.MarkdownCardView
import dev.glassworks.engine.vitro.cards.PageSize
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.TileInfoStyle
import dev.glassworks.engine.vitro.cards.cssVar
import dev.glassworks.engine.vitro.cards.cssVarColor
import dev.glassworks.engine.vitro.cards.cssVarFontSize
import dev.glassworks.engine.vitro.cards.fixedTextSize
import dev.glassworks.engine.vitro.cards.headerText
import dev.glassworks.engine.vitro.cards.pageCssPx
import dev.glassworks.engine.vitro.cards.pageSize
import dev.glassworks.engine.vitro.cards.titleSize
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.headerSize
import dev.glassworks.ui.Inter
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import kotlin.math.abs
import kotlin.math.roundToInt

/** The variables a theme or a card_mod sets for parts of HA's cards (#3878). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class ThemeVarsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun ctx(theme: Map<String, String> = emptyMap(), cardMod: Map<String, String> = emptyMap()): VitroCardContext {
        val raw = JSONObject().put("themes", JSONObject().put("T", JSONObject(theme))).put("default_theme", "T")
        val ctx = testContext(activity, EntityStore(), theme = ThemeResolver.resolve(ThemeCatalog.parse(raw), true, "T"))
        return if (cardMod.isEmpty()) ctx else VitroCardContext(ctx.session, ctx.scope.forChild(cardMod, null))
    }

    @Test fun aNamedColorIsTheBrowsers() {
        val named = ctx(mapOf("ha-slider-thumb-color" to "red", "ha-heading-card-title-color" to "Yellow", "ha-switch-border-color" to "transparent", "ha-switch-background-color" to "banana"))
        assertEquals(0xFFFF0000.toInt(), named.cssVarColor("ha-slider-thumb-color"))
        assertEquals(0xFFFFFF00.toInt(), named.cssVarColor("ha-heading-card-title-color"))
        assertEquals(0, named.cssVarColor("ha-switch-border-color"))
        assertNull(named.cssVarColor("ha-switch-background-color"))
    }

    @Test fun aCardModBeatsTheThemeAndMayNameEithersVariables() {
        val theme = mapOf("ha-slider-thumb-color" to "#ff0000", "my-green" to "#00ff00")
        assertEquals(0xFFFF0000.toInt(), ctx(theme).cssVarColor("ha-slider-thumb-color"))
        assertEquals(0xFF00FF00.toInt(), ctx(theme, mapOf("ha-slider-thumb-color" to "var(--my-green)")).cssVarColor("ha-slider-thumb-color"))
        assertEquals("a theme may name one of HA's own", "16px", ctx(mapOf("x" to "var(--ha-space-4)")).cssVar("x"))
        assertNull(ctx(theme).cssVarColor("ha-heading-card-title-color"))
        for (word in listOf("inherit", "initial", "unset", "revert", "revert-layer", "Inherit", " ")) assertNull(word, ctx(mapOf("x" to word)).cssVar("x"))
    }

    @Test fun aFontSizeIsWhatTheThemeSaysWhateverTheFontScale() {
        for ((value, want) in listOf("20px" to 20f, "1.5em" to 21f, "150%" to 21f, "calc(10px * 2)" to 20f, "calc(var(--ha-font-size-m) * 2)" to 28f)) {
            assertEquals(value, want, ctx(mapOf("s" to value)).cssVarFontSize("s")!!, 0.01f)
        }
        val scaled = ctx(mapOf("s" to "20px", "ha-font-size-m" to "28px"))
        assertEquals(2f, scaled.theme.fontScale, 0.001f)
        assertEquals(20f, scaled.scaledSp(scaled.cssVarFontSize("s")!!), 0.01f)
        assertEquals("no size is a size", 0f, ctx(mapOf("s" to "0px")).cssVarFontSize("s")!!, 0f)
        // `html { font-size: 14px }`, alone and in a calc().
        for (rem in listOf("1rem", "calc(1rem + 0px)", "calc(0.5rem * 2)")) assertEquals(rem, 14f, ctx(mapOf("s" to rem)).cssVarFontSize("s")!!, 0.01f)
        for (bad in listOf("big", "-4px", "red")) assertNull(bad, ctx(mapOf("s" to bad)).cssVarFontSize("s"))
    }

    private fun checkSizes(c: VitroCardContext, small: Float, medium: Float, large: Float, title: Float) {
        assertEquals("S", small, c.scaledSp(c.pageSize(PageSize.S)), 0.001f)
        assertEquals("M", medium, c.scaledSp(c.pageSize(PageSize.M)), 0.001f)
        assertEquals("L", large, c.scaledSp(c.pageSize(PageSize.L)), 0.001f)
        assertEquals("2xl header", title, c.scaledSp(c.titleSize()), 0.001f)
    }

    @Test fun aMediumOverrideLeavesTheOtherSizesAtTheirOwnDefaults() {
        val theme = mapOf("ha-font-size-m" to "28px")
        val c = ctx(theme)
        assertEquals("unmigrated callers still use the legacy scale", 2f, c.theme.fontScale, 0f)
        checkSizes(c, 12f, 28f, 16f, 24f)
        checkSizes(ctx(theme, mapOf("ha-font-size-s" to "10px")), 10f, 28f, 16f, 24f)
    }

    @Test fun aTilesSecondaryTextStaysSmallWhenOnlyMediumChanges() {
        val c = ctx(mapOf("ha-font-size-m" to "28px"))
        c.store.putLocal(EntityState("sensor.a", "New", mapOf("friendly_name" to "Mail")))
        val tile = TileCardView(c, LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"sensor.a"}""")))
        shown(tile, "Mail")
        assertEquals(28f, tile.titleView.textSize / c.dp, 0.01f)
        assertEquals(12f, tile.stateView.textSize / c.dp, 0.01f)
    }

    @Test fun scaleChangesEachDefaultAndLeavesExplicitLengthsAlone() {
        val scale = mapOf("ha-font-size-scale" to "1.3")
        checkSizes(ctx(scale), 15.6f, 18.2f, 20.8f, 31.2f)
        val own = scale + mapOf("ha-font-size-m" to "28px", "ha-font-size-l" to "1.25rem")
        checkSizes(ctx(own), 15.6f, 28f, 17.5f, 31.2f)
        checkSizes(ctx(own, mapOf("ha-font-size-s" to "0.8em")), 11.2f, 28f, 17.5f, 31.2f)
    }

    @Test fun aVitroMultiplierAppliesOnceAfterThePageTokensResolve() {
        val theme = mapOf("vitro-font-scale" to "1.5x", "ha-font-size-m" to "28px")
        checkSizes(ctx(theme), 18f, 42f, 24f, 36f)
        val both = theme + mapOf("ha-font-size-scale" to "1.3", "ha-font-size-2xl" to "20px")
        checkSizes(ctx(both), 23.4f, 42f, 31.2f, 30f)
        checkSizes(ctx(both, mapOf("ha-card-header-font-size" to "19px")), 23.4f, 42f, 31.2f, 19f)
    }

    @Test fun everyPageTokenUsesItsOwnBasisAtBothScales() {
        val bases = listOf(10f, 12f, 14f, 16f, 20f, 24f, 28f, 32f, 40f)
        val vars = mapOf("ha-font-size-scale" to "1.3", "vitro-font-scale" to "1.5")
        val page = ctx(vars)
        assertEquals(bases.size, PageSize.entries.size)
        for ((size, base) in PageSize.entries.zip(bases)) {
            assertEquals(size.name, base * 1.3f * 1.5f, page.pageCssPx(size), 0.001f)
            val own = ctx(vars + (size.variable to "18px"))
            for ((other, normal) in PageSize.entries.zip(bases)) {
                val expected = if (other == size) 18f else normal * 1.3f
                assertEquals("$other with $size overridden", expected * 1.5f, own.pageCssPx(other), 0.001f)
                assertEquals("$other through scaledSp", own.pageCssPx(other), own.scaledSp(own.pageSize(other)), 0.001f)
            }
        }
    }

    @Test fun localLengthsCanReferToOtherPageTokensWithoutADoubleScale() {
        val theme = mapOf("ha-font-size-scale" to "1.3", "vitro-font-scale" to "1.5", "ha-font-size-m" to "28px")
        val c = ctx(theme, mapOf(
            "ha-font-size-s" to "calc(var(--ha-font-size-m) * 0.5)",
            "ha-font-size-l" to "calc(16px * var(--ha-font-size-scale))",
            "ha-font-size-2xl" to "2rem",
        ))
        checkSizes(c, 21f, 42f, 31.2f, 42f)
    }

    @Test fun rootBasedLengthsFollowOnlyVitrosExplicitScale() {
        val vars = mapOf("ha-font-size-scale" to "1.3", "ha-font-size-m" to "28px")
        for ((extra, want) in listOf(null to 1f, "bad" to 1f, "1.5x" to 1.5f, "5" to 2.2f, "0.5" to 0.7f)) {
            val page = ctx(if (extra == null) vars else vars + ("vitro-font-scale" to extra))
            assertEquals("0.8rem at $extra", 11.2f * want, page.scaledSp(page.fixedTextSize(11.2f)), 0.001f)
            assertEquals("M at $extra", 28f * want, page.pageCssPx(PageSize.M), 0.001f)
        }
    }

    @Test fun calculatedPageScaleMatchesLocalSizesAndHeaderActions() {
        for (scale in listOf("calc(1 + 0.3)", "calc(2 * calc(1.3 / 2))")) {
            val vars = mapOf("ha-font-size-scale" to scale)
            val page = ctx(vars)
            val local = ctx(vars, mapOf("ha-font-size-m" to "calc(14px * var(--ha-font-size-scale))"))
            assertEquals(18.2f, page.pageCssPx(PageSize.M), 0.001f)
            assertEquals(local.pageCssPx(PageSize.M), page.pageCssPx(PageSize.M), 0.001f)
            assertEquals(18.2f, page.theme.headerSize(false), 0.001f)
            assertEquals(26f, page.theme.headerSize(true), 0.001f)
            assertEquals(22f, ctx(vars + ("ha-font-size-xl" to "22px")).theme.headerSize(true), 0.001f)
        }
        for (bad in listOf("calc(2px)", "calc(2%)", "calc(1 / 0)", "calc(2 - 3)", "calc(2 + )")) {
            val page = ctx(mapOf("ha-font-size-scale" to bad))
            assertEquals(bad, 14f, page.pageCssPx(PageSize.M), 0f)
            assertEquals(bad, 20f, page.theme.headerSize(true), 0f)
        }
    }

    @Test fun missingOrInvalidScaleIsNeutralAndHugeTokensStayBounded() {
        for (bad in listOf("bad", "Infinity", "-2", "NaN")) {
            val page = ctx(mapOf("ha-font-size-scale" to bad))
            checkSizes(page, 12f, 14f, 16f, 24f)
        }
        val page = ctx(mapOf("ha-font-size-scale" to "1e35", "ha-font-size-s" to "0px"))
        assertEquals(0f, page.pageCssPx(PageSize.S), 0f)
        assertEquals(200f, page.pageCssPx(PageSize.XXXXXL), 0f)
    }

    @Test fun onlyTitlesTakeTheTitleFont() {
        val plain = ctx()
        assertSame(plain, plain.headerText())
        val own = ctx(mapOf("ha-card-header-font-family" to "monospace"))
        assertEquals("monospace", VitroFonts.familyOf(own.headerText().context))
        assertEquals(VitroFonts.familyOf(plain.context), VitroFonts.familyOf(own.context))
    }

    @Test fun aTilesLinesAreHasUntilAThemeSetsThem() {
        val ha = TileInfoStyle(ctx())
        assertEquals(listOf(14f, 500f, 22.4f, 0.1f / 14f), ha.primary.run { listOf(size, weight.toFloat(), line, spacingEm) })
        assertEquals(listOf(12f, 400f, 14.4f, 0.4f / 12f), ha.secondary.run { listOf(size, weight.toFloat(), line, spacingEm) })
        val vars = mapOf(
            "ha-tile-info-primary-font-size" to "20px", "ha-tile-info-primary-font-weight" to "bold", "ha-tile-info-primary-line-height" to "1.5",
            "ha-tile-info-primary-letter-spacing" to "-1px", "ha-tile-info-secondary-line-height" to "18px", "ha-tile-info-secondary-color" to "#00ff00",
        )
        val own = TileInfoStyle(ctx(vars))
        assertEquals(listOf(20f, 700f, 30f, -0.05f), own.primary.run { listOf(size, weight.toFloat(), line, spacingEm) })
        assertEquals(18f, own.secondary.line, 0.001f)
        assertEquals(0xFF00FF00.toInt(), own.secondary.color)
        // Mushroom's cards draw the same lines and don't read these.
        assertEquals(14f, TileInfoStyle(ctx(vars), own = false).primary.size, 0f)
    }

    @Test fun aTilesStateSitsUnderItsNameByTheThemesLines() {
        // GeckoView draws them as far apart in a row as in a column; the row's state was 5 px too low at 1.5x.
        val vars = mapOf(
            "ha-tile-info-primary-font-size" to "18px", "ha-tile-info-primary-line-height" to "1.3",
            "ha-tile-info-secondary-font-size" to "10px", "ha-tile-info-secondary-line-height" to "18px",
        )
        fun apart(vertical: Boolean, theme: Map<String, String>): Int {
            val ctx = ctx(theme)
            ctx.store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Lamp")))
            val tile = TileCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "light.a", "vertical": $vertical}""")))
            activity.setContentView(FrameLayout(activity).apply { addView(tile, FrameLayout.LayoutParams(486, FrameLayout.LayoutParams.WRAP_CONTENT)) })
            ShadowLooper.idleMainLooper()
            fun baseline(v: TextView) = v.top + v.baseline + v.translationY.roundToInt()
            return baseline(tile.stateView) - baseline(tile.titleView)
        }
        for (theme in listOf(emptyMap(), vars)) {
            val (row, column) = listOf(false, true).map { apart(it, theme) }
            assertTrue("$theme: $row in a row, $column in a column", abs(row - column) <= 1)
        }
        assertTrue("the theme's are closer", apart(false, vars) < apart(false, vars - "ha-tile-info-primary-line-height"))
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** [view] laid out 486 device px wide, and its text that reads [text]. */
    private fun shown(view: View, text: String): TextView {
        activity.setContentView(FrameLayout(activity).apply { addView(view, FrameLayout.LayoutParams(486, FrameLayout.LayoutParams.WRAP_CONTENT)) })
        ShadowLooper.idleMainLooper()
        return all(view).filterIsInstance<TextView>().first { it.text.toString() == text }
    }

    /** The dashboard's font scale is in HA's own sizes only: a theme's px are the px drawn, and HA's `0.1px` stays 0.1 px. */
    @Test fun aThemesPixelsStayThePixelsDrawnAtAnyFontScale() {
        for (scale in listOf(0.7f, 1f, 2f)) {
            val base = mapOf("vitro-font-scale" to "$scale")
            val dp = activity.resources.displayMetrics.density
            fun check(what: String, want: Float, px: Float) = assertEquals("$what at $scale", want, px / dp, 0.06f)
            HaDisplay.applyAreas(JSONArray("""[{"area_id": "hall", "name": "Hall"}]"""))
            fun area(theme: Map<String, String>) = shown(AreaCardView(ctx(base + theme), LovelaceParser.parseCard(JSONObject("""{"type": "area", "area": "hall"}"""))), "Hall")
            fun tile(theme: Map<String, String>): TextView {
                val ctx = ctx(base + theme)
                ctx.store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Hall")))
                return shown(TileCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "light.a"}"""))), "Hall")
            }
            val vars = mapOf("ha-tile-info-primary-font-size" to "20px", "ha-tile-info-primary-line-height" to "30px", "ha-tile-info-primary-letter-spacing" to "2px")
            for ((name, text) in listOf("area" to ::area, "tile" to ::tile)) {
                text(emptyMap()).let {
                    check("$name, HA's size", 14f * scale, it.textSize)
                    check("$name, HA's spacing", 0.1f, it.letterSpacing * it.textSize)
                }
                text(vars).let {
                    check("$name, the theme's size", 20f, it.textSize)
                    check("$name, the theme's spacing", 2f, it.letterSpacing * it.textSize)
                    assertEquals("$name, the theme's line at $scale", 30 * dp, it.height.toFloat(), 0.5f)
                }
                val em = text(vars + ("ha-tile-info-primary-letter-spacing" to "0.1em"))
                check("$name, a spacing in em", 2f, em.letterSpacing * em.textSize)
            }
            fun heading(theme: Map<String, String>) = HeadingCardView(ctx(base + theme), LovelaceParser.parseCard(JSONObject("""{"type": "heading", "heading": "Hall"}""")))
            val own = heading(emptyMap())
            check("HA's heading", 16f * scale, shown(own, "Hall").textSize)
            check("its row", maxOf(24f, 25.6f * scale), own.exactHeightPx)
            val themed = heading(mapOf("ha-heading-card-title-font-size" to "20px"))
            check("the theme's heading", 20f, shown(themed, "Hall").textSize)
            check("its row", 32f, themed.exactHeightPx)
            val none = heading(mapOf("ha-heading-card-title-font-size" to "0px"))
            check("a heading of no size", 0f, shown(none, "Hall").textSize)
            check("its row", 24f, none.exactHeightPx)
        }
    }

    @Test fun aMarkdownTitleFollowsTheFontATemplateSets() {
        val card = MarkdownCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "markdown", "title": "Notes", "content": "Text"}""")))
        val title = shown(card, "Notes")
        val own = title.typeface
        val mono = VitroFonts.typeface(ctx(mapOf("ha-card-header-font-family" to "monospace")).headerText().context, Inter.REGULAR, 24f)
        assertNotSame(own, mono)
        card.applyStyleCss("ha-card { --ha-card-header-font-family: monospace; }")
        assertSame("the font the template gives once it's rendered", mono, title.typeface)
        assertEquals("Notes", title.text.toString())
        card.applyStyleCss("ha-card { color: red; }")
        assertSame("the card's own again", own, title.typeface)
    }
}
