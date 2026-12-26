/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntityRowView
import dev.glassworks.engine.vitro.cards.HaSwitchView
import dev.glassworks.engine.vitro.cards.SwitchTouchTarget
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * `ha-switch`'s touch target (frontend 20261125.1): its label's `::before` is at least 40 × 40 px
 * (`--ha-switch-min-touch-size`) around the 38 × 20 switch, so a tap a few px off the track toggles it, where it used
 * to land on the row and open More Info. The switch itself keeps its size; a disabled one has no target.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class SwitchTouchTargetTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = ArrayList<String>()
    private val moreInfo = ArrayList<String>()
    private val dp get() = activity.resources.displayMetrics.density

    @After fun reset() {
        EntityRowView.enabled = true
    }

    private fun ctx(theme: ResolvedTheme) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = theme, resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { d, s, data, _ -> calls += "$d.$s ${data?.optString("entity_id")}" },
        navigate = {}, openMoreInfo = { moreInfo += it },
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun idle(ms: Long = 50) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun card(json: String, theme: ResolvedTheme = ThemeResolver.resolve(ThemeCatalog(), true)): EntitiesCardView {
        val root = FrameLayout(activity)
        activity.setContentView(root)
        val card = EntitiesCardView(ctx(theme), LovelaceParser.parseCard(JSONObject(json)))
        root.addView(card, FrameLayout.LayoutParams((464 * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
        repeat(3) { idle() }
        return card
    }

    /** A tap at ([dx], [dy]) dp from [sw]'s centre, sent where a finger's would go: to the window's root. */
    private fun tapNear(sw: View, dx: Float, dy: Float) {
        val at = IntArray(2)
        sw.getLocationInWindow(at)
        val x = at[0] + sw.width / 2f + dx * dp
        val y = at[1] + sw.height / 2f + dy * dp
        val root = sw.rootView
        val down = SystemClock.uptimeMillis()
        for ((action, t) in listOf(MotionEvent.ACTION_DOWN to down, MotionEvent.ACTION_UP to down + 60)) {
            val ev = MotionEvent.obtain(down, t, action, x, y, 0)
            root.dispatchTouchEvent(ev)
            ev.recycle()
            idle(60)
        }
        // A tap with no double tap runs on release; a hold's window and the click's post run out here.
        idle(600)
    }

    private fun switches(card: View) = all(card).filterIsInstance<HaSwitchView>()

    @Test
    fun aTapJustAboveOrBelowTheSwitchTogglesItInAOneViewRow() {
        store.putLocal(EntityState("switch.kettle", "off", mapOf("friendly_name" to "Kettle")))
        val card = card("""{"type": "entities", "entities": ["switch.kettle"]}""")
        val sw = switches(card).single()
        assertTrue("a one-view row", sw.parent is EntityRowView)
        // The switch keeps HA's 38 × 20: nothing about it is drawn bigger.
        assertEquals((38 * dp).toInt() to (20 * dp).toInt(), sw.width to sw.height)
        tapNear(sw, 0f, -15f) // 5 px above the track, inside the 40 px target
        assertEquals(listOf("switch.turn_on switch.kettle"), calls)
        assertTrue("no More Info: $moreInfo", moreInfo.isEmpty())
        calls.clear()
        store.putLocal(EntityState("switch.kettle", "off", mapOf("friendly_name" to "Kettle")))
        idle()
        tapNear(sw, 19.5f, 15f) // its bottom-right corner, 1 px past the track's end
        assertEquals(listOf("switch.turn_on switch.kettle"), calls)
        assertTrue(moreInfo.isEmpty())
    }

    @Test
    fun aTapOutsideTheTargetStillOpensMoreInfo() {
        store.putLocal(EntityState("switch.kettle", "off", mapOf("friendly_name" to "Kettle")))
        val sw = switches(card("""{"type": "entities", "entities": ["switch.kettle"]}""")).single()
        tapNear(sw, -60f, 0f) // on the row, well left of the switch
        assertEquals(listOf("switch.kettle"), moreInfo)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun aZeroWidthSwitchLeavesTheTapToItsRow() {
        store.putLocal(EntityState("switch.kettle", "off", mapOf("friendly_name" to "Kettle")))
        val catalog = ThemeCatalog.parse(JSONObject("""{"themes":{"Tiny":{"ha-entity-toggle-switch-width":"0px"}}}"""))
        val card = card("""{"type":"entities","entities":["switch.kettle"]}""", ThemeResolver.resolve(catalog, true, "Tiny"))
        val sw = switches(card).single()
        assertEquals(0, sw.width)
        assertTrue(sw.isEnabled && sw.isClickable && sw.visibility == View.VISIBLE)
        val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, sw.left - 10 * dp, sw.top + sw.height / 2f, 0)
        try {
            assertNull(SwitchTouchTarget().dispatch(sw.parent as ViewGroup, down))
        } finally {
            down.recycle()
        }
    }

    @Test
    fun aDisabledSwitchHasNoTarget() {
        // `label.disabled::before { pointer-events: none }`: an unavailable entity's row takes the tap.
        store.putLocal(EntityState("switch.kettle", "unavailable", mapOf("friendly_name" to "Kettle")))
        val sw = switches(card("""{"type": "entities", "entities": ["switch.kettle"]}""")).single()
        assertTrue(!sw.isEnabled)
        tapNear(sw, 0f, -15f)
        assertEquals(listOf("switch.kettle"), moreInfo)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun aRowOfViewsTakesTheSameTarget() {
        EntityRowView.enabled = false
        store.putLocal(EntityState("switch.kettle", "off", mapOf("friendly_name" to "Kettle")))
        val sw = switches(card("""{"type": "entities", "entities": ["switch.kettle"]}""")).single()
        assertTrue("a row of views", sw.parent !is EntityRowView)
        tapNear(sw, 0f, 15f)
        assertEquals(listOf("switch.turn_on switch.kettle"), calls)
        assertTrue(moreInfo.isEmpty())
    }

    @Test
    fun theHeaderToggleTakesItToo() {
        store.putLocal(EntityState("switch.kettle", "off", mapOf("friendly_name" to "Kettle")))
        store.putLocal(EntityState("switch.fan", "off", mapOf("friendly_name" to "Fan")))
        val card = card("""{"type": "entities", "title": "Kitchen", "entities": ["switch.kettle", "switch.fan"]}""")
        val header = switches(card).first { it.contentDescription == "Toggle entities" }
        tapNear(header, 0f, -15f)
        assertEquals(listOf("homeassistant.turn_on [\"switch.kettle\",\"switch.fan\"]"), calls)
    }
}
