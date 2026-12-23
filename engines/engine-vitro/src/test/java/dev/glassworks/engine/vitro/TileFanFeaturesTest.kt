/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.FeatureColumn
import dev.glassworks.engine.vitro.cards.HaControlSelect
import dev.glassworks.engine.vitro.cards.HaSelectMenuBox
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroSession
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
class TileFanFeaturesTest {
    private data class ServiceCall(val domain: String, val service: String, val data: JSONObject?)

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun featureView(tile: View, type: String): View =
        all(tile).first { it.tag == "tile-feature:$type" }

    private fun newSession(store: EntityStore, calls: MutableList<ServiceCall>): VitroSession = testSession(
        store = store,
        haConfig = { JSONObject().put("version", "2026.12.0") },
        callService = { d, s, data, _ -> calls += ServiceCall(d, s, data) },
    )

    private fun tile(activity: Activity, store: EntityStore, session: VitroSession, json: String): TileCardView =
        TileCardView(testContext(activity, store, session = session), LovelaceParser.parseCard(JSONObject(json)))

    @Test
    fun wrongDomainIsHiddenForEveryFanFeature() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore().apply {
            putLocal(EntityState("lock.front", "locked", mapOf("supported_features" to 255)))
            putLocal(EntityState("climate.hall", "heat", mapOf("supported_features" to 255, "preset_modes" to listOf("eco", "boost"))))
            putLocal(EntityState("switch.fan_plug", "on", mapOf("supported_features" to 255)))
        }
        val calls = mutableListOf<ServiceCall>()
        val session = newSession(store, calls)

