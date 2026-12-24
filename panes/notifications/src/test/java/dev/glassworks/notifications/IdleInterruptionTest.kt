/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.notifications

import android.app.Application
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class IdleInterruptionTest {
    @Test fun idleYieldsToVisibleContent() {
        val layer = NotificationOverlay(RuntimeEnvironment.getApplication(), NotificationsHub(), null)
        layer.update(NotificationsHub.State(doNotDisturb = true))
        assertFalse(layer.interruptsIdle)
        val note = NotificationStore({ 0L }).post(Notification("Door", "Open"), false).entry
        layer.update(NotificationsHub.State(cards = listOf(note), list = listOf(note)))
        assertTrue(layer.interruptsIdle)
        layer.update(NotificationsHub.State())
        assertFalse(layer.interruptsIdle)
    }

    @Test fun aLiveBadgeLetsTheScreensaverRun() {
        val hub = NotificationsHub()
        val layer = NotificationOverlay(RuntimeEnvironment.getApplication(), hub, null).also { hub.addListener(it::update) }
        val washer = NotificationStore({ 0L }).post(Notification("Washer", "Rinsing", tag = "washer", live = Live()), false).entry
        hub.publish(NotificationsHub.State(list = listOf(washer)))
        assertFalse(layer.interruptsIdle)
        val badge = ArrayList<android.view.View>().also { layer.findViewsWithText(it, "Washer", android.view.View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION) }.single()
        badge.performClick()
        assertTrue("expanded", ArrayList<android.view.View>().also { layer.findViewsWithText(it, "Rinsing", android.view.View.FIND_VIEWS_WITH_TEXT) }.isNotEmpty())
        assertFalse(layer.interruptsIdle)
    }
}
