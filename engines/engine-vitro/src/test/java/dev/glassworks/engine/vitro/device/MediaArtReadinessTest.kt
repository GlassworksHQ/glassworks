/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The device parity run waits for a mini-media-player's art on both sides (#2939): HA's page through the web probe's
 * `mediaArtPending` ([ScreenReadiness.mediaArtStillPending]), Vitro's island pages through their report's
 * ([IslandReadiness.done]). CI's b558 (run 50132061550, shard 9) captured four islands with their default speaker on a
 * plain card: settled, `mediaPending` 0, the art not in.
 */
class MediaArtReadinessTest {
    private val budget = 60_000L

    @Test
    fun materialsFourSecondFadeOutlastsTheThreeSecondHoldAndIsStillWaitedFor() {
        // HA's page runs `artwork: material`'s 4 s fade-in (`.cover`, fade-in 4s) until a capture's probe finishes it.
        // The run takes any of the probe's other counts that held for 3 s as what the page keeps: an icon count held
        // 3.5 s no longer waits, while the art, held as long, does until it's in.
        val held = 3_500L
        assertTrue(ScreenReadiness.FLAGS_KEPT_MS < 4_000L)
        assertFalse("an icon count held past 3 s is kept", ScreenReadiness.webFlagsPending(listOf(1, 0, 0), held, waitedMs = 4_000, timeoutMs = budget))
        assertTrue("the art's fade still waits at 3.5 s", ScreenReadiness.mediaArtStillPending(1, waitedMs = 4_000, timeoutMs = budget))
        assertTrue("and at any point of the first half of the budget", ScreenReadiness.mediaArtStillPending(1, waitedMs = budget / 2 - 1, timeoutMs = budget))
        assertFalse("then the page is captured as it is", ScreenReadiness.mediaArtStillPending(1, waitedMs = budget / 2, timeoutMs = budget))
        assertFalse("none pending, none waited for", ScreenReadiness.mediaArtStillPending(0, waitedMs = 0, timeoutMs = budget))
    }

    @Test
    fun theOtherFlagsWaitUntilTheyHoldThreeSecondsOrHalfTheBudget() {
        assertTrue(ScreenReadiness.webFlagsPending(listOf(0, 2, 0), heldMs = 2_999, waitedMs = 1_000, timeoutMs = budget))
        assertFalse(ScreenReadiness.webFlagsPending(listOf(0, 2, 0), heldMs = 3_000, waitedMs = 1_000, timeoutMs = budget))
        assertFalse(ScreenReadiness.webFlagsPending(listOf(0, 2, 0), heldMs = 0, waitedMs = budget / 2, timeoutMs = budget))
        assertFalse(ScreenReadiness.webFlagsPending(listOf(0, 0, 0), heldMs = 0, waitedMs = 0, timeoutMs = budget))
    }

    /** An island page's report: settled, nothing loading, with [changes] on top. */
    private fun report(vararg changes: Pair<String, Any>) = JSONObject("""{"card":true,"settled":true,"iconsPending":0,"mediaPending":0,"updating":0,"undefinedElements":0}""")
        .apply { for ((k, v) in changes) put(k, v) }

    @Test
    fun anIslandWhoseMiniMediaPlayerHasNoArtYetIsNotDoneHoweverLongItHolds() {
        val held = mutableMapOf<String, Pair<String, Long>>()
        assertTrue("settled with nothing pending is done", IslandReadiness.done("a", report(), held, now = 0))
        // b558's islands: settled true, mediaPending 0, the art not in. Not done, now or long after.
        val noArt = report("mediaArtPending" to 1)
        assertFalse(IslandReadiness.done("a", noArt, held, now = 0))
        assertFalse(IslandReadiness.done("a", noArt, held, now = 60_000))
        // Its art in: done.
        assertTrue(IslandReadiness.done("a", report("mediaArtPending" to 0), held, now = 60_000))
    }

    @Test
    fun anIslandStillMeasuringItsMiniMediaPlayerIsNotDoneEither() {
        assertFalse(IslandReadiness.done("a", report("mediaPending" to 1), mutableMapOf(), now = 0))
    }

