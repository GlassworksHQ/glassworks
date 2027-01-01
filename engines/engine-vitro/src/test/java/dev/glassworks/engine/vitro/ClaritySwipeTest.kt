/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import dev.glassworks.engine.vitro.clarity.ClaritySwipe
import dev.glassworks.engine.vitro.clarity.VitroClarity
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1024dp-h600dp-land-mdpi")
class ClaritySwipeTest {
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    @Test fun sameGapAsWeb() {
        assertEquals(6, ClaritySwipe.swipeX(360, 1.0))
        assertEquals(360, ClaritySwipe.swipeX(720, 1.0))
        assertEquals(482, ClaritySwipe.swipeX(960, 1.5))
        assertEquals(343, ClaritySwipe.swipeX(1024, 1.0))
        assertEquals(640, ClaritySwipe.swipeX(1280, 1.0))
    }

    @Test fun roundedStartIsBetweenTheColumnAndTheFirstCard() {
        for (density in listOf(1.0, 1.33, 1.5, 1.5625, 2.0, 2.625, 2.8125)) {
            val dpi = Math.round(density * 160)
            RuntimeEnvironment.setQualifiers("w480dp-h480dp-${dpi}dpi")
            val controller = Robolectric.buildActivity(Activity::class.java).setup()
            try {
                val activity = controller.get()
                val store = EntityStore()
                val view = VitroView(activity, store, 0xFF000000.toInt()).apply {
                    holdFirstBuildForStatesMs = 0
                    useTestSession(accessToken = { FakeHaServer.TOKEN })
                }
                val harness = VitroClarity("http://homeassistant.local", view, store, "light")
                view.attachClarity(harness)
                activity.setContentView(view)
                val cards = JSONArray()
                repeat(12) { cards.put(JSONObject().put("type", "tile").put("entity", "switch.clarity_$it")) }
                val page = JSONObject().put("path", "light").put("cards", cards)
                view.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(page))), null)
                ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
                val rendered = ReflectionHelpers.callInstanceMethod<Map<Int, Pair<CardConfig, View>>>(harness, "currentCards")
                val card = rendered.values.first { it.second.isShown && it.second.width > 0 }.second
                val loc = IntArray(2)
                val left = IntArray(2)
                view.getLocationOnScreen(loc)
                card.getLocationOnScreen(left)
                val x = ClaritySwipe.swipeX(480, density)
                assertTrue("density $density, x=$x", x / density > 4 && x / density < 8)
                assertTrue("density $density, card starts at ${left[0]}", loc[0] + x < left[0])
                ClaritySwipe.checkSwipeStart(view, rendered.values, loc[0] + x, loc[1] + view.height * 85 / 100)
            } finally {
                controller.pause().stop().destroy()
            }
        }
    }

    @Test fun allowsTheGutterAndRefusesCardsAndOverlays() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        val view = VitroView(activity, store, 0xFF000000.toInt()).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(accessToken = { FakeHaServer.TOKEN })
        }
        val lines = mutableListOf<String>()
        val harness = VitroClarity("http://homeassistant.local", view, store, "light", log = { lines.add(it) })
        view.attachClarity(harness)
        activity.setContentView(view)
        val cards = JSONArray()
        repeat(40) { cards.put(JSONObject().put("type", "tile").put("entity", "switch.clarity_$it")) }
        val page = JSONObject().put("path", "light").put("cards", cards)
        view.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(page))), null)
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        val y = loc[1] + view.height * 85 / 100
        assertEquals(1024, view.width)
        val rendered = ReflectionHelpers.callInstanceMethod<Map<Int, Pair<CardConfig, View>>>(harness, "currentCards")
        ClaritySwipe.checkSwipeStart(view, rendered.values, loc[0] + ClaritySwipe.swipeX(view.width, 1.0), y)
        // A stationary gesture on a checked start still leaves the next swipe measurable.
        ReflectionHelpers.setField(harness, "c", JSONObject("""{"PHASES":{"repositionStillMs":0,"swipeWaitMs":0,"swipeMs":300}}"""))
        fun swipe(i: Int) {
            ReflectionHelpers.callInstanceMethod<Unit>(harness, "swipe", ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType!!, i))
        }
        swipe(0)
        // No room below the start: a stationary gesture is an edge sample.
        val scroll = view.currentScroll()!!
        val content = scroll.getChildAt(0)
        val bottom = content.bottom
        content.layout(content.left, content.top, content.right, content.top + scroll.height)
        swipe(1)
        content.layout(content.left, content.top, content.right, bottom)
        val steps = lines.map { JSONObject(it.removePrefix("GWPERF ")) }.filter { it.getString("t") == "step" }
        assertEquals(listOf(0 to false, 0 to true), steps.map { it.getInt("scrolled_px") to it.getBoolean("hit_edge") })
        // Use the center of a rendered tile. A fixed y can also fall in a horizontal gap.
        val tile = rendered.values.first { it.second.isShown && it.second.height > 0 }.second
        val point = IntArray(2)
        tile.getLocationOnScreen(point)
        assertThrows(IllegalStateException::class.java) {
            ClaritySwipe.checkSwipeStart(view, rendered.values, point[0] + tile.width / 2, point[1] + tile.height / 2)
        }
        val button = View(activity).apply { isClickable = true }
        view.overlayLayer.visibility = View.VISIBLE
        view.overlayLayer.addView(button)
        button.layout(330, 0, 360, view.height)
        assertThrows(IllegalStateException::class.java) { ClaritySwipe.checkSwipeStart(view, rendered.values, loc[0] + 343, y) }
    }
}
