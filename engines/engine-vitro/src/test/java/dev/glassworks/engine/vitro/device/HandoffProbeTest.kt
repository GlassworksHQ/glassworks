/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.app.Application
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HandoffProbeTest {
    private val origin = "http://homeassistant.local:8123"
    private val control = "http://192.0.2.1:9000"
    private fun page(id: String) = "$origin/vitro-harness/$id"
    private fun probe(id: String, dark: Boolean, lang: String? = null) = HandoffProbe(
        JSONObject().put("harnessUrl", page(id)).put("moreInfo", "script.test")
            .put("id", id).put("dark", dark).put("lang", lang), control,
    )

    @Test fun aNewTabGetsOnlyItsOwnSettingsAndKeepsTheRequestedDialog() {
        val query = "?more-info-entity-id=script.test&more-info-view=info#top"
        val first = Uri.parse(probe("b000", false, "fr").tag(page("b000") + query))
        val next = Uri.parse(probe("b001", true).tag(page("b001") + query))
        assertEquals("0", first.getQueryParameter("gw_dark"))
        assertEquals("fr", first.getQueryParameter("gw_lang"))
        assertEquals("1", next.getQueryParameter("gw_dark"))
        assertNull(next.getQueryParameter("gw_lang"))
        assertEquals("handoff-b001", next.getQueryParameter("gw_batch"))
        assertEquals(control, next.getQueryParameter("gw_control"))
        assertEquals("script.test", next.getQueryParameter("more-info-entity-id"))
        assertEquals("info", next.getQueryParameter("more-info-view"))
        assertEquals("top", next.fragment)
    }

    @Test fun otherPagesAndEntitiesNeverReceiveTheControlEndpoint() {
        val probe = probe("b001", true)
        val url = page("b001") + "?more-info-entity-id=script.test"
        for (other in listOf(
            page("b001"), url.replace("http:", "https:"), url.replace("8123", "8124"),
            url.replace("homeassistant.local", "homeassistant.local.example"), url.replace("b001", "b002"),
            url.replace("script.test", "script.other"),
        )) assertEquals(other, probe.tag(other))
    }

    @Test fun theDeviceReportGetsPhysicalPixelsForSlotsAndBothTextBoxes() {
        fun box() = JSONObject().put("x", 1).put("y", 4).put("w", 20).put("h", 5)
        val run = JSONObject().put("box", box()).put("weighBox", box())
        val dump = JSONObject().put("viewX", 10).put("viewY", 11).put("dpr", 1.5)
            .put("slots", JSONArray().put(box())).put("texts", JSONArray().put(run))
        HandoffProbe.toScreenPixels(dump)
        for (rect in listOf(dump.getJSONArray("slots").getJSONObject(0), run.getJSONObject("box"), run.getJSONObject("weighBox"))) {
            assertEquals(listOf(12, 17, 30, 8), listOf("x", "y", "w", "h").map { rect.getInt(it) })
        }
    }
}
