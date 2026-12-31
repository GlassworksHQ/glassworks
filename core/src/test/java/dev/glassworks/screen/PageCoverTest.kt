/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.screen

import org.junit.Assert.assertEquals
import org.junit.Test

/** The photos and the black over the page (#3986): the page rests from the first to the last, in whichever order they come and go. */
class PageCoverTest {
    private val told = ArrayList<Boolean>()
    private val cover = PageCover { told += it }

    @Test fun thePhotosEndWhileItsBlack() {
        cover.photos = true
        cover.black = true
        cover.photos = false
        assertEquals("the black is still there", listOf(true), told)
        cover.black = false
        assertEquals(listOf(true, false), told)
    }

    @Test fun theBlackEndsWhileThePhotosShow() {
        cover.photos = true
        cover.black = true
        cover.black = false
        assertEquals("the photos are still there", listOf(true), told)
        cover.photos = false
        assertEquals(listOf(true, false), told)
    }

    @Test fun thePhotosComeUnderTheBlack() {
        cover.black = true
        cover.photos = true
        cover.black = false
        assertEquals(listOf(true), told)
        cover.photos = false
        assertEquals(listOf(true, false), told)
    }

    @Test fun eachAloneAndNothingTwice() {
        cover.photos = false
        cover.black = false
        assertEquals(emptyList<Boolean>(), told)
        cover.black = true; cover.black = true
        cover.black = false; cover.black = false
        cover.photos = true; cover.photos = true
        cover.photos = false
        cover.settings = true; cover.settings = true
        cover.settings = false
        assertEquals(listOf(true, false, true, false, true, false), told)
    }

    @Test fun settingsOverlapsPhotosAndBlackWithoutDroppingCoverEarly() {
        cover.settings = true
        cover.photos = true
        cover.settings = false
        assertEquals("the photos are still there", listOf(true), told)
        cover.black = true
        cover.photos = false
        assertEquals("the black is still there", listOf(true), told)
        cover.black = false
        assertEquals(listOf(true, false), told)
    }
}
