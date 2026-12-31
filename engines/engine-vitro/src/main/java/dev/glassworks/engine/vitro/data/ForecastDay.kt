/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * One entry of a `weather/subscribe_forecast` list: `datetime`, `condition`, high/low temperature and precipitation,
 * and a twice-daily/hourly entry's `is_daytime` (null when the entry has none).
 */
data class ForecastDay(
    val datetime: String,
    val condition: String?,
    val temperature: Double?,
    val templow: Double?,
    val precipitation: Double?,
    val precipitationProbability: Double?,
    val isDaytime: Boolean? = null,
    val isDaytimeNull: Boolean = false,
) {
    companion object {
        fun parse(o: JSONObject): ForecastDay = ForecastDay(
            datetime = if (o.isNull("datetime")) "" else o.optString("datetime", ""),
            condition = if (o.isNull("condition")) null else o.optString("condition", "").ifEmpty { null },
            temperature = o.optNumber("temperature"),
            templow = o.optNumber("templow"),
            precipitation = o.optNumber("precipitation"),
            precipitationProbability = o.optNumber("precipitation_probability"),
            isDaytime = if (o.has("is_daytime") && !o.isNull("is_daytime")) o.optBoolean("is_daytime") else null,
            isDaytimeNull = o.has("is_daytime") && o.isNull("is_daytime"),
        )

        fun parse(m: Map<*, *>): ForecastDay = ForecastDay(
            datetime = m["datetime"]?.toString().orEmpty(),
            condition = m["condition"]?.toString()?.ifEmpty { null },
            temperature = m.optNumber("temperature"),
            templow = m.optNumber("templow"),
            precipitation = m.optNumber("precipitation"),
            precipitationProbability = m.optNumber("precipitation_probability"),
            isDaytime = m["is_daytime"] as? Boolean,
            isDaytimeNull = m.containsKey("is_daytime") && m["is_daytime"] == null,
        )

        fun parseList(arr: JSONArray?): List<ForecastDay> {
            if (arr == null) return emptyList()
            return (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(::parse) }
        }

        /**
         * Parses a weather entity's legacy `forecast` attribute: either the `List<Map<*, *>>` that [EntityStore]
         * unwraps from incoming HA state JSON, or a raw `JSONArray`. Returns null when [value] is neither.
         */
        fun parseAttribute(value: Any?): List<ForecastDay>? = when (value) {
            is JSONArray -> parseList(value)
            is List<*> -> value.mapNotNull { item ->
                when (item) {
                    is JSONObject -> parse(item)
                    is Map<*, *> -> parse(item)
                    else -> null
                }
            }
            else -> null
        }

        private fun JSONObject.optNumber(key: String): Double? =
            if (has(key) && !isNull(key)) optDouble(key).takeIf { it.isFinite() } else null

        private fun Map<*, *>.optNumber(key: String): Double? = when (val v = this[key]) {
            is Number -> v.toDouble().takeIf { it.isFinite() }
            is String -> v.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
            else -> null
        }
    }
}
