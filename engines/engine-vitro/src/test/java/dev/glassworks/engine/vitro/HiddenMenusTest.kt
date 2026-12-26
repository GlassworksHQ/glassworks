/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.PopupWindow
import dev.glassworks.engine.vitro.cards.BubbleSubButtonView
import dev.glassworks.engine.vitro.cards.HaSelectMenuBox
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.sheetOpen
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * A menu closes when nobody can see its button any more, though the button stays attached: another view shown, HA's
 * frontend in front, the screen off (#3544). It's a window of its own, so it would wait there over whatever is on screen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h800dp-port-mdpi")
class HiddenMenusTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val did = ArrayList<String>()
    private val store = EntityStore().apply {
        putLocal(EntityState("input_select.mode", "day", mapOf("friendly_name" to "Mode", "options" to listOf("day", "night"))))
        putLocal(EntityState("light.lamp", "off", mapOf("friendly_name" to "Lamp")))
    }

    private val bubble = """{"type": "custom:bubble-card", "card_type": "button", "entity": "light.lamp", "sub_button": [{"entity": "input_select.mode"MORE}]}"""
    private val tile = """{"type": "tile", "entity": "input_select.mode", "features": [{"type": "select-options"}]}"""

    /** Each way the button goes out of sight, and back. */
    private val hidings = mapOf<String, (VitroView, Boolean) -> Unit>(
        "another view" to { vv, hidden -> vv.navigateToView(if (hidden) "two" else "one") },
        "HA's frontend in front" to { vv, hidden -> vv.visibility = if (hidden) View.GONE else View.VISIBLE; vv.dashboardShown = !hidden },
        "the screensaver over it" to { vv, hidden -> vv.cover.set(hidden) },
        "asleep under black" to { vv, hidden -> vv.cover.setDark(hidden) },
        "the screen off" to { vv, hidden -> vv.activityShown = !hidden },
    )

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun idle(ms: Long = 0) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)
    private fun menu(): PopupWindow? = shadowOf(activity.application).latestPopupWindow?.takeIf { it.isShowing }

    private fun dashboard(card: String): VitroView {
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.holdFirstBuildForStatesMs = 0
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN }, callService = { domain, service, data, _ -> did += "$domain.$service ${data?.optString("option")}" })
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"path": "one", "cards": [$card]}, {"path": "two", "cards": [{"type": "markdown", "content": "Two"}]}]}""")), null)
        activity.setContentView(vv)
        showWindow(activity.window.decorView)
        idle()
        return vv
    }

    private fun button(vv: VitroView): View = all(vv).first { it is BubbleSubButtonView || it is HaSelectMenuBox }

    @Test fun aMenuClosesWithItsButtonOutOfSightAndAPickThenSendsNothing() {
        for (card in listOf(bubble.replace("MORE", ""), tile)) for ((how, hide) in hidings) {
            val vv = dashboard(card)
            val button = button(vv)
            assertTrue(button.performClick())
            idle()
            val row = menu()!!.dropdownRows()[1]
            hide(vv, true)
            assertTrue("$how: it's still attached", button.isAttachedToWindow)
            assertNull("$how: ${button.javaClass.simpleName}", menu())
            row.performClick()
            idle()
            assertEquals(how, emptyList<String>(), did)
            hide(vv, false)
            idle()
            assertNull("$how: it stays closed", menu())
            button.performClick()
            idle()
            assertTrue("$how: and opens again", menu() != null)
            menu()!!.dismiss()
        }
    }

    /** More Info left open keeps its cards going under the photos ([DashboardCover]), but a menu would be over them. */
    @Test fun theScreensaverClosesAMenuOverMoreInfoToo() {
        val vv = dashboard(tile)
        vv.openMoreInfo("input_select.mode")
        idle()
        assertTrue("under the open sheet its cards go on", vv.sheetOpen)
        button(vv).performClick()
        idle()
        assertTrue(menu() != null)
        vv.cover.set(true)
        assertNull(menu())
        button(vv).performClick()
        idle()
        assertNull("nor does one open under it", menu())
        vv.cover.set(false)
        button(vv).performClick()
        idle()
        assertTrue(menu() != null)
        menu()!!.dismiss()
    }

    /** With a double tap action the menu waits for a second tap, and the button can go meanwhile. */
    @Test fun aTapThatStillWaitsOpensNothingOnceItsButtonIsGone() {
        for ((how, hide) in hidings) {
            val vv = dashboard(bubble.replace("MORE", """, "double_tap_action": {"action": "more-info"}"""))
            val button = button(vv)
            for (a in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(0, SystemClock.uptimeMillis(), a, 18f, 18f, 0).let { button.dispatchTouchEvent(it); it.recycle() }
            idle(50)
            assertNull("$how: it waits", menu())
            hide(vv, true)
            idle(400)
            assertNull(how, menu())
            hide(vv, false)
            idle(400)
            assertNull("$how: nor later", menu())
        }
    }
}
