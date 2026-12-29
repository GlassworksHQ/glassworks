/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.showRelativeOr

/** One stable ticker per January line. A row without a configured line still uses its domain's secondary text. */
internal class ContentLine(private val ctx: VitroCardContext, private val content: EntityContent?) {
    val visible get() = content != null

    private val timed: (EntityState, Long) -> String? = { state, now ->
        content?.display(state, now, ctx.haConfig())?.takeIf { it.tickMs != null }?.text
    }

    fun bind(view: TextView, state: EntityState?, paused: Boolean = false) {
        val display = state?.let { content?.display(it, ctx.now(), ctx.haConfig()) }
        ctx.showRelativeOr(view, state.takeIf { !paused && display?.tickMs != null }, display?.text.orEmpty().orNoLine(), timed)
    }

    fun stop(view: TextView) = ctx.showRelativeOr(view, null, view.text.toString(), timed)

    companion object {
        fun row(ctx: VitroCardContext, row: EntityRowConfig): ContentLine? {
            val raw = row.raw ?: return null
            if (row.isCustom || (!raw.has("secondary") && !raw.has("secondary_info"))) return null
            if (!HaRelease.hasReported(HaChange.TILE_CONTENT, ctx.haConfig())) return null
            return ContentLine(ctx, EntityContent.rowSecondary(raw))
        }
    }
}
