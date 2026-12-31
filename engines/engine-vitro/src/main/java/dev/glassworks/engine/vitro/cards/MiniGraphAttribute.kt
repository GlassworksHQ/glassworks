/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import org.json.JSONArray
import org.json.JSONObject

/** main.js:272–285. The live store has maps and lists, history has JSON objects and arrays.
 * Keep a missing property (undefined) distinct from an explicit null (Number(null) is zero). */
internal class MiniGraphAttribute(path: String) {
    private val keys = path.split('.')

    fun read(root: Any?): Any? {
        var value = root
        for (key in keys) {
            // res && res[key] stops at the first falsy value.
            value = when (val v = value) {
                null, JSONObject.NULL, false, "" -> return v
                is Map<*, *> -> if (v.containsKey(key)) v[key] ?: JSONObject.NULL else null
                is JSONObject -> v.opt(key)
                is List<*> -> if (key == "length") v.size else index(key, v.size)?.let { v[it] ?: JSONObject.NULL }
                is JSONArray -> if (key == "length") v.length() else index(key, v.length())?.let { v.opt(it) }
                is String -> if (key == "length") v.length else index(key, v.length)?.let { v[it].toString() }
                is Number -> if (v.toDouble() == 0.0) return v else null
                else -> null
            }
        }
        return value
    }

    private fun index(key: String, size: Int) = key.toIntOrNull()?.takeIf { it in 0 until size && it.toString() == key }
}

/** Array.toString joins with commas. The array itself never matches a string entry in state_map. */
internal fun miniGraphArrayText(value: Any?): String? =
    if (value is List<*> || value is JSONArray) BarCardModel.Js.lit(value) else null
