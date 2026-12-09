/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** #1721: a failing island card's line says what its page reported and what Vitro showed it in. */
class IslandFramesTest {
    private val slot = JSONObject().put("island", true).put("islandIds", JSONArray().put("sc8a318c160dcf1775be5887aebc6ee48"))
        .put("islandViews", JSONArray().put(JSONObject().put("w", 225).put("page", 246).put("reach", 21)))

    /** Its shape as the parity extension posts it (islands.json), mini-media-player at 150 px. */
    private val state = JSONObject()
        .put("media", JSONArray().put(JSONObject().put("w", 150).put("info", 12.7)))
        .put("mount", JSONObject().put("w", 150).put("style", "calc(100% - 14px)").put("view", 164))
        .put("frames", 812).put("sinceFrame", 40)

    @Test
    fun aCardsIslandsSayWhatTheirPageReportedAndWhatVitroShowed() {
        assertEquals(
            "sc8a318c1: page card 150, info 12.7, mount 150 (calc(100% - 14px)) in 164, 812 frames, the last 40 ms before its report; " +
                "Vitro island 150, its page's view 164 (reach 14)",
            IslandFrames.line(listOf(slot), JSONObject().put("sc8a318c160dcf1775be5887aebc6ee48", state), 1.5f),
        )
    }

    /** A run before these fields (or a page that never reported) says so, rather than nothing. */
    @Test
    fun whatIsntThereIsSaid() {
        val bare = JSONObject().put("island", true).put("islandIds", JSONArray().put("s1234567890"))
        assertEquals("s12345678: page no report; Vitro no views", IslandFrames.line(listOf(bare), null, 1.5f))
        assertEquals("s12345678: page no layout reported; Vitro no views", IslandFrames.line(listOf(bare), JSONObject().put("s1234567890", JSONObject()), 1.5f))
    }

    @Test
    fun aCardWithoutIslandsHasNoLine() {
        assertNull(IslandFrames.line(listOf(JSONObject().put("island", false)), null, 1.5f))
    }
}
