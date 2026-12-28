/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Application
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.widget.TextView
import dev.glassworks.KioskPrefs
import dev.glassworks.brand.Tokens
import dev.glassworks.shard.ButtonKind
import dev.glassworks.shard.ShardTheme
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.OverlayLook
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
class PanelShardThemeTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val theme: ShardTheme get() = PanelShardTheme(app)

    @Before fun clean() {
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
    }

    @Test fun withNothingSavedItUsesNeutralGrayThenMatchesHomeAssistant() {
        val neutral = OverlayLook(Themes.HA_NEUTRAL_DARK)
        assertEquals(neutral.glassInk, theme.textPrimary)
        assertEquals(neutral.colors.mu, theme.textSecondary)
        assertEquals(neutral.glass, theme.surface)
        assertEquals(neutral.glassAccent, theme.accent)
        assertEquals(Tokens.GREEN.argb, theme.positive)
        assertEquals(Tokens.ROSE.argb, theme.negative)
        assertEquals(Glass(app).surface(24f).cornerRadius, theme.cornerRadiusPx, 0f)

        val lake = Themes.Palette(0xfff5ae5c.toInt(), 0xfff5ae5c.toInt(), 0xff08161e.toInt())
        KioskPrefs(app).haColors = lake
        val lakeLook = OverlayLook(lake)
        assertEquals(lakeLook.glass, theme.surface)
        assertEquals(lakeLook.glassAccent, theme.accent)

        val haLight = Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), 0xfffafafa.toInt())
        KioskPrefs(app).haColors = haLight
        val lightLook = OverlayLook(haLight)
        assertEquals(lightLook.glass, theme.surface)
        assertEquals(Themes.INK_DARK, theme.textPrimary)
        assertEquals(PanelShardTheme.DEEP_GREEN, theme.positive)
        assertEquals(PanelShardTheme.DEEP_ROSE, theme.negative)
        assertTrue(Themes.contrast(Color.WHITE, theme.positive) >= 4.5)
        assertTrue(Themes.contrast(Color.WHITE, theme.negative) >= 4.5)
    }

    @Test fun typeAndLabelsUseTheSameInterWeightsAndOpticalSizes() {
        val glass = Glass(app, OverlayLook(KioskPrefs(app).overlayPick.palette).colors)
        assertSame(Inter.typeface(app, Inter.REGULAR, 19f), theme.regular)
        assertSame(Inter.typeface(app, Inter.MEDIUM, 16f), theme.medium)
        assertSame(Inter.typeface(app, Inter.BOLD, 26f), theme.bold)
        val title = theme.title(app, "Title")
        val heading = glass.heading(26f)
        assertSame(heading.typeface, title.typeface)
        assertEquals(heading.textSize, title.textSize, 0f)
        assertEquals(theme.textPrimary, title.currentTextColor)
        val body = theme.body(app, "Details")
        assertSame(theme.regular, body.typeface)
        assertEquals(theme.textSecondary, body.currentTextColor)
        assertEquals("Details", body.text)
    }

    @Test fun eachActionUsesAPanelPillAtItsNaturalHeightInDarkAndLight() {
        fun fill(view: TextView) = (view.background as GradientDrawable).color!!.defaultColor
        for (ha in listOf(null, Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), 0xfffafafa.toInt()))) {
            KioskPrefs(app).haColors = ha
            val look = OverlayLook(KioskPrefs(app).overlayPick.palette)
            val glass = Glass(app, look.colors)
            val primary = glass.primary("Action").apply { measure(0, 0) }
            assertTrue(primary.measuredHeight > 0)
            assertEquals(primary.measuredHeight, theme.buttonHeightPx)
            val fills = mapOf(
                ButtonKind.PRIMARY to fill(primary), ButtonKind.QUIET to fill(glass.ghost("Action")),
                ButtonKind.POSITIVE to theme.positive, ButtonKind.NEGATIVE to theme.negative,
            )
            for (kind in ButtonKind.entries) {
                val button = theme.button(app, "Action", kind)
                button.measure(0, 0)
                assertEquals("Action", button.text)
                assertSame(theme.medium, button.typeface)
                assertEquals(theme.buttonHeightPx, button.measuredHeight)
                assertEquals(fills.getValue(kind), fill(button))
                val expectedInk = when {
                    kind == ButtonKind.QUIET -> look.glassInk
                    look.light && (kind == ButtonKind.POSITIVE || kind == ButtonKind.NEGATIVE) -> Color.WHITE
                    else -> look.glass
                }
                assertEquals(expectedInk, button.currentTextColor)
                assertTrue(button.isClickable && button.isFocusable)
            }
        }
    }
}
