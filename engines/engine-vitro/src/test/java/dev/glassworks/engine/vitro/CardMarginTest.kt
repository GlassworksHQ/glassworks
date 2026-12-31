/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.LayerPool
import dev.glassworks.engine.vitro.ui.MarginCardFrame
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CardMarginTest {
    private fun densities(check: (Activity) -> Unit) {
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("w960dp-h480dp-land-${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { check(it.get()) }
        }
    }

    private fun dashboard(activity: Activity, view: String, version: String = "2026.12.4"): VitroView {
        val store = EntityStore().apply {
            putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")))
            putLocal(EntityState("binary_sensor.door", "off", emptyMap()))
            putLocal(EntityState("todo.shopping", "0", emptyMap()))
            putLocal(EntityState("sensor.hall", "21.4", mapOf("friendly_name" to "Hall")))
        }
        val page = VitroView(activity, store, 0xFF000000.toInt()).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(haConfig = { JSONObject().put("version", version) })
            setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[$view]}""")), null)
        }
        activity.setContentView(page)
        ShadowLooper.idleMainLooper()
        val m = activity.resources.displayMetrics
        page.measure(MeasureSpec.makeMeasureSpec(m.widthPixels, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(m.heightPixels, MeasureSpec.EXACTLY))
        page.layout(0, 0, page.measuredWidth, page.measuredHeight)
        return page
    }

    private val tile = """{"type":"tile","entity":"light.desk"}"""
    private val clock = """{"type":"clock","clock_size":"medium"}"""
    private val shown = """[{"condition":"state","entity":"light.desk","state":"on"}]"""

    private fun mod(card: String, margin: String = "24px 0 0", border: Int = 1) =
        JSONObject(card).put("card_mod", JSONObject().put("style", "ha-card { margin: $margin; border-width: ${border}px; }")).toString()

    private fun section(cards: String) = """{"type":"sections","sections":[{"type":"grid","cards":[$cards]}]}"""
    private fun cell(card: String, rows: Any) = JSONObject(card).put("grid_options", JSONObject().put("columns", 12).put("rows", rows)).toString()
    private fun frames(v: View) = ParityViews.all(v).filterIsInstance<MarginCardFrame>().toList()

    @Test
    fun sideMarginsNeedOnlyTheNaturalMeasure() = densities { activity ->
        for (card in listOf(clock, tile)) {
            val page = dashboard(activity, section(cell(mod(card, "0 8px"), "auto")))
            val frame = frames(page).single()
            val surface = frame.inner as CardSurface
            val before = surface.measures
            frame.forceLayout()
            surface.forceLayout()
            frame.measure(MeasureSpec.makeMeasureSpec(frame.width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            assertEquals(card, 1, surface.measures - before)
            assertEquals(frame.measuredWidth - 2 * (8 * activity.resources.displayMetrics.density).roundToInt(), surface.measuredWidth)
        }
    }

    @Test
    fun theCardStaysAwakeWhileItsOverhangIsOnScreen() = densities { activity ->
        val pushed = mod(clock, "620px 0 0")
        val group = """{"type":"horizontal-stack","cards":[$pushed]}"""
        for (first in listOf(pushed, group)) {
            val cards = cell(first, 2) + "," + List(12) { cell(tile, 2) }.joinToString()
            val page = dashboard(activity, section(cards))
            val scroll = requireNotNull(page.currentScroll())
            val cull = requireNotNull(page.currentCull())
            val frame = frames(page).single()
            val root = generateSequence<View>(frame) { it.parent as? View }.first { it.parent is HaGridLayout }
            assertTrue(LayerPool.spillsPastCard(root))
            scroll.scrollTo(0, frame.paddingTop)
            cull.update()
            assertTrue("visible past the slot", !cull.skips(root))
            scroll.scrollTo(0, scroll.getChildAt(0).height)
            cull.update()
            assertTrue("off screen", cull.skips(root))
        }
    }
}
