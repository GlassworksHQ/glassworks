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

    @Test fun nativeSheetInsteadOfAHandoffGetsItsOwnErrorEvenWithoutAProbeReply() {
        val wait = HandoffWait(requestedAt = 42_000, timeoutMs = 90_000)
        assertEquals(72_000L, wait.deadline)
        assertNull(wait.failure(71_999, slots = null) { true })
        assertEquals("Vitro didn't hand More Info to Home Assistant", wait.failure(72_000, slots = null) { true })
    }

    @Test fun aColdTabCanShowTheRequestedDialogUntilTheHandoffDeadline() {
        val wait = HandoffWait(requestedAt = 8_000, timeoutMs = 60_000)
        assertNull(wait.failure(37_999, slots = 0) { false })
        assertNull(wait.failure(38_000, slots = 1) { false })
        val missing = "Home Assistant's More Info dialog never appeared in the hand-off"
        assertEquals(missing, wait.failure(38_000, slots = 0) { false })
        assertEquals(missing, wait.failure(38_001, slots = 2) { false })
        val short = HandoffWait(requestedAt = 8_000, timeoutMs = 5_000)
        assertEquals(13_000L, short.deadline)
        assertEquals(missing, short.failure(13_000, slots = null) { false })
    }

    @Test fun aCompactHandoffScalesTheNamedHeaderAndHandleJustLikeTheirSheet() {
        fun region(name: String, x: Int, y: Int, width: Int, height: Int) = JSONObject().put("name", name)
            .put("box", JSONObject().put("x", x).put("y", y).put("w", width).put("h", height))
        val header = region("header", 0, 48, 960, 68)
        val handle = region("handle", 460, 54, 40, 4)
        val dump = JSONObject().put("viewX", 17).put("viewY", 23).put("dpr", 1.5)
            .put("regions", JSONArray().put(header).put(handle)).put("slots", JSONArray()).put("texts", JSONArray())
        HandoffProbe.toScreenPixels(dump)
        fun rect(region: JSONObject) = listOf("x", "y", "w", "h").map { region.getJSONObject("box").getInt(it) }
        assertEquals(listOf(17, 95, 1440, 102), rect(header))
        assertEquals(listOf(707, 104, 60, 6), rect(handle))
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

    @Test fun aCameraStreamsBoxIsReadOnTheHandOffTabsScreenshotWhereItIs() {
        // #2846: the run reads the stream box's pixels on Vitro's screenshot as screen px (ScreenReadiness.streamBox).
        val dump = JSONObject().put("viewX", 0).put("viewY", 48).put("dpr", 1.5).put("slots", JSONArray())
            .put("cameraBox", JSONObject().put("x", 0).put("y", 116).put("w", 720).put("h", 405))
        HandoffProbe.toScreenPixels(dump)
        assertEquals(listOf(0, 222, 1080, 608), listOf("x", "y", "w", "h").map { dump.getJSONObject("cameraBox").getInt(it) })
        assertEquals(listOf(0, 222, 1080, 608), ScreenReadiness.streamBox(dump, cssPage = false)?.toList())
    }

    @Test fun islandUrlsReceiveTheControlEndpointBeforeAnyLiveWebPageLoads() {
        // #4901: cached-web shards open an island before any live HA page sets browser.storage.local.gw_control.
        val island = "http://127.0.0.1:41234/0123456789abcdef/__vitro/island/s0abc"
        val tagged = Uri.parse(HandoffProbe.tagIsland(island, control))
        assertEquals(control, tagged.getQueryParameter("gw_control"))
        assertEquals("/0123456789abcdef/__vitro/island/s0abc", tagged.encodedPath)
        assertEquals("idempotent when already tagged", tagged.toString(), HandoffProbe.tagIsland(tagged.toString(), control))
        for (other in listOf(
            "http://127.0.0.1:8123/vitro-harness/b000",
            "https://127.0.0.1:41234/0123456789abcdef/__vitro/island/s0abc",
            "http://homeassistant.local:41234/0123456789abcdef/__vitro/island/s0abc",
            "http://127.0.0.1:41234/0123456789abcdef/__vitro/ws/s0abc",
        )) assertEquals(other, HandoffProbe.tagIsland(other, control))
    }
}
