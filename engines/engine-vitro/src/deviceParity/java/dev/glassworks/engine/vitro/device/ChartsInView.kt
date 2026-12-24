/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import org.json.JSONObject

/**
 * The charts HA's page holds changes back for while they're off the screen (`waiting`, #3528): once its picture is taken, the
 * page scrolls to each and reads its texts as they're seen (`chartsInView`, tools/vitro-parity/lib/devicepage.mjs).
 */
object ChartsInView {
    /** Whether [dump] has such a chart, so the page is asked at all. */
    fun wanted(dump: JSONObject): Boolean = charts(dump).any { it.optBoolean("waiting") }

    /** Puts the texts [answer] read into [dump]'s charts, at the place each chart had in the picture. One it didn't read, or of another size by now, stays `waiting`. */
    fun merge(dump: JSONObject, answer: JSONObject?) {
        val seen = answer?.optJSONArray("chartsInView") ?: return
        val then = charts(dump)
        val now = charts(answer)
        for (i in 0 until seen.length()) {
            val s = seen.getJSONObject(i)
            val texts = s.optJSONArray("texts") ?: continue
            val chart = then.getOrNull(s.getInt("at")) ?: continue
            val same = now.getOrNull(s.getInt("at")) ?: continue
            if (then.size != now.size || !chart.optBoolean("waiting") || chart.getDouble("w") != same.getDouble("w") || chart.getDouble("h") != same.getDouble("h")) continue
            for (j in 0 until texts.length()) texts.getJSONObject(j).run {
                put("x", getDouble("x") + chart.getDouble("x"))
                put("cy", getDouble("cy") + chart.getDouble("y"))
            }
            chart.put("texts", texts).remove("waiting")
        }
    }

    private fun charts(dump: JSONObject): List<JSONObject> = dump.optJSONArray("charts")?.let { a -> (0 until a.length()).map(a::getJSONObject) }.orEmpty()
}
