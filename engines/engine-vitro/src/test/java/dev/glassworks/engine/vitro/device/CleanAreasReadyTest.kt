/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** When the device run's clean-areas step finds the view loaded for a case's picks (#2908). */
class CleanAreasReadyTest {
    private val names = mapOf("kitchen" to "Kitchen", "office" to "Office", "hall" to "Hall")
    private fun cards(picks: List<String>, shown: List<String>, empty: Boolean = false) =
        CleanAreasReady.cards(picks, shown, { it }, { names[it] }, empty)

    @Test
    fun aCaseWithoutPicksIsLoadedOnceTheEmptyStateShows() {
        // An administrator's vacuum with nothing mapped: no area card ever comes, HA's probe takes `.empty` as loaded.
        assertEquals(emptyList<String>(), cards(emptyList(), emptyList(), empty = true))
    }

    @Test
    fun nothingShownYetIsStillLoading() {
        assertNull(cards(emptyList(), emptyList()))
        assertNull(cards(listOf("kitchen"), emptyList()))
    }

    @Test
    fun aCaseWithPicksNeedsEachPickedCardInPickOrder() {
        assertEquals(listOf("Office", "Kitchen"), cards(listOf("office", "kitchen"), listOf("Hall", "Kitchen", "Office")))
        assertNull(cards(listOf("office", "kitchen"), listOf("Kitchen")))
        assertNull("the empty state has no card to pick", cards(listOf("kitchen"), emptyList(), empty = true))
    }

    @Test
    fun aCaseWithoutPicksIsLoadedOnceAnyCardShows() {
        assertEquals(emptyList<String>(), cards(emptyList(), listOf("Hall")))
    }
}
