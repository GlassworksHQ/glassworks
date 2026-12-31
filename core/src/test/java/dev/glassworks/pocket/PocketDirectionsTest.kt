/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Intent
import dev.glassworks.MainActivity
import dev.glassworks.engine.PageHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "fr-rFR")
class PocketDirectionsTest {
    private fun host(activity: Activity): PageHost =
        activity.javaClass.getDeclaredField("pageHost").apply { isAccessible = true }.get(activity) as PageHost

    @Test fun theSharedWallPanelActivityNeverOffersDirections() {
        assertNull(host(Robolectric.buildActivity(MainActivity::class.java).get()).openDirections)
    }

    @Test fun onlyTheResumedUnlockedPocketActivityCanOpenDirections() {
        val activity = Robolectric.buildActivity(PocketActivity::class.java).get()
        val host = host(activity)
        assertNull(host.openDirections)
        val resumed = PocketActivity::class.java.getDeclaredField("resumed").apply { isAccessible = true }
        resumed.setBoolean(activity, true)
        val lock = shadowOf(activity.getSystemService(KeyguardManager::class.java))
        lock.setKeyguardLocked(false)
        lock.setIsDeviceLocked(false)
        val open = requireNotNull(host.openDirections)
        lock.setKeyguardLocked(true)
        assertNull(host.openDirections)
        assertFalse(open(0.0, 0.0))
        lock.setKeyguardLocked(false)
        lock.setIsDeviceLocked(true)
        assertNull(host.openDirections)
        lock.setIsDeviceLocked(false)
        resumed.setBoolean(activity, false)
        assertFalse(open(0.0, 0.0))
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test fun theMapsAppGetsOnlyTheGeoPoint() {
        val intents = mutableListOf<Intent>()
        assertTrue(openPocketDirections(-12.5, 0.00000001) { intents += it })
        val intent = intents.single()
        assertTrue(intent.action == Intent.ACTION_VIEW && intent.dataString == "geo:-12.5,0.00000001?q=-12.5,0.00000001")
        assertTrue(intent.flags == Intent.FLAG_ACTIVITY_NEW_TASK)
        assertTrue(intent.component == null && intent.`package` == null && intent.extras == null)
    }

    @Test fun invalidPointsNeverLaunch() {
        var calls = 0
        for ((lat, lon) in listOf(91.0 to 0.0, 0.0 to -181.0, Double.NaN to 0.0, 0.0 to Double.POSITIVE_INFINITY)) {
            assertFalse(openPocketDirections(lat, lon) { calls++ })
        }
        assertEquals(0, calls)
    }

    @Test fun noHandlerOrBlockedLaunchReturnsFailureWithoutTryingAnotherProvider() {
        for (error in listOf(ActivityNotFoundException(), SecurityException())) {
            var attempts = 0
            assertFalse(openPocketDirections(90.0, -180.0) { attempts++; throw error })
            assertTrue(attempts == 1)
        }
    }
}
