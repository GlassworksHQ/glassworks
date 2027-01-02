/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Looper
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroPageCallbacks
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The device's zone, kept by [HaLocale.deviceTimeZone], follows the system's ACTION_TIMEZONE_CHANGED and rebuilds views. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HaLocaleZoneWatchTest {
    @After fun tearDown() {
        HaLocale.deviceZoneChanged(null)
        HaLocale.reset()
    }

    @Test
    fun theKeptZoneFollowsTheDevicesBroadcast() {
        val app = RuntimeEnvironment.getApplication()
        HaLocale.watchDeviceZone(app)
        HaLocale.deviceTimeZone()
        app.sendBroadcast(Intent(Intent.ACTION_TIMEZONE_CHANGED).putExtra(Intent.EXTRA_TIMEZONE, "Europe/Madrid"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Europe/Madrid", HaLocale.deviceTimeZone().id)
    }

    @Test
    fun timezoneBroadcastNotifiesListenersAndRebuildsVitroViewAndUnregistersOnClose() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val app = activity.application
        HaLocale.watchDeviceZone(app)
        HaLocale.set(FrontendLocale(language = "en", timeZone = "local"), notify = false)
        HaLocale.deviceZoneChanged("UTC")
        assertEquals("UTC", HaLocale.deviceTimeZone().id)

        val vv = VitroView(activity, EntityStore(), 0xFF000000.toInt())
        vv.holdFirstBuildForStatesMs = 0
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN })
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"title":"One","path":"one","cards":[{"type":"clock"}]}]}""")), null)
        activity.setContentView(vv)
        shadowOf(Looper.getMainLooper()).idle()
        val beforeRebuilds = vv.localeRebuilds
        val beforeListeners = HaLocale.listenerCount

        val stop = VitroPageCallbacks.register(
            activity, {}, {}, {}, vv.keptViews,
            onLocaleChanged = { vv.post { vv.setLocale(HaLocale.current, HaLocale.timeZone().id, HaText.version) } },
        )
        assertEquals(beforeListeners + 1, HaLocale.listenerCount)

        // Changing device zone rebuilds the dashboard with the new zone.
        app.sendBroadcast(Intent(Intent.ACTION_TIMEZONE_CHANGED).putExtra(Intent.EXTRA_TIMEZONE, "America/Los_Angeles"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("America/Los_Angeles", HaLocale.timeZone().id)
        assertEquals("view rebuilt for new time zone", beforeRebuilds + 1, vv.localeRebuilds)

        // Duplicate broadcast for the same zone does not trigger another rebuild.
        app.sendBroadcast(Intent(Intent.ACTION_TIMEZONE_CHANGED).putExtra(Intent.EXTRA_TIMEZONE, "America/Los_Angeles"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("no rebuild on duplicate zone broadcast", beforeRebuilds + 1, vv.localeRebuilds)

        // When profile uses server time zone, device zone change does not rebuild.
        HaLocale.applyConfig(JSONObject().put("time_zone", "Asia/Tokyo"))
        HaLocale.set(FrontendLocale(language = "en", timeZone = "server"), notify = false)
        vv.setLocale(HaLocale.current, HaLocale.timeZone().id, HaText.version)
        val afterServer = vv.localeRebuilds
        app.sendBroadcast(Intent(Intent.ACTION_TIMEZONE_CHANGED).putExtra(Intent.EXTRA_TIMEZONE, "Europe/London"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("server-zone dashboard ignores device zone change", afterServer, vv.localeRebuilds)

        // Stopping callbacks removes the listener cleanly.
        stop()
        assertEquals(beforeListeners, HaLocale.listenerCount)
    }
}