    @Test
    fun litUpdatesAndUndefinedElementsHeldForThreeSecondsAreKeptButTheArtIsNot() {
        val held = mutableMapOf<String, Pair<String, Long>>()
        val updating = report("updating" to 1)
        assertFalse(IslandReadiness.done("a", updating, held, now = 1_000))
        assertFalse(IslandReadiness.done("a", updating, held, now = 1_000 + IslandReadiness.KEPT_MS - 1))
        assertTrue(IslandReadiness.done("a", updating, held, now = 1_000 + IslandReadiness.KEPT_MS))
        // The same held update with the art still out waits on.
        assertFalse(IslandReadiness.done("a", report("updating" to 1, "mediaArtPending" to 1), held, now = 10_000))
    }

    @Test
    fun anErrorCardOrAHandedOffCardIsDoneAndAHiddenOrUnsettledPageIsNot() {
        val held = mutableMapOf<String, Pair<String, Long>>()
        assertTrue(IslandReadiness.done("a", JSONObject("""{"error":true,"mediaArtPending":1}"""), held, 0))
        assertTrue(IslandReadiness.done("a", JSONObject("""{"needsFrontend":true}"""), held, 0))
        assertTrue(IslandReadiness.done("a", JSONObject("""{"waiting":true}"""), held, 0))
        assertFalse(IslandReadiness.done("a", report("hidden" to true), held, 0))
        assertFalse(IslandReadiness.done("a", JSONObject("""{"card":true,"settled":false}"""), held, 0))
        assertFalse(IslandReadiness.done("a", report("iconsPending" to 2), held, 0))
        assertFalse(IslandReadiness.done("a", null, held, 0))
    }

    @Test
    fun settledIslandStillShowingTheSpeakerWaitsForTheDecodedAlbumCentre() {
        // Run 50607239711 b591, slots 35 and 50. Both reports had mediaArtPending 0.
        val slots = listOf(
            JSONObject("""{"islandIds":["wide"],"islandRects":[[828,6447,747,194]]}"""),
            JSONObject("""{"islandIds":["narrow"],"islandRects":[[1089,7280,225,350]]}"""),
        )
        val state = report("mediaArtPending" to 0, "thumbnails" to JSONArray("""[{"x":37,"y":37,"rgb":16766584}]"""))
        val reports = JSONObject().put("wide", state).put("narrow", state)
        assertTrue(IslandReadiness.done("wide", state, mutableMapOf(), 0))
        fun waiting(pixel: (Int, Int) -> Int) = IslandArtwork.pending(slots, reports, 1.5f, 1620, 8100, pixel)
        val background = 0xff1c1c1c.toInt()
        val album = 0xffffd678.toInt()
        // The two 5 x 5 samples from vitro.png are identical on this run.
        val speaker = intArrayOf(
            0x1c1c1c, 0x1c1c1c, 0x1c1c1c, 0x222b32, 0x3f698f,
            0x1c1c1c, 0x1c1c1c, 0x1c1c1c, 0x1c1c1c, 0x1f2326,
            0x3b6184, 0x2e4255, 0x1d1e1f, 0x1c1c1c, 0x1c1c1c,
            0x44739e, 0x44739e, 0x3c6183, 0x1d1e1f, 0x1c1c1c,
            0x44739e, 0x44739e, 0x44739e, 0x2c4053, 0x1c1c1c,
        )
        assertTrue(waiting { x, y -> speaker[(y - 6501) * 5 + x - 882] })
        assertTrue(waiting { x, y -> if (x < 1000) album else speaker[(y - 7334) * 5 + x - 1143] })
        assertTrue("a single matching icon pixel is not the cover", waiting { x, y ->
            if ((x == 883 && y == 6502) || (x == 1144 && y == 7335)) album else background
        })
        assertFalse(waiting { _, _ -> album })
    }

