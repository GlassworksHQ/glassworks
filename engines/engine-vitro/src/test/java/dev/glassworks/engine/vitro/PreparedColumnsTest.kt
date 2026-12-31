/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.IdleViewPreparer
import dev.glassworks.engine.vitro.ui.MasonryColumnsLayout
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** Home Assistant deals a page's cards into columns as it opens. What's shown or hidden then decides, not hours before. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "w1024dp-h600dp-land-mdpi")
class PreparedColumnsTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    private fun idle(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    private fun page(store: EntityStore, prepare: Boolean): VitroView {
        val owner = VitroView(activity, store, Color.BLACK)
        owner.useTestSession(testSession(store = store))
        owner.resourcesList = emptyList()
        owner.idlePreparer.runWarmup = { it() }
        owner.idlePreparer.memoryInfo = {
            if (prepare) IdleViewPreparer.MemorySnapshot(1_024L shl 20, 128L shl 20, 2_048L shl 20, false)
            else IdleViewPreparer.MemorySnapshot(0, 0, 0, true)
        }
        activity.setContentView(owner, FrameLayout.LayoutParams(1024, 600))
        layout(owner)
        val light = """{"type":"custom:mushroom-light-card","entity":"light.a","show_brightness_control":true}"""
        val stack = """{"type":"vertical-stack","visibility":[{"condition":"state","entity":"input_boolean.home","state":"on"}],"cards":[$light,$light,$light]}"""
        val rest = (1..8).joinToString { """{"type":"markdown","content":"Card $it"}""" }
        owner.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"path":"home","cards":[]},{"path":"room","cards":[$stack,$rest]}]}""")), "home")
        idle(10_000)
        assertEquals(prepare, 1 in owner.viewCache.preparedViews)
        return owner
    }

    private fun layout(owner: VitroView) {
        owner.measure(View.MeasureSpec.makeMeasureSpec(1024, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        owner.layout(0, 0, 1024, 600)
    }

    private fun store(home: String) = EntityStore().apply {
        putLocal(EntityState("light.a", "on", mapOf("brightness" to 100, "supported_color_modes" to listOf("brightness"), "color_mode" to "brightness")))
        put(home)
    }

    private fun EntityStore.put(home: String) = putLocal(EntityState("input_boolean.home", home, emptyMap()))

    /** The cards in each column of the open page, by their text. */
    private fun VitroView.open(): List<List<String>> {
        navigateToView("room")
        layout(this)
        idle(1_000)
        fun find(v: View): MasonryColumnsLayout? = v as? MasonryColumnsLayout
            ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        val row = checkNotNull(find(viewCache.getValue(1)))
        return (0 until row.childCount).map { i ->
            val column = row.getChildAt(i) as ViewGroup
            (0 until column.childCount).map { k ->
                (column.getChildAt(k).getTag(R.id.vitro_card_config) as CardConfig).let { it.raw.optString("content").ifEmpty { it.type } }
            }
        }
    }

    @Test fun aPreparedPageHasTheColumnsOfOneThatOpensNow() {
        val before = page(store("off"), prepare = false).open()
        val now = page(store("on"), prepare = false).open()
        assertNotEquals("the stack moves the cards", before, now)
        val store = store("off")
        val owner = page(store, prepare = true)
        assertTrue(1 !in owner.viewCache.unfinished)
        store.put("on")
        idle(200)
        assertEquals(now, owner.open())
    }
}
