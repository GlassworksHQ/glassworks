/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.model.DashboardConfig

/**
 * Tracks HA's no-config default view ([GeneratedDashboards.defaultConfig]) while shown, redelivering it when
 * [HaText.version] changes on a language switch (#5483). Callers synchronize under `GeneratedDashboards.lock`.
 */
internal class DefaultDashboardRefresh {
    private var shown: Shown? = null

    private class Shown(
        var version: Long,
        val stillShown: () -> Boolean,
        val deliver: (DashboardConfig) -> Unit,
    )

    fun show(stillShown: () -> Boolean, deliver: (DashboardConfig) -> Unit) {
        shown = Shown(HaText.version, stillShown, deliver)
    }

    fun clear(): Boolean = (shown != null).also { shown = null }

    fun takeRefresh(): ((DashboardConfig) -> Unit)? {
        val current = shown ?: return null
        val next = HaText.version
        if (next == current.version || !current.stillShown()) return null
        current.version = next
        return current.deliver
    }
}
