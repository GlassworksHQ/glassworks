/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.content.Context
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.web.HaPageData

/**
 * The island server's port between app starts, in the app's preferences: the islands keep one origin, and the
 * storage their cards keep there (#881). Before Vitro has seen the [app], nothing is kept (a new port).
 */
internal class IslandPort(private val app: () -> Context?) : VitroIslandServer.PortMemory {
    private fun prefs() = app()?.getSharedPreferences(HaPageData.ISLAND_PREFS, Context.MODE_PRIVATE) // the factory reset clears it
    override fun load(): Int = prefs()?.getInt(PORT, 0) ?: 0
    override fun save(port: Int) { prefs()?.edit()?.putInt(PORT, port)?.apply() }

    private companion object {
        const val PORT = "port"
    }
}
