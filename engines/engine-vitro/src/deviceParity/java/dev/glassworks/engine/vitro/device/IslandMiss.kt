/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

/**
 * Which undrawn islands of a device-parity capture the emulator missed, and what that makes of each card (#1442).
 *
 * After its capture, DeviceParityRun lists the island slots whose inside is still one flat fill or only partly composited
 * ([IslandComposite]) as `undrawnIslands`. Two kinds of island land there. One whose page is done and draws nothing (a
 * Mushroom card with an empty entity, a Bubble Card's empty pill) shows its page's own background: that is its look, and
 * the report compares it with HA's. The other never reached the screen: GeckoView composited it only down to a line, or
 * its page never finished within the island wait (CI's log: `islands: 10 of 12 drawn, …`). Its capture says nothing about
 * Vitro, so its card can't be compared: the driver draws the screen once more, and the report calls a card still missed
 * after that "couldn't be compared", never a regression or a match. Pure, so the JVM tests run it.
 */
internal object IslandMiss {
    /**
     * The slots of [undrawn] (indices into the capture's dump) the emulator missed: partly composited ([partial]: a band
     * of pure black to its bottom, never HA's), or still one flat fill without a page that has been done a while and
     * draws nothing. [pageOf] gives a slot's first island page id (null for a slot with no page: its pixels decide);
     * [drawsNothing] holds the pages the island wait found done and still one flat fill for its empty-card wait.
     */
    fun missed(undrawn: List<Int>, partial: Set<Int>, pageOf: (Int) -> String?, drawsNothing: Set<String>): List<Int> =
        undrawn.filter { k -> k in partial || pageOf(k)?.let { it in drawsNothing } != true }

    enum class Outcome {
        /** Every island of the card drew, or drew what HA's card shows: judged. */
        DRAWN,

        /** An island whose page draws nothing where HA's card shows more: reported, not judged. */
        UNSETTLED,

        /** An island the emulator never put on the screen: the card couldn't be compared. */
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
