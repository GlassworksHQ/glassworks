/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.StateTimesTip
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** "Last changed" and "Last updated" over a More Info row's time (`state-info.ts`, frontend 20261125.5, #3700). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w800dp-h1280dp-port-mdpi")
class StateTimesTipTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val now = 1_800_000_000_000L

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().map { it.text.toString() }

    private fun state(id: String, changed: Long, updated: Long) = EntityState(id, "20", mapOf("friendly_name" to "It", "min" to 0, "max" to 100, "mode" to "slider"),
        lastChanged = now / 1000.0 - changed, lastUpdated = now / 1000.0 - updated)

    private fun open(id: String): MoreInfoSheet {
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, now = { now },
        )
        val sheet = MoreInfoSheet(ctx) {}
        activity.setContentView(sheet)
        sheet.show(id)
        ShadowLooper.idleMainLooper()
        return sheet
    }

    /** The words of the popup on screen, or none. */
    private fun tip(): List<String> = shadowOf(activity.application).latestPopupWindow?.takeIf { it.isShowing }?.let { texts(it.contentView) }.orEmpty()

    @Test fun aTapOnTheTimeShowsBothAndAnotherHidesThem() {
        for (id in listOf("sensor.a", "number.a", "weather.home")) {
            fun reading(updated: Long): EntityState {
                val reading = state(id, 7_200, updated)
                return if (id == "weather.home") reading.copy(state = "sunny") else reading
            }
            store.putLocal(reading(300))
            val sheet = open(id)
            val time = all(sheet).filterIsInstance<TextView>().first { it.isShown && it.text.toString() == "2 hours ago" }
            assertEquals(emptyList<String>(), tip())
            time.performClick()
            assertEquals(id, listOf("Last changed:", "2 hours ago", "Last updated:", "5 minutes ago"), tip())
            // It follows the entity while it's up.
            store.putLocal(reading(60))
            ShadowLooper.idleMainLooper()
            assertEquals("1 minute ago", tip().last())
            time.performClick()
            assertEquals(emptyList<String>(), tip())
            time.performClick()
            assertTrue(tip().isNotEmpty())
            activity.setContentView(View(activity))
            assertEquals("gone with its dialog", emptyList<String>(), tip())
        }
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun itGrowsWithItsWords() {
        store.putLocal(state("sensor.a", 7_200, 0))
        val time = all(open("sensor.a")).filterIsInstance<TextView>().first { it.isShown && it.text.toString() == "2 hours ago" }
        time.performClick()
        val popup = shadowOf(activity.application).latestPopupWindow!!
        val narrow = popup.width
        store.putLocal(state("sensor.a", 7_200, 45 * 60))
        ShadowLooper.idleMainLooper()
        assertEquals("45 minutes ago", tip().last())
        val any = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        popup.contentView.measure(any, any)
        assertTrue(popup.width > narrow)
        assertEquals(popup.contentView.measuredWidth, popup.width)
    }

    @Test fun itStaysOnTheScreen() {
        // Over the time, centered on it; under it at the top; within the sides.
        assertEquals(60 to 42, StateTimesTip.place(middle = 160, top = 100, height = 20, w = 200, h = 50, screenW = 480, screenH = 480, gap = 8))
        assertEquals(60 to 48, StateTimesTip.place(middle = 160, top = 20, height = 20, w = 200, h = 50, screenW = 480, screenH = 480, gap = 8))
        assertEquals(0 to 42, StateTimesTip.place(middle = 40, top = 100, height = 20, w = 200, h = 50, screenW = 480, screenH = 480, gap = 8))
        assertEquals(280 to 42, StateTimesTip.place(middle = 460, top = 100, height = 20, w = 200, h = 50, screenW = 480, screenH = 480, gap = 8))
    }

    @Test fun anEntityWithoutATimeHasNone() {
        store.putLocal(EntityState("sensor.a", "20", mapOf("friendly_name" to "It")))
        val sheet = open("sensor.a")
        all(sheet).filterIsInstance<TextView>().filter { it.isClickable && it.text.isEmpty() }.forEach { it.performClick() }
        assertFalse(tip().isNotEmpty())
    }
}
