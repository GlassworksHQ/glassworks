/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.clarity.BuildSplit
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Clarity's Vitro build split: each card type's own build time, a stack's cards counted as theirs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BuildSplitTest {
    private var t = 0L
    private val split = BuildSplit { t }

    private fun card(type: String, ms: Long, inside: () -> Unit = {}) {
        split.cardStart()
        try {
            t += ms * 1_000_000 / 2
            inside()
            t += ms * 1_000_000 / 2
        } finally {
            split.cardEnd(type)
        }
    }

    @Test
    fun aStackCountsOnlyItsOwnTime() {
        card("vertical-stack", 10) {
            card("entities", 30)
            card("tile", 20) { card("tile", 4) }
        }
        card("entities", 6)
        val cards = split.toJson().getJSONObject("cards")
        assertEquals(listOf("entities", "tile", "vertical-stack"), cards.keys().asSequence().toList())   // longest first
        assertEquals(36.0, cards.getJSONObject("entities").getDouble("ms"), 0.0)
        assertEquals(2, cards.getJSONObject("entities").getInt("n"))
        assertEquals(24.0, cards.getJSONObject("tile").getDouble("ms"), 0.0)
        assertEquals(10.0, cards.getJSONObject("vertical-stack").getDouble("ms"), 0.0)
    }

    @Test
    fun aCardThatThrowsStillEnds() {
        try {
            card("vertical-stack", 10) { card("markdown", 2) { throw IllegalStateException("a bad card") } }
        } catch (_: IllegalStateException) {
        }
        card("tile", 3)
        val cards = split.toJson().getJSONObject("cards")
        assertEquals(3.0, cards.getJSONObject("tile").getDouble("ms"), 0.0)
        assertEquals(1, cards.getJSONObject("markdown").getInt("n"))
    }
}
