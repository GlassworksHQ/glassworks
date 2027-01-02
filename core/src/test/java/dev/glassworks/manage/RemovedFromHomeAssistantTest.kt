/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.KioskPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Home Assistant takes back the key it gave as someone removes the panel there (its ESPHome integration's async_remove_entry).
 * The Overview then asks to add it again, rather than say forever that it's reconnecting.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemovedFromHomeAssistantTest {
    private val prefs = KioskPrefs(RuntimeEnvironment.getApplication())

    @Test fun takingItsKeyBackIsGoodbyeUntilItsAddedAgain() {
        assertTrue("the first time", prefs.haAdded())
        assertFalse("each later subscription", prefs.haAdded())
        prefs.haSetupSkipped = true
        assertTrue(prefs.noiseKeyStore.save(ByteArray(32) { 7 }))
        assertTrue(prefs.haHasIt)
        assertTrue(prefs.noiseKeyStore.save(null))
        assertEquals("removed, and what was skipped once is asked again", listOf(false, true, false), listOf(prefs.haHasIt, prefs.haRemoved, prefs.haSetupSkipped))
        assertTrue("pairing over the network stays closed", prefs.haSeen && prefs.lanSetupOver && !prefs.lanPairingOpen)
        assertTrue("added again", prefs.haAdded())
        assertEquals(listOf(true, false), listOf(prefs.haHasIt, prefs.haRemoved))
    }

    /** A key set by hand and taken away on a panel Home Assistant never had says nothing. */
    @Test fun aKeyThatGoesBeforeItWasAddedIsNoRemoval() {
        assertTrue(prefs.noiseKeyStore.save(ByteArray(32) { 7 }))
        assertTrue(prefs.noiseKeyStore.save(null))
        assertFalse(prefs.haRemoved)
    }
}
