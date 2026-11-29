/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.MushroomLightCardView
import dev.glassworks.engine.vitro.cards.MushroomVacuumCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * Where Mushroom 5.3.0's cards with controls put their parts (`shared/card.ts`, `shared/state-item.ts`,
 * `utils/card-styles.ts`, `utils/base-card.ts`), for the parity bugs the harness found: the horizontal row's halves
 * (#1013), a vacuum card without commands (#1040), and a collapsible card's grid rows following its state (#1023).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MushroomShellLayoutTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun put(id: String, state: String, attrs: Map<String, Any?> = emptyMap()) {
        store.putLocal(EntityState(id, state, mapOf("friendly_name" to id.substringAfter('.')) + attrs))
        ShadowLooper.idleMainLooper()
    }

    /** Lays [v] out [w] px wide, as tall as it wants. */
    private fun layout(v: View, w: Int) {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, w, v.measuredHeight)
    }

    private fun leftIn(root: View, v: View): Int {
        var x = 0
        var cur: View? = v
        while (cur != null && cur !== root) { x += cur.left; cur = cur.parent as? View }
        return x
    }

    private fun density() = activity.resources.displayMetrics.density

    /**
     * `layout: horizontal`: mushroom-card's halves are `flex: 1` with a 0 basis, and the actions keep their 10 px end
     * padding in a border box, so the state item gets (width - 10) / 2 and the slider runs from there to 10 px before
     * the end (HA: a 400 px card's slider from 195 to 390 px).
     */
    @Test
    fun theHorizontalSliderStartsWhereMushroomsHalvesSplitTheRow() {
        put("light.kitchen", "on", mapOf("supported_color_modes" to listOf("brightness"), "brightness" to 166))
        val card = MushroomLightCardView(ctx(), card("""{"type": "custom:mushroom-light-card", "entity": "light.kitchen", "layout": "horizontal", "show_brightness_control": true}"""))
        val w = (400 * density()).toInt()
        layout(card, w)
        val slider = all(card).filterIsInstance<HaHorizontalSliderView>().single()
        val left = leftIn(card, slider) / density()
        assertEquals(195f, left, 1f)
        assertEquals(390f, left + slider.width / density(), 1f)
    }

    /**
     * A vacuum card without `commands` has no actions block (`isCommandsControlVisible`): in its one 56 px grid row the
     * state item keeps the whole height, and the state line under the name ends inside its 10 px padding. With
     * commands, the 42 px controls and their 12 px below come under the state item.
     */
    @Test
    fun aVacuumWithoutCommandsKeepsItsStateLineInsideItsOneRow() {
        put("vacuum.robot", "docked", mapOf("supported_features" to (8192 or 16)))
        val plain = MushroomVacuumCardView(ctx(), card("""{"type": "custom:mushroom-vacuum-card", "entity": "vacuum.robot"}"""))
        val w = (300 * density()).toInt()
        val h = (56 * density()).toInt()
        plain.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        plain.layout(0, 0, w, h)
        val state = all(plain).filterIsInstance<TextView>().single { it.text == "Docked" }
        var bottom = state.bottom
        var cur = state.parent as View
        while (cur !== plain) { bottom += cur.top; cur = cur.parent as View }
        assertTrue("the state line ends at ${bottom / density()} px, inside the row's 46", bottom / density() <= 46.5f)
        val withCommands = MushroomVacuumCardView(ctx(), card("""{"type": "custom:mushroom-vacuum-card", "entity": "vacuum.robot", "commands": ["start_pause", "return_home"]}"""))
        val controls = all(withCommands).filter { it.contentDescription == "Start" || it.contentDescription == "Return home" }
        assertEquals(2, controls.size)
        fun shownIn(root: View, v: View): Boolean {
            var cur: View? = v
            while (cur != null && cur !== root) { if (cur.visibility != View.VISIBLE) return false; cur = cur.parent as? View }
            return true
        }
        assertTrue(controls.all { shownIn(withCommands, it) })
        assertTrue(all(plain).none { it.contentDescription == "Start" })
    }

    /**
     * `collapsible_controls`: `getGridOptions` counts the controls' row only while the entity is active, and HA's grid
     * sizes the slot again on every state: 2 rows (120 px) while the light is on, 1 (56 px) once it's off, 2 again.
     */
    @Test
    fun aCollapsibleCardsGridSlotFollowsItsEntitysState() {
        val dims = mapOf("supported_color_modes" to listOf("brightness"), "brightness" to 166)
        put("light.pendant", "on", dims)
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.contextFactory = { theme ->
            VitroCardContext(
                context = activity, haBase = FakeHaServer.BASE, store = store, theme = theme, resources = emptyList(),
                accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
                fetchHistory = { _, _, done -> done(emptyMap()) }, subscribeTemplate = { _, _ -> {} },
            )
        }
        val cards = JSONArray().put(JSONObject("""{"type": "custom:mushroom-light-card", "entity": "light.pendant", "collapsible_controls": true, "show_brightness_control": true}"""))
        val view = JSONObject().put("type", "sections").put("title", "Home")
            .put("sections", JSONArray().put(JSONObject().put("type", "grid").put("cards", cards)))
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(view))), null)
        activity.setContentView(vv)
        fun slot(): HaGridLayout.LayoutParams {
            drawAll(vv)
            var v: View = all(vv).filterIsInstance<MushroomLightCardView>().single()
            while (v.layoutParams !is HaGridLayout.LayoutParams) v = v.parent as View
            return v.layoutParams as HaGridLayout.LayoutParams
        }
        fun rowsAndHeight() = slot().let { it.rowSpan to (it.fixedHeight ?: -1) / density() }
        assertEquals(2 to 120f, rowsAndHeight())
        put("light.pendant", "off", dims)
        assertEquals(1 to 56f, rowsAndHeight())
        put("light.pendant", "on", dims)
        assertEquals(2 to 120f, rowsAndHeight())
    }

    private fun drawAll(v: View) {
        ShadowLooper.idleMainLooper()
        v.measure(View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 1440, 720)
        val bmp = Bitmap.createBitmap(1440, 720, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        bmp.recycle()
        ShadowLooper.idleMainLooper()
    }
}
