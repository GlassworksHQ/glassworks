/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.theme.CssMedia
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** A card_mod sheet's `@media` blocks, case for case as the site's checker and the audit script read them (#4016). */
class CssMediaTest {
    @Test fun aSheetHasTheRulesOfTheQueriesThatHold() {
        val cases = JSONObject(javaClass.getResource("/dev/glassworks/engine/vitro/compat/css-media-cases.json")!!.readText()).getJSONArray("cases")
        assertTrue(cases.length() >= 15)
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            val holds = case.getJSONArray("holds").let { a -> List(a.length(), a::getString) }
            assertEquals(case.getString("what"), case.getString("out"), CssMedia.resolve(case.getString("css")) { it in holds })
        }
    }

    @Test fun aSheetWithoutOneIsTheSameText() {
        val css = "ha-card { background: url(a@home.png) } @keyframes x { 50% { opacity: 0 } }"
        assertSame(css, CssMedia.resolve(css) { error("nothing to ask") })
    }
}
