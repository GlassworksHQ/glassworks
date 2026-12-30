/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.PageHost
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.DashboardSummary
import org.json.JSONArray
import org.json.JSONObject

// What a page tells the app about its Home Assistant.

/** The user's [dashboards], as the web engine's port reports them. */
internal fun dashboardsMessage(dashboards: List<DashboardSummary>): JSONObject {
    val list = JSONArray()
    for (d in dashboards) list.put(JSONObject().put("url_path", d.urlPath).put("title", d.title))
    return JSONObject().put("type", "dashboards").put("json", list.toString())
}

/** What the Home Assistant at [home] calls the panel's own device, out of the [devices] the cards' names come from, for its Manage page (#5463). */
internal fun PageHost.tellOwnDevice(devices: JSONArray, home: String) {
    val own = (0 until devices.length()).mapNotNull(devices::optJSONObject).singleOrNull(::isAssistDevice)
    onOwnDevice(own?.let(HaDisplay::deviceNameOf), home)
}
