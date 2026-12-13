/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.app.Activity
import android.app.Application
import android.view.View.MeasureSpec
import dev.glassworks.engine.vitro.FakeHaServer
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.useTestSession
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VitroDumpTest {
    @Test
    fun connectingDoesNotSatisfyTheSlotCountBeforeTheDashboardArrives() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val view = VitroView(activity.get(), EntityStore(), 0xFF000000.toInt())
            view.useTestSession(accessToken = { FakeHaServer.TOKEN })
            activity.get().setContentView(view)
            fun dump(): JSONObject {
                ShadowLooper.idleMainLooper()
                view.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(480, MeasureSpec.EXACTLY))
                view.layout(0, 0, 960, 480)
                return VitroDump.dump(view, view.resources.displayMetrics.density)
            }

            // Both #2047 captures counted the loading screen as four panels before the two stacks routed to HA.
            view.showStatus("Connecting to Home Assistant…")
            val connecting = dump()
            assertTrue(connecting.getBoolean("native"))
            val count = connecting.getJSONArray("slots").length()
            assertFalse(ScreenReadiness.ready(count, expect = 2, waitedMs = 9_000, loaded = false, otherSlots = 2))
            assertEquals(0, count)
            assertEquals(0, connecting.getJSONArray("texts").length())

            view.hideStatus()
            view.holdFirstBuildForStatesMs = 0
            val dashboard = """{"views":[{"type":"panel","cards":[{"type":"markdown","content":"Hello"}]}]}"""
            view.setDashboard(LovelaceParser.parseDashboard(JSONObject(dashboard)), null)
            val cards = dump().getJSONArray("slots").length()
            assertEquals(1, cards)
            assertTrue(ScreenReadiness.ready(cards, expect = 1, waitedMs = 500, loaded = true, otherSlots = 1))
        }
    }
}
