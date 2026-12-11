/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityState

/**
 * A scene's dialog (#1894): HA lists `scene` among the domains with a dialog of their own but has no more-info-scene,
 * so `ha-more-info-info` draws its `state-card-scene` row (Activate, [MoreInfoStateCard]) in `.content`, 16 px over
 * what follows, and no history; then more-info-content's members ([withMembersSection]).
 */
internal object MoreInfoScenePresenter : MoreInfoPresenter {
    override val domains: Set<String> = setOf("scene")
    override val padding = MoreInfoPadding.CONTENT

    override fun mount(host: MoreInfoHost, entityId: String, initial: EntityState?): MoreInfoBinding {
        val card = MoreInfoStateCard(host.ctx, entityId)
        host.body.addView(card, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = host.ctx.px(16f) })
        return MoreInfoBinding { s -> card.bind(s) }
    }
}
