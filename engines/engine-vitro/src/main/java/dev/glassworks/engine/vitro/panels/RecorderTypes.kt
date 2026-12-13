/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.panels

import org.json.JSONArray

internal class RecorderTypes(states: JSONArray) {
    data class Row(val key: String, val label: String, val expandable: Boolean = false, val last: Boolean = false)
    fun rows(search: String, expanded: Set<String>, label: (String) -> String): List<Row> = emptyList()
    fun toggle(value: List<String>, key: String): List<String> = value
}
