/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import dev.glassworks.engine.vitro.cards.HaBrandPictures
import dev.glassworks.engine.vitro.model.HaStringCompare
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** ha-filter-integrations.ts: only user-facing integrations. The saved key is the manifest domain. */
internal class RecorderIntegrations(manifests: JSONArray, titles: JSONObject?, locale: Locale) : RecorderOptions {
    private val entries = buildList {
        for (i in 0 until manifests.length()) {
            val item = manifests.optJSONObject(i) ?: continue
            val domain = item.opt("domain") as? String ?: continue
            if (!HaBrandPictures.INTEGRATION_DOMAIN.matches(domain)) continue
            when (item.optString("integration_type")) {
                "entity", "system", "hardware" -> continue
            }
            val name = (titles?.opt("component.$domain.title") as? String)?.takeIf { it.isNotEmpty() }
                ?: (item.opt("name") as? String)?.takeIf { it.isNotEmpty() } ?: domain
            add(RecorderOption(domain, name))
        }
    }.sortedWith(compareBy(HaStringCompare(locale)) { it.label })

    override fun rows(search: String, expanded: Set<String>): List<RecorderOption> {
        val term = search.lowercase()
        return entries.filter { it.key.lowercase().contains(term) || it.label.lowercase().contains(term) }
    }
}
