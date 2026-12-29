/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import org.json.JSONArray
import org.json.JSONObject

/** Home's or Security's `security` system data for one dashboard generation. Accessed under the generation lock. */
internal class HomeSecurityData {
    private var seen: Any? = null
    private var saved: JSONObject? = null

    /** As in ha-panel-home, compare `value || {}` by content. The first answer seeds the current read. */
    fun changed(value: Any?): Boolean {
        val effective = value.takeUnless { it == null || it == JSONObject.NULL || it == false || it == "" || it == 0 } ?: JSONObject()
        val now = canonical(effective)
        if (seen == now) return false
        val hadValue = seen != null
        seen = now
        saved = effective as? JSONObject
        return hadValue
    }

    /** Keep a value already sent by the subscription. Otherwise a later event must regenerate the empty result. */
    fun readFailed(): JSONObject {
        if (seen == null) changed(JSONObject())
        return saved ?: JSONObject()
    }
}

/** [v] compared by content: objects as maps (no key order), lists as lists, numbers by value. */
internal fun canonical(v: Any?): Any? = when (v) {
    is JSONObject -> v.keys().asSequence().toList().associateWith { canonical(v.opt(it)) }
    is JSONArray -> (0 until v.length()).map { canonical(v.opt(it)) }
    JSONObject.NULL -> null
    is Number -> v.toDouble()
    else -> v
}
