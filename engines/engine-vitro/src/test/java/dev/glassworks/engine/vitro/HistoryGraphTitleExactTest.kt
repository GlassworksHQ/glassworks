/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.GraphWork
import dev.glassworks.engine.vitro.cards.HistoryGraphCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowPausedLooper
import java.util.concurrent.TimeUnit

/**
 * A history graph's exact height with a title (#2475's after table, batch b551a). HA's `h1.card-header` line is
 * `--ha-line-height-condensed`, 28.8 CSS px: 43.2 device px at 1.5x, where Vitro's view draws 43. The card's exact
 * height counted its chart's fraction but not this one, so it was 0.2 px short. Beside a fixed-row section, which now
 * reports its height, the row took that short height, and every row under it was a px high (2441 where GeckoView
 * draws 2442).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h1600dp-port-hdpi")
class HistoryGraphTitleExactTest {
    /** How far past its whole px the card's exact height is, for a history graph with [title] (none: null). */
    private fun pastWhole(title: String?): Float {
        val store = EntityStore().apply {
            putLocal(EntityState("sensor.pressure", "1017", mapOf("friendly_name" to "Living room", "unit_of_measurement" to "hPa")))
        }
        val now = VitroClock.now()
        val history = JSONObject().put("states", JSONObject().put("sensor.pressure", JSONArray()
            .put(JSONObject().put("s", "1015").put("lu", (now - 3_600_000L) / 1000.0))
            .put(JSONObject().put("s", "1017").put("lu", (now - 600_000L) / 1000.0))))
        val card = """{"type":"history-graph",${title?.let { "\"title\":\"$it\"," } ?: ""}"entities":["sensor.pressure"]}"""
        val view = """{"type":"sections","max_columns":1,"sections":[{"type":"grid","cards":[$card]}]}"""
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val vitro = VitroView(controller.get(), store, 0xFF000000.toInt())
            val unsubscribe: () -> Unit = {}
            vitro.useTestSession(testSession(store = store, subscribeWs = { msg, onEvent, _ ->
                if (msg.optString("type") == "history/stream") onEvent(history)
                unsubscribe
            }))
            vitro.holdFirstBuildForStatesMs = 0
            controller.get().setContentView(vitro)
            vitro.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[$view]}""")), null)
            val w = 720
            val h = 2400
            repeat(3) {
                idleWithGraphWork()
                vitro.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
                vitro.layout(0, 0, w, h)
            }
            val graph = ParityViews.all(vitro).filterIsInstance<HistoryGraphCardView>().single()
            return graph.exactHeightPx - graph.measuredHeight
        }
    }

    /** The main looper run until the graph thread has handed back every job. */
    private fun idleWithGraphWork() {
        val main = ShadowLooper.getShadowMainLooper() as ShadowPausedLooper
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        do {
            main.idle()
            if (GraphWork.pending.get() == 0) break
            main.poll(50)
        } while (System.nanoTime() < deadline)
        main.idle()
    }

    @Test fun aTitledHistoryGraphCountsItsTitlesExactLine() {
        val plain = pastWhole(null)
        assertFalse("an untitled card reports its chart's exact height", plain.isNaN())
        // The title's 43.2 px line where the view's is 43.
        assertEquals(0.2f, pastWhole("Pressure") - plain, 0.01f)
    }

    @Test fun anUntitledHistoryGraphIsItsChartsExactHeight() {
        // 720 px wide, one column: HA's card is 464 CSS px wide, its chart half of 464 - 2/1.5 - 32 = 430.67, 215.33 CSS
        // px: 323.0 device px, which the view draws whole, so nothing past it. No title adds nothing.
        assertEquals(PLAIN_PAST_WHOLE, pastWhole(null), 0.01f)
    }

    /** Run 50730315896, b003. The 36 tracks span 746.7 device px, drawn at 747. */
    private fun checkSection(split: Boolean, expected: Float) {
        val store = EntityStore()
        val states = JSONObject()
        val entities = JSONArray()
        fun series(id: String, name: String, value: String, unit: String? = null, device: String? = null) {
            entities.put(id)
            store.putLocal(EntityState(id, value, buildMap {
                put("friendly_name", name)
                if (unit != null) put("unit_of_measurement", unit)
                if (device != null) put("device_class", device)
            }))
            states.put(id, JSONArray().put(JSONObject().put("s", value).put("lu", (VitroClock.now() - 600_000L) / 1000.0)))
        }
        if (split) {
            series("sensor.office", "Office", "47", "%", "humidity")
            series("sensor.phone", "Phone", "88", "%", "battery")
            series("sensor.bedroom", "Bedroom", "54", "%", "humidity")
        } else {
            series("binary_sensor.office", "Occupancy", "on")
            series("binary_sensor.door", "Front door", "off")
            series("sensor.temperature", "Temperature", "21", "°C", "temperature")
        }
        val config = JSONObject().put("type", "history-graph").put("entities", entities)
            .put("split_device_classes", split).put("label_position", "below")
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val unsubscribe: () -> Unit = {}
            val session = testSession(store = store, touch = false, subscribeWs = { msg, onEvent, _ ->
                if (msg.optString("type") == "history/stream") onEvent(JSONObject().put("states", states))
                unsubscribe
            })
            val card = HistoryGraphCardView(testContext(activity, session = session), LovelaceParser.parseCard(config))
            val section = HaGridLayout(activity, 36, 12, 12, stretch = true)
            section.addView(card, HaGridLayout.LayoutParams(36, full = true))
            activity.setContentView(FrameLayout(activity).apply { addView(section, 747, FrameLayout.LayoutParams.WRAP_CONTENT) })
            repeat(3) {
                idleWithGraphWork()
                section.measure(MeasureSpec.makeMeasureSpec(747, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
                section.layout(0, 0, 747, section.measuredHeight)
            }
            assertEquals(expected, card.exactHeightPx, 0.01f)
            assertEquals(Math.round(expected), card.measuredHeight)
            assertEquals(expected, section.exactHeightPx, 0.01f)
            // On the same dashboard the 48-track, 672 CSS px section has no fraction.
            section.columns = 48
            section.measure(MeasureSpec.makeMeasureSpec(1008, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            assertEquals(if (split) 1131f else 847f, section.exactHeightPx, 0.01f)
        }
    }

    @Test fun timelineAndLineKeepTheFractionAtTheLegend() = checkSection(false, 716.35f)

    @Test fun splitChartsRoundTheirCombinedHeightOnce() = checkSection(true, 869.7f)

    private companion object {
        const val PLAIN_PAST_WHOLE = 0f
    }
}
