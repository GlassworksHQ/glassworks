/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Application
import android.graphics.drawable.GradientDrawable
import android.widget.TextView
import dev.glassworks.brand.Tokens
import dev.glassworks.shard.ButtonKind
import dev.glassworks.shard.ShardTheme
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
class PanelShardThemeTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val glass = Glass(app)
    private val theme: ShardTheme = PanelShardTheme(app)

    @Test fun thePaletteAndCardMatchThePanel() {
        assertEquals(Tokens.Screen.fg.argb, theme.textPrimary)
        assertEquals(Tokens.Screen.muted.argb, theme.textSecondary)
        assertEquals(Tokens.Screen.bg.argb, theme.surface)
        assertEquals(Tokens.SKY.argb, theme.accent)
        assertEquals(Tokens.GREEN.argb, theme.positive)
        assertEquals(Tokens.ROSE.argb, theme.negative)
        assertEquals(glass.surface(24f).cornerRadius, theme.cornerRadiusPx, 0f)
    }

    @Test fun typeAndLabelsUseTheSameInterWeightsAndOpticalSizes() {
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

    @Test fun eachActionUsesAPanelPillAtItsNaturalHeight() {
        fun fill(view: TextView) = (view.background as GradientDrawable).color!!.defaultColor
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
            assertEquals(if (kind == ButtonKind.QUIET) Glass.TX else Glass.BG, button.currentTextColor)
            assertTrue(button.isClickable && button.isFocusable)
        }
    }
}