        for (feature in listOf("fan-direction", "fan-oscillate", "fan-preset-modes")) {
            for (wrong in listOf("lock.front", "climate.hall", "switch.fan_plug")) {
                val t = tile(activity, store, session, """{"type":"tile","entity":"$wrong","features":[{"type":"$feature"}]}""")
                assertEquals("$feature must hide on $wrong", View.GONE, featureView(t, feature).visibility)
            }
        }
        assertTrue(calls.isEmpty())
    }

    @Test
    fun fanDirectionSendsSetDirectionAndHandlesNullAndUnavailable() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        val calls = mutableListOf<ServiceCall>()
        val session = newSession(store, calls)

        // Missing DIRECTION bit (4) hides feature.
        store.putLocal(EntityState("fan.plain", "on", mapOf("supported_features" to 1)))
        val hidden = tile(activity, store, session, """{"type":"tile","entity":"fan.plain","features":[{"type":"fan-direction"}]}""")
        assertEquals(View.GONE, featureView(hidden, "fan-direction").visibility)

        // Supported fan with null direction sends nothing on bind and accepts forward/reverse taps.
        store.putLocal(EntityState("fan.ceiling", "on", mapOf("supported_features" to 4, "direction" to null)))
        val t = tile(activity, store, session, """{"type":"tile","entity":"fan.ceiling","features":[{"type":"fan-direction"}]}""")
        val select = featureView(t, "fan-direction") as HaControlSelect
        assertEquals(View.VISIBLE, select.visibility)
        assertEquals(2, select.childCount)
        assertTrue(calls.isEmpty())

        select.getChildAt(1).performClick() // reverse
        assertEquals(1, calls.size)
        assertEquals("fan", calls[0].domain)
        assertEquals("set_direction", calls[0].service)
        assertEquals("fan.ceiling", calls[0].data?.optString("entity_id"))
        assertEquals("reverse", calls[0].data?.optString("direction"))

        // Tapping already-current direction sends nothing.
        calls.clear()
        store.putLocal(EntityState("fan.ceiling", "on", mapOf("supported_features" to 4, "direction" to "reverse")))
        ShadowLooper.idleMainLooper()
        select.getChildAt(1).performClick()
        assertTrue(calls.isEmpty())

        // Unavailable sends nothing.
        store.putLocal(EntityState("fan.ceiling", "unavailable", mapOf("supported_features" to 4, "direction" to "reverse")))
        ShadowLooper.idleMainLooper()
        select.getChildAt(0).performClick()
        assertTrue(calls.isEmpty())
    }

    @Test
    fun fanOscillateSendsBooleanOscillateAndHandlesNullAndUnavailable() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        val calls = mutableListOf<ServiceCall>()
        val session = newSession(store, calls)

        // Missing OSCILLATE bit (2) hides feature.
        store.putLocal(EntityState("fan.fixed", "on", mapOf("supported_features" to 1)))
        val hidden = tile(activity, store, session, """{"type":"tile","entity":"fan.fixed","features":[{"type":"fan-oscillate"}]}""")
        assertEquals(View.GONE, featureView(hidden, "fan-oscillate").visibility)

        // Supported fan with oscillating=null starts as "no" and sends nothing on bind.
        store.putLocal(EntityState("fan.tower", "on", mapOf("supported_features" to 2, "oscillating" to null)))
        val t = tile(activity, store, session, """{"type":"tile","entity":"fan.tower","features":[{"type":"fan-oscillate"}]}""")
        val select = featureView(t, "fan-oscillate") as HaControlSelect
        assertEquals(View.VISIBLE, select.visibility)
        assertEquals(2, select.childCount)
        assertTrue(calls.isEmpty())

        // Option 1 is "yes", option 0 is "no".
        select.getChildAt(1).performClick()
        assertEquals(1, calls.size)
        assertEquals("fan", calls[0].domain)
        assertEquals("oscillate", calls[0].service)
        assertEquals("fan.tower", calls[0].data?.optString("entity_id"))
        assertEquals(true, calls[0].data?.opt("oscillating"))

        calls.clear()
        store.putLocal(EntityState("fan.tower", "on", mapOf("supported_features" to 2, "oscillating" to true)))
        ShadowLooper.idleMainLooper()
        select.getChildAt(1).performClick() // already true -> no-op
        assertTrue(calls.isEmpty())
        select.getChildAt(0).performClick() // false
        assertEquals(1, calls.size)
        assertEquals(false, calls[0].data?.opt("oscillating"))

        // Unavailable sends nothing.
        calls.clear()
        store.putLocal(EntityState("fan.tower", "unavailable", mapOf("supported_features" to 2, "oscillating" to false)))
        ShadowLooper.idleMainLooper()
        select.getChildAt(1).performClick()
        assertTrue(calls.isEmpty())
    }

    @Test
    fun fanPresetModesSupportsIconsDropdownFilterAndNull() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        val calls = mutableListOf<ServiceCall>()
        val session = newSession(store, calls)

        // Missing PRESET_MODE bit (8) hides feature.
        store.putLocal(EntityState("fan.basic", "on", mapOf("supported_features" to 1, "preset_modes" to listOf("auto", "sleep"))))
        val hidden = tile(activity, store, session, """{"type":"tile","entity":"fan.basic","features":[{"type":"fan-preset-modes"}]}""")
        assertEquals(View.GONE, featureView(hidden, "fan-preset-modes").visibility)

        // Icons style with preset_modes filter keeps only configured modes in configured order.
        store.putLocal(
            EntityState(
                "fan.purifier",
                "on",
                mapOf("supported_features" to 8, "preset_modes" to listOf("auto", "sleep", "turbo"), "preset_mode" to null),
            ),
        )
        val tIcons = tile(
            activity,
            store,
            session,
            """{"type":"tile","entity":"fan.purifier","features":[{"type":"fan-preset-modes","style":"icons","preset_modes":["turbo","auto","missing"]}]}""",
        )
        val select = featureView(tIcons, "fan-preset-modes") as HaControlSelect
        assertEquals(View.VISIBLE, select.visibility)
        assertEquals(2, select.childCount)
        assertTrue(calls.isEmpty())

        select.getChildAt(0).performClick() // turbo
        assertEquals(1, calls.size)
        assertEquals("fan", calls[0].domain)
        assertEquals("set_preset_mode", calls[0].service)
        assertEquals("fan.purifier", calls[0].data?.optString("entity_id"))
        assertEquals("turbo", calls[0].data?.optString("preset_mode"))

        // Default style is dropdown (`HaSelectMenuBox`).
        val tDrop = tile(
            activity,
            store,
            session,
            """{"type":"tile","entity":"fan.purifier","features":[{"type":"fan-preset-modes"}]}""",
        )
        val menu = featureView(tDrop, "fan-preset-modes") as HaSelectMenuBox
        assertEquals(View.VISIBLE, menu.visibility)
        assertTrue(menu.isEnabled)

        // Unavailable disables dropdown.
        store.putLocal(
            EntityState(
                "fan.purifier",
                "unavailable",
                mapOf("supported_features" to 8, "preset_modes" to listOf("auto", "sleep"), "preset_mode" to "auto"),
            ),
        )
        ShadowLooper.idleMainLooper()
        assertFalse(menu.isEnabled)
    }

    @Test
    fun fanDirectionAndOscillateRevertOnRefusalAndHandleOffUnknownAndA11y() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        val calls = mutableListOf<ServiceCall>()
        val replies = mutableListOf<(Boolean) -> Unit>()
        val session = testSession(
            store = store,
            haConfig = { JSONObject().put("version", "2026.12.0") },
            callService = { d, s, data, _ -> calls += ServiceCall(d, s, data) },
            callServiceThen = { d, s, data, _, done ->
                calls += ServiceCall(d, s, data)
                replies += done
            },
        )

        store.putLocal(
            EntityState(
                "fan.tower",
                "on",
                mapOf("supported_features" to 15, "direction" to "forward", "oscillating" to false, "preset_modes" to listOf("auto", "sleep"), "preset_mode" to "auto"),
            ),
        )
        val t = tile(
            activity,
            store,
            session,
            """{"type":"tile","entity":"fan.tower","features":[{"type":"fan-direction"},{"type":"fan-oscillate"},{"type":"fan-preset-modes"}]}""",
        )
        activity.setContentView(FrameLayout(activity).apply { addView(t, FrameLayout.LayoutParams(400, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        t.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.AT_MOST))
        t.layout(0, 0, 400, t.measuredHeight)
        ShadowLooper.idleMainLooper()

        val dirSelect = featureView(t, "fan-direction") as HaControlSelect
        val oscSelect = featureView(t, "fan-oscillate") as HaControlSelect
        val presetMenu = featureView(t, "fan-preset-modes") as HaSelectMenuBox

        // Accessibility names on controls and options.
        assertTrue(dirSelect.contentDescription?.toString()?.isNotBlank() == true)
        assertEquals("Forward", dirSelect.getChildAt(0).contentDescription.toString())
        assertEquals("Reverse", dirSelect.getChildAt(1).contentDescription.toString())
        assertEquals("Oscillate", oscSelect.contentDescription.toString())
        assertEquals("No", oscSelect.getChildAt(0).contentDescription.toString())
        assertEquals("Yes", oscSelect.getChildAt(1).contentDescription.toString())
        assertTrue(presetMenu.contentDescription?.toString()?.isNotBlank() == true)

        // Refused fan.set_direction reverts optimistic state back to forward.
        dirSelect.getChildAt(1).performClick() // reverse
        assertEquals(listOf("set_direction"), calls.map { it.service })
        assertEquals("reverse", store["fan.tower"]?.attributes?.get("direction"))
        replies.removeAt(0)(false)
        ShadowLooper.idleMainLooper()
        assertEquals("forward", store["fan.tower"]?.attributes?.get("direction"))

        // Refused fan.oscillate reverts optimistic state back to false.
        calls.clear()
        oscSelect.getChildAt(1).performClick() // true
        assertEquals(listOf("oscillate"), calls.map { it.service })
        assertEquals(true, store["fan.tower"]?.attributes?.get("oscillating"))
        replies.removeAt(0)(false)
        ShadowLooper.idleMainLooper()
        assertEquals(false, store["fan.tower"]?.attributes?.get("oscillating"))

        // Picking from the preset dropdown sends fan.set_preset_mode.
        calls.clear()
        presetMenu.performClick()
        ShadowLooper.idleMainLooper()
        val rows = activity.shownDropdown().dropdownRows()
        assertEquals(2, rows.size)
        rows[1].performClick() // sleep
        ShadowLooper.idleMainLooper()
        assertEquals(1, calls.size)
        assertEquals("fan", calls[0].domain)
        assertEquals("set_preset_mode", calls[0].service)
        assertEquals("sleep", calls[0].data?.optString("preset_mode"))
        replies.removeAt(0)(true)

        // Off and unknown fans stay visible, enabled, and still send commands.
        for (st in listOf("off", "unknown")) {
            calls.clear()
            store.putLocal(
                EntityState(
                    "fan.tower",
                    st,
                    mapOf("supported_features" to 15, "direction" to "forward", "oscillating" to false, "preset_modes" to listOf("auto", "sleep"), "preset_mode" to "auto"),
                ),
            )
            ShadowLooper.idleMainLooper()
            assertEquals("state=$st direction visible", View.VISIBLE, dirSelect.visibility)
            assertEquals("state=$st oscillate visible", View.VISIBLE, oscSelect.visibility)
            assertEquals("state=$st preset visible", View.VISIBLE, presetMenu.visibility)
            assertTrue("state=$st preset enabled", presetMenu.isEnabled)
            dirSelect.getChildAt(1).performClick()
            oscSelect.getChildAt(1).performClick()
            assertEquals(listOf("set_direction", "oscillate"), calls.map { it.service })
            replies.forEach { it(true) }
            replies.clear()
        }

        // Empty preset_modes hides / leaves 0 icons; duplicated preset_modes don't crash and keep order.
        store.putLocal(EntityState("fan.dup", "on", mapOf("supported_features" to 8, "preset_modes" to emptyList<String>())))
        val emptyTile = tile(activity, store, session, """{"type":"tile","entity":"fan.dup","features":[{"type":"fan-preset-modes","style":"icons"}]}""")
        val emptySelect = featureView(emptyTile, "fan-preset-modes") as HaControlSelect
        assertEquals(0, emptySelect.childCount)

        store.putLocal(EntityState("fan.dup", "on", mapOf("supported_features" to 8, "preset_modes" to listOf("auto", "auto", "sleep"))))
        val dupTile = tile(activity, store, session, """{"type":"tile","entity":"fan.dup","features":[{"type":"fan-preset-modes","style":"icons"}]}""")
        val dupSelect = featureView(dupTile, "fan-preset-modes") as HaControlSelect
        assertEquals(View.VISIBLE, dupSelect.visibility)
        assertTrue(dupSelect.childCount >= 2)
    }

    private fun touchSlide(view: View, x0: Float, y0: Float, x1: Float, y1: Float) {
        val t0 = 100L
        MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, x0, y0, 0).let { view.dispatchTouchEvent(it); it.recycle() }
        for (i in 1..4) {
            val f = i / 4f
            MotionEvent.obtain(t0, t0 + i * 15L, MotionEvent.ACTION_MOVE, x0 + (x1 - x0) * f, y0 + (y1 - y0) * f, 0)
                .let { view.dispatchTouchEvent(it); it.recycle() }
        }
        MotionEvent.obtain(t0, t0 + 60L, MotionEvent.ACTION_UP, x1, y1, 0).let { view.dispatchTouchEvent(it); it.recycle() }
        ShadowLooper.idleMainLooper()
    }

    @Test
    fun fanControlsSitInFeatureColumnAbsorbDisabledTapsAndGuardSlides() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        val calls = mutableListOf<ServiceCall>()
        val session = testSession(store = store, callService = { d, s, data, _ -> calls += ServiceCall(d, s, data) })

        store.putLocal(
            EntityState(
                "fan.tower",
                "on",
                mapOf(
                    "supported_features" to 15,
                    "direction" to "forward",
                    "oscillating" to false,
                    "preset_modes" to listOf("auto", "sleep"),
                    "preset_mode" to "auto",
                ),
            ),
        )
        val t = tile(
            activity,
            store,
            session,
            """{"type":"tile","entity":"fan.tower","tap_action":{"action":"toggle"},"features":[{"type":"fan-direction"},{"type":"fan-oscillate"},{"type":"fan-preset-modes","style":"icons"}]}""",
        )
        activity.setContentView(FrameLayout(activity).apply { addView(t, FrameLayout.LayoutParams(400, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        t.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.AT_MOST))
        t.layout(0, 0, 400, t.measuredHeight)
        ShadowLooper.idleMainLooper()

        // All fan features live inside FeatureColumn.
        assertEquals(1, all(t).filterIsInstance<FeatureColumn>().size)

        // 50 px horizontal slide inside each fan icon option sends nothing; plain tap sends the command.
        val dirReverse = (featureView(t, "fan-direction") as HaControlSelect).getChildAt(1)
        touchSlide(dirReverse, 10f, 20f, 60f, 20f)
        assertTrue("slide on fan-direction must send nothing: $calls", calls.isEmpty())
        touchSlide(dirReverse, 30f, 20f, 32f, 20f)
        assertEquals(listOf("set_direction"), calls.map { it.service })

        calls.clear()
        val oscYes = (featureView(t, "fan-oscillate") as HaControlSelect).getChildAt(1)
        touchSlide(oscYes, 10f, 20f, 60f, 20f)
        assertTrue("slide on fan-oscillate must send nothing: $calls", calls.isEmpty())
        touchSlide(oscYes, 30f, 20f, 32f, 20f)
        assertEquals(listOf("oscillate"), calls.map { it.service })

        calls.clear()
        val presetSleep = (featureView(t, "fan-preset-modes") as HaControlSelect).getChildAt(1)
        touchSlide(presetSleep, 10f, 20f, 60f, 20f)
        assertTrue("slide on fan-preset-modes must send nothing: $calls", calls.isEmpty())
        touchSlide(presetSleep, 30f, 20f, 32f, 20f)
        assertEquals(listOf("set_preset_mode"), calls.map { it.service })

        // Unavailable fan: tapping any disabled fan feature never leaks to tile's tap_action: toggle.
        calls.clear()
        store.putLocal(
            EntityState(
                "fan.tower",
                "unavailable",
                mapOf("supported_features" to 15, "preset_modes" to listOf("auto", "sleep")),
            ),
        )
        ShadowLooper.idleMainLooper()
        for (feat in listOf("fan-direction", "fan-oscillate", "fan-preset-modes")) {
            val v = featureView(t, feat)
            val r = Rect(0, 0, v.width, v.height)
            t.offsetDescendantRectToMyCoords(v, r)
            touchSlide(t, r.centerX().toFloat(), r.centerY().toFloat(), r.centerX().toFloat(), r.centerY().toFloat())
        }
        assertTrue("disabled fan features must not trigger tile toggle: $calls", calls.isEmpty())
    }
}
