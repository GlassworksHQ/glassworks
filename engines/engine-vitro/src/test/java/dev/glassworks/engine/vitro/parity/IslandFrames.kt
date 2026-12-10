/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * What a card's island pages said of their layout and what Vitro showed them in, at the capture, for its failure line
 * (#1721). Twice on CI, a w150 mini-media-player island's page reported HA's layout (its card 150 CSS px, its info
 * 12.7) while Vitro's screenshot showed a wider one: a frame the island's surface served from before, or a card held at
 * another width. This line tells them apart on the next hit:
 *
 * - **page**: the page's own report (the parity extension's island report, the screen's islands.json): the card's
 *   width and its info's (mini-media-player), the mount's width and the width style the overflow answer gave it (px: held
 *   until the panel's view comes; calc: following the view), the viewport's width, and how many animation frames the
 *   page made, the last how long before its report, and how old the report was at the capture (device.mjs's `age`). A
 *   page whose frames stopped long before its report drew nothing after its layout changed; a report much older than
 *   the screen's reports come (every 2 s at most) is from a page that stopped reporting: it says nothing of the capture.
 * - **Vitro**: the island's view and its page's view at the capture (VitroDump's `islandViews`), CSS px, and how far
 *   the page's view reaches past the island.
 */
internal object IslandFrames {
    /** One line for [slots] (a card's Vitro slots, VitroDump's), from [states] (islands.json by island id); null for none. */
    fun line(slots: List<JSONObject>, states: JSONObject?, density: Float): String? {
        val parts = slots.filter { it.optBoolean("island") }.flatMap { s ->
            val ids = s.optJSONArray("islandIds") ?: return@flatMap emptyList()
            val views = s.optJSONArray("islandViews")
            (0 until ids.length()).map { k -> island(ids.optString(k), states?.optJSONObject(ids.optString(k)), views?.optJSONObject(k), density) }
        }
        return parts.joinToString("; ").ifEmpty { null }
    }

    /**
     * Why a card's islands make its capture a moment, not its look: its screen's island wait ended before they went
     * still (DeviceParityRun's `islands.outcome`, "in, still changing after …" or "out of time"). A page whose width
     * hadn't settled then draws whatever layout it was in (#1721: CI's 150 px mini-media-player laid out at 165), so
     * an island card there is reported, not judged; null when its islands went still, or it has none.
     */
    fun unsettled(slots: List<JSONObject>, vitro: JSONObject): String? {
        if (slots.none { it.optBoolean("island") }) return null
        val outcome = vitro.optJSONObject("islands")?.optString("outcome").orEmpty()
        return "its screen's islands never went still (${outcome})".takeIf { outcome.startsWith("in, still changing") || outcome.startsWith("out of time") }
    }

    private fun island(id: String, state: JSONObject?, view: JSONObject?, density: Float): String {
        val page = state?.let { st ->
            listOfNotNull(
                st.optJSONArray("media")?.optJSONObject(0)?.let { m -> "card ${num(m, "w")}, info ${num(m, "info")}" },
                st.optJSONObject("mount")?.let { m -> "mount ${num(m, "w")} (${m.optString("style").ifEmpty { "no width" }}) in ${num(m, "view")}" },
                st.takeIf { it.has("frames") }?.let { "${it.optInt("frames")} frames, the last ${it.optLong("sinceFrame")} ms before its report" },
                st.takeIf { it.has("age") }?.let { "the report ${it.optLong("age")} ms old at the capture" },
                st.takeIf { it.has("mountChanges") }?.let { "its mount's width changed ${it.optInt("mountChanges")} times" },
            ).joinToString(", ").ifEmpty { "no layout reported" }
        } ?: "no report"
        val vitro = view?.let { v ->
            fun css(px: Int) = if (px < 0) "none" else (px / density).roundToInt().toString()
            "island ${css(v.optInt("w", -1))}, its page's view ${css(v.optInt("page", -1))} (reach ${css(v.optInt("reach", 0))})"
        } ?: "no views"
        return "${id.take(9)}: page $page; Vitro $vitro"
    }

    private fun num(o: JSONObject, key: String): String = if (o.isNull(key) || !o.has(key)) "?" else o.optDouble(key).let {
        if (it == it.roundToInt().toDouble()) it.roundToInt().toString() else it.toString()
    }
}
