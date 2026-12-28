/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.content.Context
import android.graphics.Color
import android.widget.TextView
import dev.glassworks.KioskPrefs
import dev.glassworks.shard.ButtonKind
import dev.glassworks.shard.ShardTheme
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.OverlayLook

/** The same type, card and controls as overlays over the dashboard. No views or activity references kept. */
internal class PanelShardTheme(
    private val panel: Context,
    private val pick: () -> Themes.Pick = { KioskPrefs(panel).overlayPick },
) : ShardTheme {
    private fun look() = OverlayLook(pick().palette)

    override val regular get() = Inter.typeface(panel, Inter.REGULAR, BODY_SP)
    override val medium get() = Inter.typeface(panel, Inter.MEDIUM, Glass.BUTTON_SP)
    override val bold get() = Inter.typeface(panel, Inter.BOLD, TITLE_SP)
    override val textPrimary get() = look().glassInk
    override val textSecondary get() = look().colors.mu
    override val surface get() = look().glass
    override val accent get() = look().glassAccent
    override val positive get() = if (look().light) DEEP_GREEN else Glass.GREEN
    override val negative get() = if (look().light) DEEP_ROSE else Glass.ROSE
    override val cornerRadiusPx get() = CARD_RADIUS_DP * panel.resources.displayMetrics.density

    // Glass pills size to the font and padding. Measure one so font scaling and rounding agree too.
    override val buttonHeightPx get() = Glass(panel, look().colors).primary("").apply { measure(0, 0) }.measuredHeight

    override fun title(context: Context, text: String) = Glass(context, look().colors).heading(TITLE_SP).also { it.text = text }
    override fun body(context: Context, text: String) = Glass(context, look().colors).text(BODY_SP, textSecondary).also { it.text = text }

    override fun button(context: Context, text: String, kind: ButtonKind): TextView {
        val l = look()
        return with(Glass(context, l.colors)) {
            when (kind) {
                ButtonKind.PRIMARY -> primary(text)
                ButtonKind.POSITIVE -> action(text, if (l.light) DEEP_GREEN else Glass.GREEN).also { if (l.light) it.setTextColor(Color.WHITE) }
                ButtonKind.NEGATIVE -> action(text, if (l.light) DEEP_ROSE else Glass.ROSE).also { if (l.light) it.setTextColor(Color.WHITE) }
                ButtonKind.QUIET -> ghost(text)
            }
        }
    }

    companion object {
        const val CARD_RADIUS_DP = 24f
        private const val TITLE_SP = 26f
        private const val BODY_SP = 19f
        /** Light-mode green and rose pills with white ink (>= 4.69:1 contrast). */
        internal const val DEEP_GREEN = 0xff15803d.toInt()
        internal const val DEEP_ROSE = 0xffe11d48.toInt()
    }
}
