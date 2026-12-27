/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.HomeAccess
import dev.glassworks.engine.vitro.model.HomeDashboardStrategy

/** A room retained from an earlier visit has no interactive view until this visit confirms the same account. */
internal class HomeRoomGate(private val view: VitroView) {
    private var held: DashboardConfig? = null
    private var path: String? = null

    fun clear() {
        held = null
        path = null
    }

    fun check(access: HomeAccess) {
        val config = view.dashboard ?: held ?: return
        val expected = config.homeAccess ?: return
        val selected = config.views.getOrNull(view.currentViewIndex)?.path
        if (expected == access) {
            if (held === config) view.setDashboard(config, path)
        } else if (view.dashboard != null && expected.admin) {
            held = config
            path = selected
            view.discardAdminHome()
            // HA ships its generic “Loading…” label with the Energy cards.
            view.showStatus(HaText.ui("ui.panel.lovelace.cards.energy.loading"))
        }
    }

    fun headerAllowed(): Boolean {
        if (view.drawnDashboard() != HomeDashboardStrategy.PANEL) return true
        val config = view.dashboard ?: return false
        val account = config.homeAccess ?: return true
        val room = config.views.getOrNull(view.currentViewIndex)?.path?.startsWith("areas-") == true
        return account.admin && account == view.session?.homeAccess?.invoke() && (!room || view.session?.areaAdmin?.invoke() == true)
    }

    fun allows(action: HeaderAction?, access: HomeAccess?): Boolean {
        if (action != HeaderAction.EDIT_AREA && action != HeaderAction.ADD && action !in HeaderActions.addItems) return true
        return access?.admin == true && access == view.dashboard?.homeAccess && headerAllowed()
    }
}