    @Test
    fun aPlaceholderMatchingTheCentreStillWaitsForTheRestOfTheArtwork() {
        val slots = listOf(JSONObject("""{"islandIds":["a"],"islandRects":[[0,0,40,40]]}"""))
        val reports = JSONObject("""{"a":{"thumbnails":[{"x":20,"y":20,"rgb":0},{"x":10,"y":20,"rgb":16777215}]}}""")
        fun waiting(pixel: (Int, Int) -> Int) = IslandArtwork.pending(slots, reports, 1f, 40, 40, pixel)
        assertTrue("black centre and a white icon stroke", waiting { x, _ -> if (x == 10) 0xffffff else 0 })
        assertFalse("white panel beside the black centre", waiting { x, _ -> if (x < 15) 0xffffff else 0 })
    }

    @Test
    fun aClippedOrMissingSampleNeverReadsPixelsOffTheIsland() {
        val slot = JSONObject("""{"islandIds":["a","b"],"islandRects":[[0,0,30,30],[60,60,50,50]]}""")
        val reports = JSONObject("""{"a":{"thumbnails":[{"x":37,"y":37,"rgb":0}]},"b":{"thumbnails":[{"x":22,"y":22,"rgb":0}]}}""")
        for (states in listOf(reports, JSONObject(), null)) {
            assertFalse(IslandArtwork.pending(listOf(slot), states, 1.5f, 80, 80) { _, _ -> error("off screen") })
        }
    }

    @Test
    fun aStillSpeakerWithTheMeanColourOfTheAlbumIsNotReady() {
        // b591's centre patch averages #293a48. Even the furthest patch is within 48 per channel.
        val slots = listOf(JSONObject("""{"islandIds":["a"],"islandRects":[[0,0,60,60]]}"""))
        val samples = JSONArray()
        val speaker = listOf(0x293a48, 0x242d36, 0x1c1c1c, 0x34506a, 0x242d36)
        for (i in speaker.indices) samples.put(JSONObject().put("x", i * 10 + 5).put("y", 30).put("rgb", speaker.first()))
        val reports = JSONObject().put("a", report("thumbnails" to samples))
        assertTrue(IslandArtwork.pending(slots, reports, 1f, 60, 60) { x, _ -> speaker[x / 10] })
        assertFalse(IslandArtwork.pending(slots, reports, 1f, 60, 60) { _, _ -> speaker.first() })
    }

    @Test
    fun coveredControlsCanOccludeSomeBackgroundPatchesButNotTheWholeAlbum() {
        val slots = listOf(JSONObject("""{"islandIds":["a"],"islandRects":[[0,0,60,60]]}"""))
        val covers = JSONArray("""[[{"x":10,"y":30,"rgb":16777215},{"x":30,"y":30,"rgb":16777215},{"x":50,"y":30,"rgb":16777215}]]""")
        val reports = JSONObject().put("a", report("covers" to covers))
        assertTrue(IslandArtwork.pending(slots, reports, 1f, 60, 60) { _, _ -> 0x1c1c1c })
        assertFalse(IslandArtwork.pending(slots, reports, 1f, 60, 60) { x, _ -> if (x < 20) 0x44739e else 0xffffff })
    }

    @Test
    fun twoIdenticalFramesCannotEndTheIslandHoldWhileTheArtworkIsStale() {
        val slots = listOf(JSONObject("""{"islandIds":["a"],"islandRects":[[0,0,60,60]]}"""))
        val reports = JSONObject().put("a", report("thumbnails" to JSONArray("""[{"x":30,"y":30,"rgb":16766584}]""")))
        fun pass(still: Boolean, colour: Int, held: Long): String? {
            val pending = IslandArtwork.pending(slots, reports, 1f, 60, 60) { _, _ -> colour }
            return IslandArtwork.waitOutcome(still, pending, held, 5_000)
        }
        assertNull(pass(true, 0x44739e, 4_999))
        assertEquals("out of time waiting for island artwork", pass(true, 0x1c1c1c, 5_001))
        assertNull(pass(false, 0xffd678, 1_000))
        assertEquals("in and still", pass(true, 0xffd678, 1_200))
        assertEquals("in, still changing after 5000 ms", pass(false, 0xffd678, 5_001))
    }
}
