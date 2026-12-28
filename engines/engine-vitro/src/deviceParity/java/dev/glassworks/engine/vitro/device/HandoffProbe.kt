/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.net.Uri
import org.json.JSONObject
import kotlin.math.roundToInt

/** The passive tab never dispatches hass-more-info, so time the wait from Vitro's request on Android. */
internal class HandoffWait(requestedAt: Long, timeoutMs: Long) {
    val deadline = requestedAt + minOf(timeoutMs, ScreenReadiness.DIALOG_MISSING_MS)

    fun failure(now: Long, slots: Int?, nativeSheet: () -> Boolean): String? {
        if (slots == 1 || now < deadline) return null
        // A native sheet may be temporary while Vitro learns the entity's capabilities.
        return if (nativeSheet()) "Vitro didn't hand More Info to Home Assistant"
        else "Home Assistant's More Info dialog never appeared in the hand-off"
    }
}

/** The test extension stores the control endpoint in sessionStorage, which a newly opened tab cannot inherit. */
internal class HandoffProbe(private val batch: JSONObject, private val control: String) {
    fun tag(url: String): String {
        val page = Uri.parse(url)
        val dashboard = Uri.parse(batch.getString("harnessUrl"))
        if (page.scheme != dashboard.scheme || page.encodedAuthority != dashboard.encodedAuthority ||
            page.encodedPath != dashboard.encodedPath || page.getQueryParameter("more-info-entity-id") != batch.getString("moreInfo")
        ) return url
        return page.buildUpon()
            .appendQueryParameter("gw_control", control)
            .appendQueryParameter("gw_batch", "handoff-" + batch.getString("id"))
            .appendQueryParameter("gw_dark", if (batch.optBoolean("dark", true)) "1" else "0")
            .apply { if (!batch.isNull("lang")) appendQueryParameter("gw_lang", batch.getString("lang")) }
            .build().toString()
    }

    companion object {
        private val ISLAND_PATH = Regex("""/__vitro/island/[A-Za-z0-9]+$""")

        /**
         * Adds `gw_control` to a loopback Vitro island URL (`/__vitro/island/<id>`) so the parity extension can report
         * island readiness even when earlier screens reused cached web pictures and no live HA page has stored
         * `gw_control` yet (#4901). Non-island URLs are returned unchanged.
         */
        fun tagIsland(url: String, control: String): String {
            if (control.isBlank()) return url
            val page = Uri.parse(url)
            if (page.scheme != "http" || page.host != "127.0.0.1") return url
            val path = page.encodedPath ?: return url
            if (!ISLAND_PATH.containsMatchIn(path)) return url
            if (page.getQueryParameter("gw_control") != null) return url
            return page.buildUpon().appendQueryParameter("gw_control", control).build().toString()
        }

        /** The report expects the Vitro side's slot, text and named region boxes in screen pixels, including web-backed dialogs. */
        fun toScreenPixels(dump: JSONObject) {
            val scale = dump.getDouble("dpr")
            fun convert(rect: JSONObject) {
                for (key in listOf("x", "y", "w", "h")) {
                    val offset = if (key == "x") dump.getInt("viewX") else if (key == "y") dump.getInt("viewY") else 0
                    rect.put(key, (rect.getDouble(key) * scale).roundToInt() + offset)
                }
            }
            val slots = dump.getJSONArray("slots")
            for (i in 0 until slots.length()) convert(slots.getJSONObject(i))
            // A camera's stream box, whose pixels the run reads on its screenshot (ScreenReadiness.streamBox).
            dump.optJSONObject("cameraBox")?.let(::convert)
            for (key in listOf("texts", "regions", "textMasks")) {
                val entries = dump.optJSONArray(key) ?: continue
                for (i in 0 until entries.length()) {
                    val entry = entries.getJSONObject(i)
                    entry.optJSONObject("box")?.let(::convert)
                    entry.optJSONObject("weighBox")?.let(::convert)
                }
            }
        }
    }
}
