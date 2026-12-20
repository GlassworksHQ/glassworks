/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import org.json.JSONObject
import org.junit.Assert.assertFalse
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
}
