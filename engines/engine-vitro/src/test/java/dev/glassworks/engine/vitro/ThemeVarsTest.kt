/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.TileInfoStyle
import dev.glassworks.engine.vitro.cards.cssVar
import dev.glassworks.engine.vitro.cards.cssVarColor
import dev.glassworks.engine.vitro.cards.cssVarFontSize
import dev.glassworks.engine.vitro.cards.headerText
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import org.json.JSONObject
import org.junit.Assert.assertEquals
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

    @Test fun aCardModBeatsTheThemeAndMayNameEithersVariables() {
        val theme = mapOf("ha-slider-thumb-color" to "#ff0000", "my-green" to "#00ff00")
        assertEquals(0xFFFF0000.toInt(), ctx(theme).cssVarColor("ha-slider-thumb-color"))
        assertEquals(0xFF00FF00.toInt(), ctx(theme, mapOf("ha-slider-thumb-color" to "var(--my-green)")).cssVarColor("ha-slider-thumb-color"))
        assertEquals("a theme may name one of HA's own", "16px", ctx(mapOf("x" to "var(--ha-space-4)")).cssVar("x"))
        assertNull(ctx(theme).cssVarColor("ha-heading-card-title-color"))
        for (word in listOf("inherit", "initial", "unset", "Inherit", " ")) assertNull(word, ctx(mapOf("x" to word)).cssVar("x"))
    }

    @Test fun aFontSizeIsWhatTheThemeSaysWhateverTheFontScale() {
        for ((value, want) in listOf("20px" to 20f, "1.5em" to 21f, "150%" to 21f, "calc(10px * 2)" to 20f, "calc(var(--ha-font-size-m) * 2)" to 28f)) {
            assertEquals(value, want, ctx(mapOf("s" to value)).cssVarFontSize("s")!!, 0.01f)
        }
        val scaled = ctx(mapOf("s" to "20px", "ha-font-size-m" to "28px"))
        assertEquals(2f, scaled.theme.fontScale, 0.001f)
        assertEquals(20f, scaled.scaledSp(scaled.cssVarFontSize("s")!!), 0.01f)
        for (bad in listOf("big", "-4px", "0px", "red")) assertNull(bad, ctx(mapOf("s" to bad)).cssVarFontSize("s"))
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
}
