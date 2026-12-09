/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

/**
 * Which undrawn islands of a device-parity capture were missed, and what that makes of each card (#1442).
 *
 * After its capture, DeviceParityRun lists the island slots whose inside is still one flat fill or only partly composited
 * ([IslandComposite]) as `undrawnIslands`. Two kinds of island land there. One whose page is done and draws nothing (a
 * Mushroom card with an empty entity, a Bubble Card's empty pill) shows its page's own background: that is its look, and
 * the report compares it with HA's. The other wasn't drawn when the screen was captured: GeckoView composited it only down
 * to a line, or its page never finished within the island wait (CI's log: `islands: 10 of 12 drawn, …`), or it drew and
 * then lost its surface. The cause isn't known from the capture: mostly CI's busy emulator, but a Vitro island bug that
 * never finishes its page looks the same. Either way its capture isn't the card's look, so the card can't be compared:
 * the driver draws the screen once more, and the report calls a card still missed after that "couldn't be compared",
 * with [why] for each island, never a regression or a match. Pure, so the JVM tests run it.
 */
internal object IslandMiss {
    /**
     * The slots of [undrawn] (indices into the capture's dump) that were missed: partly composited ([partial]: a band
     * of pure black to its bottom, never HA's), or still one flat fill without a page that has been done a while and
     * draws nothing. [pageOf] gives a slot's first island page id (null for a slot with no page: its pixels decide);
     * [drawsNothing] holds the pages the island wait found done and still one flat fill for its empty-card wait.
     */
    fun missed(undrawn: List<Int>, partial: Set<Int>, pageOf: (Int) -> String?, drawsNothing: Set<String>): List<Int> =
        undrawn.filter { k -> k in partial || pageOf(k)?.let { it in drawsNothing } != true }

    /**
     * What the island wait knew of the pages when it ended ([IslandPasses.facts]): the pages that draw nothing, the ones
     * done on its last pass, the ones whose island ever drew, and whether any page reported at all.
     */
    data class WaitFacts(val drawsNothing: Set<String>, val done: Set<String>, val drawn: Set<String>, val reported: Boolean)

    /**
     * Why a missed island wasn't drawn, as far as the run can tell, for the report: [partial] whether it is partly
     * composited, [page] its first island page id, [facts] the island wait's (null when the wait didn't run). It tells an
     * emulator miss (composited only down to a line, or a page done that lost its surface) from a page that never
     * finished, which is what a Vitro island bug looks like when it repeats on the second draw and in every run.
     */
    fun why(partial: Boolean, page: String?, facts: WaitFacts?): String = when {
        partial -> "composited only down to a line, black below it"
        page == null -> "one flat fill, with no island page"
        facts == null || !facts.reported -> "one flat fill, and no island page reported anything"
        page in facts.drawn -> "one flat fill after it had drawn"
        page !in facts.done -> "one flat fill, its page not done"
        else -> "one flat fill, its page done too briefly to count as drawing nothing"
    }

    /**
     * What a missed slot's island pages said of their cards, for its report line: for each of its pages [ids] (in the order
     * of their card [types], `custom:button-card`) whose last report ([report], the run's control server's island states)
     * says HA's error card took its place (island-bridge.js sets `error` only when the card's setConfig threw), "<type>'s
     * setConfig threw: <what it threw>" (the bridge's `cardError`, which the parity extension keeps). Null when none did.
     */
    fun pageErrors(ids: List<String>, types: List<String?>, report: (String) -> org.json.JSONObject?): String? {
        val said = ids.mapIndexedNotNull { i, id ->
            val st = report(id)?.takeIf { it.optBoolean("error") } ?: return@mapIndexedNotNull null
            val type = types.getOrNull(i)?.takeIf { it.isNotEmpty() } ?: "its card"
            val message = st.optString("cardError", "").takeIf { it.isNotEmpty() && !st.isNull("cardError") }
            "$type's setConfig threw" + (message?.let { ": $it" } ?: "")
        }.distinct()
        return said.takeIf { it.isNotEmpty() }?.joinToString("; ")
    }

    /**
     * The island wait's outcome as the report says it, from what it saw ([base]: "in and still", or still changing) and
     * how it ended. Only an end the unreported fallback decided changes it ([fallback]: no island page had reported, and
     * after DeviceParityRun.ISLAND_UNREPORTED_MS the pixels alone let the wait end with pages not done). If that end
     * came less than [passMs], one pass, before the deadline ([leftMs] then), the pixels never had the time to say
     * anything: the wait ran out, and says so rather than "in and still" (#1599, b226b: four island pages that had all
     * errored, "4 of 4 drawn ... in and still"). Earlier, the pixels alone decided, and it says that beside [base]. Any
     * other end (pages that reported, or slots with no island page, which have nothing to report) is [base], as before.
     */
    fun waitOutcome(base: String, reported: Boolean, fallback: Boolean, leftMs: Long, passMs: Long): String = when {
        reported || !fallback -> base
        leftMs < passMs -> "deadline reached, no island report"
        else -> "$base, no island report"
    }

    enum class Outcome {
        /** Every island of the card drew, or drew what HA's card shows: judged. */
        DRAWN,

        /** An island whose page draws nothing where HA's card shows more: reported, not judged. */
        UNSETTLED,

        /** An island that wasn't drawn at the capture: the card couldn't be compared. */
        MISSED,
    }

    /**
     * What one card's islands make of it. Its Vitro slots [vIdx] pair in order with the web's [wIdx]. A slot in
     * [undrawn] whose web card shows the same ([drewLikeHa]: the same flat fill, or the same black band) drew what HA
     * draws and is judged; else it is [Outcome.MISSED] when it is in [missed], and [Outcome.UNSETTLED] otherwise. A missed
     * slot outweighs an unsettled one.
     */
    fun outcome(undrawn: Set<Int>, missed: Set<Int>, wIdx: List<Int>, vIdx: List<Int>, drewLikeHa: (wi: Int, vi: Int) -> Boolean): Outcome {
        var out = Outcome.DRAWN
        for ((n, vi) in vIdx.withIndex()) {
            if (vi !in undrawn) continue
            val wi = wIdx.getOrNull(n)
            if (wi != null && drewLikeHa(wi, vi)) continue
            if (vi in missed) return Outcome.MISSED
            out = Outcome.UNSETTLED
        }
        return out
    }
}
