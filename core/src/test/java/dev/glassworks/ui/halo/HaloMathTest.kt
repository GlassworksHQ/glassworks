/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui.halo

import android.app.Application
import android.graphics.RectF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The sheet's drag (follows 1 : 1, rubber band, opens past 35 % or on a flick) and where the tab and the peek go. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HaloMathTest {
    @Test fun theSheetFollowsTheFingerAndGivesAtTheTop() {
        assertEquals(0.5f, HaloMath.follow(0f, 135f), 0.001f)
        assertEquals("not below closed", 0f, HaloMath.follow(0f, -50f), 0.001f)
        assertEquals("30 % past the top", 1.03f, HaloMath.follow(0f, 270f + 27f), 0.001f)
        assertEquals("at most 6 % more", 1.06f, HaloMath.follow(0f, 2_000f), 0.001f)
        assertEquals("from open, down", 0.5f, HaloMath.follow(1f, -135f), 0.001f)
    }

    @Test fun aReleaseOpensPast35PercentOrOnAFlick() {
        assertFalse(HaloMath.settlesOpen(0f, 0.34f, 0f))
        assertTrue(HaloMath.settlesOpen(0f, 0.36f, 0f))
        assertTrue("a flick up opens a short pull", HaloMath.settlesOpen(0f, 0.1f, 600f))
        assertFalse("a flick down closes a long pull", HaloMath.settlesOpen(0f, 0.9f, -600f))
    }

    @Test fun fromOpenItClosesBelow65PercentOrOnAFlickDown() {
        assertTrue(HaloMath.settlesOpen(1f, 0.7f, 0f))
        assertFalse(HaloMath.settlesOpen(1f, 0.6f, 0f))
        assertFalse(HaloMath.settlesOpen(1f, 0.95f, -501f))
    }

    @Test fun theTabStaysInTheMiddleUnlessTimersSitThere() {
        assertEquals(480f, HaloMath.tabCenter(960f, 480f, null), 0.01f)
        assertEquals("timers at the top middle leave it alone", 480f, HaloMath.tabCenter(960f, 480f, RectF(390f, 18f, 570f, 70f)), 0.01f)
        assertEquals("timers in the bottom right corner too", 480f, HaloMath.tabCenter(960f, 480f, RectF(760f, 400f, 942f, 462f)), 0.01f)
    }

    @Test fun timersAtTheBottomMiddlePushTheTabAsideAndKeep16dpClear() {
        val dock = RectF(400f, 410f, 560f, 462f)
        val x = HaloMath.tabCenter(960f, 480f, dock)
        val area = RectF(x - 100f, 480f - 56f, x + 100f, 480f)
        val keep = RectF(dock.left - 16f, dock.top - 16f, dock.right + 16f, dock.bottom + 16f)
        assertFalse(RectF.intersects(area, keep))
        // More room to the left: it goes there.
        val left = HaloMath.tabCenter(960f, 480f, RectF(560f, 410f, 700f, 462f))
        assertTrue(left < 480f)
    }

    @Test fun withNoFullRoomEitherSideTheTabNarrowsAndKeepsClear() {
        val dock = RectF(180f, 420f, 300f, 480f)
        val place = HaloMath.tabPlace(480f, 480f, dock)!!
        assertTrue("narrower than the full 200 dp: ${place.width}", place.width < HaloMath.TOUCH_W_DP)
        assertTrue(place.width >= HaloMath.TAB_W_DP)
        val area = RectF(place.center - place.width / 2f, 480f - 56f, place.center + place.width / 2f, 480f)
        val keep = RectF(dock.left - 16f, dock.top - 16f, dock.right + 16f, dock.bottom + 16f)
        assertFalse(RectF.intersects(area, keep))
        assertTrue("on the screen", area.left >= 0f && area.right <= 480f)
        assertNull("no room even for the tab: no tab", HaloMath.tabPlace(300f, 480f, RectF(60f, 420f, 240f, 480f)))
        assertEquals("room to spare: the full area", HaloMath.TOUCH_W_DP, HaloMath.tabPlace(960f, 480f, RectF(400f, 410f, 560f, 462f))!!.width, 0.01f)
    }

    @Test fun theMirrorsPeekRisesAboveTimersDockedAtTheBottom() {
        val peek = RectF(32f, 0f, 508f, 228f)
        assertEquals(916f, HaloMath.peekBottom(960f, 44f, peek, null), 0.01f)
        assertEquals("timers at the top: 44 above the edge", 916f, HaloMath.peekBottom(960f, 44f, peek, RectF(180f, 18f, 360f, 70f)), 0.01f)
        assertEquals("16 above timers at the bottom", 864f, HaloMath.peekBottom(960f, 44f, peek, RectF(330f, 880f, 522f, 942f)), 0.01f)
    }
}
