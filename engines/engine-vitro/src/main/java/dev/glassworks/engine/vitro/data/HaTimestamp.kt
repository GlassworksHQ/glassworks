/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import org.json.JSONObject

/**
 * HA's `<hui-timestamp-display capitalize>` (frontend 20261125.5) and the `time_format` it takes: `relative` ("In 3
 * hours"), `total` ("3 days"), `date`, `time` or `datetime`, alone or as `{type, style}` with a `short` or `long` style.
 */
object HaTimestamp {
    /** Between a format's type and its style, where a config gives both. */
    private const val STYLED = '\n'

    /** A config's `time_format` as one text, null for none; an empty one is none too (`timeFormat || …`). */
    fun format(raw: Any?): String? = when (raw) {
        null, JSONObject.NULL, "", false -> null
        is JSONObject -> raw.opt("type").toString() + (raw.opt("style") as? String)?.ifEmpty { null }?.let { STYLED + it }.orEmpty()
        else -> raw.toString()
    }

    private fun type(format: String) = format.substringBefore(STYLED)

    /** Whether the text goes on by itself, each second. */
    fun counts(format: String): Boolean = type(format).let { it == "relative" || it == "total" }

    /** [ms] in [format], counted from [nowMs]; HA's "Invalid display format" for one it doesn't know. */
    fun text(ms: Long, format: String, nowMs: Long): String {
        val style = format.substringAfter(STYLED, "")
        return when (type(format)) {
            "relative" -> HaFormat.capitalize(HaFormat.relativeTime(ms, nowMs, style = style.ifEmpty { "long" }))
            "total" -> HaFormat.capitalize(HaFormat.relativeTime(nowMs, ms, includeTense = false, style = style.ifEmpty { "long" }))
            // Each has one style besides its own, and takes the other as none.
            "date" -> if (style == "short") HaFormat.formatDateNumeric(ms) else HaFormat.formatDate(ms)
            "time" -> if (style == "long") HaFormat.formatTimeWithSeconds(ms) else HaFormat.formatTime(ms)
            "datetime" -> if (style == "short") HaFormat.formatDateTimeNumeric(ms) else HaFormat.formatDateTime(ms)
            else -> HaText.ui("ui.panel.lovelace.components.timestamp-display.invalid_format").ifEmpty { "Invalid display format" }
        }
    }
}
