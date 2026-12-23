/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.model.text
import org.json.JSONObject

/** card-mod 4.2.1's `panel` variable for a dashboard's view (`_current_panel_state`, helpers/panel.ts). */
internal object CardModPanel {
    /** [path] is the dashboard's in the address, [panel] what Home Assistant's `get_panels` says of it, [narrow] a window of 870 px or less. */
    fun of(path: String, panel: JSONObject?, view: ViewConfig?, index: Int, narrow: Boolean): JSONObject {
        fun text(key: String) = (panel?.opt(key) as? String).orEmpty()
        val title = HaText.ui(if (path == "lovelace") "panel.states" else "panel.${text("title")}").ifEmpty { text("title") }
        // The config's own: [ViewConfig.title] numbers a view without one.
        val viewTitle = view?.raw?.text("title").orEmpty()
        val viewPath = view?.path?.takeIf { it.isNotEmpty() } ?: "$index"
        return JSONObject()
            .put("title", listOf(title, viewTitle).filter { it.isNotEmpty() }.joinToString(" - "))
            .put("fullUrlPath", listOf(path, viewPath).filter { it.isNotEmpty() }.joinToString("/"))
            .put("panelTitle", title)
            .put("panelUrlPath", path)
            .put("panelComponentName", text("component_name"))
            .put("panelIcon", text("icon"))
            .put("panelNarrow", narrow)
            .put("panelRequireAdmin", panel?.optBoolean("require_admin") == true)
            .put("viewTitle", viewTitle)
            .put("viewUrlPath", viewPath)
            .put("viewNarrow", narrow)
    }
}
