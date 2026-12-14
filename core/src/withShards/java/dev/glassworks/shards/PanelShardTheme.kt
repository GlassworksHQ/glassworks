/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.content.Context
import dev.glassworks.shard.ButtonKind
import dev.glassworks.shard.ShardTheme
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter

/** The same type, card and controls as the panel. No views or activity references kept. */
internal class PanelShardTheme(private val panel: Context) : ShardTheme {
    override val regular get() = Inter.typeface(panel, Inter.REGULAR, BODY_SP)
    override val medium get() = Inter.typeface(panel, Inter.MEDIUM, Glass.BUTTON_SP)
    override val bold get() = Inter.typeface(panel, Inter.BOLD, TITLE_SP)
    override val textPrimary get() = Glass.TX
    override val textSecondary get() = Glass.MU
    override val surface get() = Glass.BG
    override val accent get() = Glass.SKY
    override val positive get() = Glass.GREEN
    override val negative get() = Glass.ROSE
    override val cornerRadiusPx get() = CARD_RADIUS_DP * panel.resources.displayMetrics.density

    // Glass pills size to the font and padding. Measure one so font scaling and rounding agree too.
    override val buttonHeightPx get() = Glass(panel).primary("").apply { measure(0, 0) }.measuredHeight

    override fun title(context: Context, text: String) = Glass(context).heading(TITLE_SP).also { it.text = text }
    override fun body(context: Context, text: String) = Glass(context).text(BODY_SP, textSecondary).also { it.text = text }

    override fun button(context: Context, text: String, kind: ButtonKind) = with(Glass(context)) {
        when (kind) {
            ButtonKind.PRIMARY -> primary(text)
            ButtonKind.POSITIVE -> action(text, positive)
            ButtonKind.NEGATIVE -> action(text, negative)
            ButtonKind.QUIET -> ghost(text)
        }
    }

    companion object {
        const val CARD_RADIUS_DP = 24f
        private const val TITLE_SP = 26f
        private const val BODY_SP = 19f
    }
}
