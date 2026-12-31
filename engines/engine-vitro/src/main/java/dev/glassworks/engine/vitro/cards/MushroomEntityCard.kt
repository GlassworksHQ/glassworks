/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext

/**
 * Native `custom:mushroom-entity-card` (Mushroom 5.3.0, `src/cards/entity-card/entity-card.ts`) in the looks
 * [TileCardView] doesn't draw ([mushroomOnTile]): a picture or no icon, or another line than the name first.
 */
class MushroomEntityCardView(ctx: VitroCardContext, config: CardConfig) : MushroomShellCardView(ctx, config) {
    /** Any entity may be a timestamp, a button or a scene, whose state is a relative time that ticks (`utils/info.ts`). */
    override val plainInfos: Boolean get() = false

    init {
        start()
    }

    override fun render(s: EntityState?) {
        val icon = MdiIcons.resolveIconName(null, s)
        val color = mushroomIconColor(config.type, config.raw, s, ctx)
        if (color != null) setShape(icon, color, true) else setShapeDisabled(icon)
        setSecondary(s?.let { mushroomStateLine(config.type, it) } ?: "…")
    }
}
