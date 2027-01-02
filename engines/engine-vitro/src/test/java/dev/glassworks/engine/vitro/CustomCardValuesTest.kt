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
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AutoEntitiesCardView
import dev.glassworks.engine.vitro.cards.AutoEntitiesFilter
import dev.glassworks.engine.vitro.cards.CompiledAutoEntities
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.MiniGraphCardView
import dev.glassworks.engine.vitro.cards.MiniMediaPlayerCardView
import dev.glassworks.engine.vitro.cards.ModernCircularGaugeCardView
import dev.glassworks.engine.vitro.cards.MushroomNumberCardView
import dev.glassworks.engine.vitro.cards.MushroomSelectCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HistoryPoint
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowLooper.idleMainLooper
import org.junit.Rule

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CustomCardValuesTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private fun native(json: String): CardConfig {
        val view = LovelaceParser.parseView(0, JSONObject("""{"cards":[$json]}"""))
        assertNull(WebFallback.viewReason(view))
        assertNull(WebFallback.matchedRowsReason(view, IslandScripts.ANY, store.ordered(), store::get))
        val card = view.cards.single()
        assertTrue(card.compat.reasons.toString(), card.compat.isNative)
        assertFalse(card.inIsland(IslandScripts.ANY))
        return card
    }

    private fun all(v: View): List<View> = listOf(v) +
        if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()

    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }

    private fun now() = 1_794_499_680_000L + SystemClock.uptimeMillis()

    private fun power(n: Int) = store.putLocal(EntityState("sensor.desk_power", n.toString(), mapOf("unit_of_measurement" to "W")))

    private fun powerGraph(onRead: (Int) -> Unit): MiniGraphCardView {
        power(10)
        val ctx = testContext(activity, session = testSession(store, now = ::now, fetchHistory = { ids, _, done ->
            val value = store[ids.single()]!!.state.toInt()
            onRead(value)
            done(mapOf(ids.single() to listOf(HistoryPoint(now() / 1000.0 - 60, 10.0), HistoryPoint(now() / 1000.0 - 1, value.toDouble()))))
        }))
        val card = MiniGraphCardView(ctx, native("""{"type":"custom:mini-graph-card","entities":["sensor.desk_power"],
            "cache":false,"show":{"extrema":true}}"""))
        activity.setContentView(card)
        idleMainLooper(61, TimeUnit.SECONDS)
        return card
    }

    @Test fun aSecondReadingWithinAMinuteUpdatesTheGraphAndMaximum() {
        val reads = mutableListOf<Int>()
        val card = powerGraph { reads += it }
        power(20)
        idleMainLooper(10, TimeUnit.SECONDS)
        assertEquals(listOf(10, 20), reads)
        power(200)
        idleMainLooper(2, TimeUnit.SECONDS)
        assertTrue("200" in texts(card))
        assertEquals(listOf(10, 20), reads)
        card.setCulled(true)
        idleMainLooper(5, TimeUnit.SECONDS)
        assertEquals(listOf(10, 20), reads)
        card.setCulled(false)
        idleMainLooper()
        assertEquals(listOf(10, 20, 200), reads)
        assertTrue(texts(card).toString(), "200 W" in texts(card))
    }

    @Test fun aMinuteOfSecondBySecondChangesReadsAtMostFiveTimesAndIncludesTheLastPeak() {
        // Drive frames explicitly so a redraw can't advance the sensor clock.
        ShadowChoreographer.setPaused(true)
        val frame = 16L
        ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(frame))
        val reads = mutableListOf<Long>()
        val card = powerGraph { reads += now() }
        reads.clear() // The initial load was over a minute ago.
        fun reading(watts: Int) {
            power(watts)
            idleMainLooper(frame, TimeUnit.MILLISECONDS)
            assertTrue("Expected $watts in ${texts(card)}", watts.toString() in texts(card))
        }
        reading(1)
        val firstHeader = now()
        for (watts in 2..60) {
            idleMainLooper(1_000 - frame, TimeUnit.MILLISECONDS)
            reading(watts)
        }
        idleMainLooper(15, TimeUnit.SECONDS) // Let the last queued read and any extra requests run.
        assertEquals(firstHeader + 1_000L, reads.first())
        assertTrue(reads.toString(), reads.size <= 5)
        assertTrue(reads.toString(), reads.zipWithNext().all { (a, b) -> b - a >= 15_000L })
        assertTrue(texts(card).toString(), "60 W" in texts(card))
    }

    @Test fun aBurstRefreshesOnlyTheChangedSeriesOnceBackInSight() {
        val reads = mutableListOf<String>()
        power(10)
        store.putLocal(EntityState("sensor.b", "1", emptyMap()))
        val ctx = testContext(activity, session = testSession(store, now = ::now,
            fetchHistory = { ids, _, _ -> reads += ids.single() }))
        val card = MiniGraphCardView(ctx, native("""{"type":"custom:mini-graph-card","entities":["sensor.desk_power","sensor.b"]}"""))
        activity.setContentView(card)
        idleMainLooper()
        reads.clear()
        power(20)
        idleMainLooper(200, TimeUnit.MILLISECONDS)
        power(30)
        idleMainLooper(200, TimeUnit.MILLISECONDS)
        card.setCulled(true)
        idleMainLooper(2, TimeUnit.SECONDS)
        assertTrue(reads.toString(), reads.isEmpty())
        card.setCulled(false)
        idleMainLooper(2, TimeUnit.SECONDS)
        assertEquals(listOf("sensor.desk_power"), reads)
    }

    private val calls = mutableListOf<Triple<String, JSONObject?, JSONObject?>>()
    private fun controls(host: Activity = activity) = testContext(host, session = testSession(store, callService = { domain, service, data, target ->
        calls += Triple("$domain.$service", data, target)
    }))

    private fun assertCall(service: String, entity: String, extra: Pair<String, Any>? = null) {
        val (name, data, target) = calls.single()
        assertEquals(service, name)
        assertNull(target)
        assertEquals(entity, data!!.getString("entity_id"))
        assertEquals(if (extra == null) 1 else 2, data.length())
        extra?.let { (key, value) ->
            if (value is Number) assertEquals(value.toDouble(), data.getDouble(key), 0.0)
            else assertEquals(value, data.get(key))
        }
    }

    @Test fun aGeneratedTileTogglesTheEntityNamedInOptions() {
        for (id in listOf("light.desk", "light.hall")) store.putLocal(EntityState(id, "off", emptyMap()))
        val card = native("""{"type":"custom:auto-entities","card":{"type":"vertical-stack"},"card_param":"cards",
            "filter":{"include":[{"entity_id":"light.desk","options":{"type":"tile","name":"Hall",
            "entity":"light.hall","tap_action":{"action":"toggle"}}}]}}""")
        val ctx = controls()
        val auto = AutoEntitiesCardView(ctx, card) { stack ->
            assertNull(WebFallback.matchedReason(stack))
            TileCardView(ctx, stack.childCards.single())
        }
        activity.setContentView(auto)
        idleMainLooper()
        (auto.getChildAt(0) as TileCardView).performClick()
        idleMainLooper()
        assertCall("light.turn_on", "light.hall")
    }

    @Test fun applyOptionsBetweenLocalPaginationAndGlobalExclusionSortAndUnique() {
        fun state(id: String, value: String) = store.putLocal(EntityState("sensor.$id", value, emptyMap()))
        state("a", "1")
        state("b", "3")
        state("c", "2")
        val raw = native("""{"type":"custom:auto-entities","card":{"type":"entities"},"entities":["sensor.c"],
            "filter":{"include":[{"entity_id":"sensor.a","options":{"entity":"sensor.b"}},
            {"entity_id":"sensor.a","sort":{"method":"state","count":1},"options":{"entity":"sensor.c"}}],
            "exclude":[{"state":"1"}]},"unique":true,"sort":{"method":"state"}}""").raw
        val compiled = CompiledAutoEntities(raw)
        fun checkRows(dirty: Set<String>?, expected: List<String>) {
            val initial = AutoEntitiesFilter.evaluate(raw, store.ordered(), store::get)
            val live = compiled.evaluateIncremental(store, dirty, false, ::now)!!
            for (matches in listOf(initial, live)) {
                val inner = AutoEntitiesFilter.innerCard(raw, matches)
                assertNull(WebFallback.matchedReason(inner))
                val rows = inner.raw.getJSONArray("entities")
                assertEquals(expected, (0 until rows.length()).map { rows.getJSONObject(it).getString("entity") })
            }
        }
        checkRows(null, listOf("sensor.c", "sensor.b"))
        state("b", "1.5")
        checkRows(setOf("sensor.b"), listOf("sensor.b", "sensor.c"))
        state("b", "1")
        checkRows(setOf("sensor.b"), listOf("sensor.c"))
    }

    private fun atDensities(check: (Activity) -> Unit) {
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("w800dp-h600dp-${dpi}dpi")
            val controller = Robolectric.buildActivity(Activity::class.java).setup()
            try {
                check(controller.get())
            } finally {
                controller.pause().stop().destroy()
            }
        }
    }

    private fun show(host: Activity, card: View) {
        host.setContentView(card)
        idleMainLooper()
        val width = Math.round(400 * host.resources.displayMetrics.density)
        card.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        card.layout(0, 0, width, card.measuredHeight)
    }

    @Test fun numberSliderPreviewsAndSendsMultiplesOfTheStepEvenWhenTheMinimumIsOffset() = atDensities { host ->
        val id = "input_number.target"
        store.putLocal(EntityState(id, "3", mapOf("min" to 1, "max" to 11, "step" to 2)))
        val card = MushroomNumberCardView(controls(host), native("""{"type":"custom:mushroom-number-card",
            "entity":"$id","display_mode":"slider"}"""))
        show(host, card)
        val slider = all(card).filterIsInstance<HaHorizontalSliderView>().single()
        fun touch(action: Int, time: Long, fraction: Float) {
            val event = MotionEvent.obtain(0L, time, action, fraction * slider.width, slider.height / 2f, 0)
            try {
                slider.onTouchEvent(event)
            } finally {
                event.recycle()
            }
        }
        calls.clear()
        touch(MotionEvent.ACTION_DOWN, 0, 0.47f)
        touch(MotionEvent.ACTION_UP, 50, 0.47f)
        assertCall("input_number.set_value", id, "value" to 6)
        calls.clear()
        touch(MotionEvent.ACTION_DOWN, 0, 0f)
        touch(MotionEvent.ACTION_MOVE, 50, 0.47f)
        assertTrue(texts(card).toString(), "6" in texts(card))
        touch(MotionEvent.ACTION_UP, 100, 0.47f)
        assertCall("input_number.set_value", id, "value" to 6)
        calls.clear()
        touch(MotionEvent.ACTION_DOWN, 0, 1f)
        touch(MotionEvent.ACTION_UP, 50, 1f)
        assertCall("input_number.set_value", id, "value" to 11)
    }

    @Test fun aMissingGraphSeriesReplacesTheGraphAndBlocksNavigationUntilItArrives() = atDensities { host ->
        store.clear()
        power(20)
        val paths = mutableListOf<String>()
        val ctx = testContext(host, session = testSession(store, navigate = { paths += it },
            haUser = { JSONObject().put("is_admin", true) }))
        val card = MiniGraphCardView(ctx, native("""{"type":"custom:mini-graph-card",
            "entities":["sensor.desk_power","sensor.old","sensor.other"],
            "tap_action":{"action":"navigate","navigation_path":"/lovelace/power"}}"""))
        show(host, card)
        assertNull(card.entityNotFoundView)
        store.markSnapshot(emptySet())
        idleMainLooper()
        card.performClick()
        assertTrue(paths.isEmpty())
        assertEquals(listOf("mini-graph-card", "Entity not available: sensor.old", "Entity not available: sensor.other"), texts(card))
        store.putLocal(EntityState("sensor.old", "unavailable", emptyMap()))
        idleMainLooper()
        assertEquals(listOf("mini-graph-card", "Entity not available: sensor.other"), texts(card))
        store.putLocal(EntityState("sensor.other", "0", emptyMap()))
        idleMainLooper()
        assertNull(card.entityNotFoundView)
        card.performClick()
        assertEquals(listOf("/lovelace/power"), paths)
    }

    @Test fun aNonAdminSeesOnlyTheGraphWarningIcon() {
        power(20)
        store.markSnapshot(emptySet())
        val card = MiniGraphCardView(controls(), native("""{"type":"custom:mini-graph-card",
            "entities":["sensor.desk_power","sensor.old"],"tap_action":{"action":"navigate","navigation_path":"/lovelace/power"}}"""))
        show(activity, card)
        assertTrue(card.entityNotFoundView?.isShown == true)
        assertTrue(texts(card).isEmpty())
        assertFalse(card.performClick())
    }

    @Test fun nullPlayerAttributesStillProvideShuffleRepeatAndMute() = atDensities { host ->
        val id = "media_player.desk"
        store.applyCompressedEvent(JSONObject("""{"a":{"$id":{"s":"playing",
            "a":{"shuffle":null,"repeat":null,"is_volume_muted":null}}}}"""))
        val config = native("""{"type":"custom:mini-media-player","entity":"$id","hide":{"shuffle":false,"repeat":false}}""")
        val card = MiniMediaPlayerCardView(controls(host), config)
        show(host, card)
        fun buttons(label: String) = all(card).filter { it.isShown && it.contentDescription?.toString() == label }
        fun click(label: String, service: String, extra: Pair<String, Any>) {
            calls.clear()
            assertTrue(label, buttons(label).single().performClick())
            assertCall("media_player.$service", id, extra)
        }
        click("Shuffle", "shuffle_set", "shuffle" to true)
        click("Repeat", "repeat_set", "repeat" to "all")
        click("Mute", "volume_mute", "is_volume_muted" to true)
        store.putLocal(EntityState(id, "playing", emptyMap()))
        idleMainLooper()
        for (label in listOf("Shuffle", "Repeat", "Mute")) assertTrue(label, buttons(label).isEmpty())
    }

    @Test fun nullVolumeStartsAtZeroForVolumeStepsWhileMissingVolumeUsesTheRelativeCommand() {
        val id = "media_player.desk"
        val config = native("""{"type":"custom:mini-media-player","entity":"$id","volume_stateless":true,"volume_step":5}""")
        store.putLocal(EntityState(id, "playing", mapOf("volume_level" to null)))
        val card = MiniMediaPlayerCardView(controls(), config)
        show(activity, card)
        fun click(label: String) {
            calls.clear()
            assertTrue(all(card).single { it.isShown && it.contentDescription == label }.performClick())
        }
        click("Volume up")
        assertCall("media_player.volume_set", id, "volume_level" to 0.05)
        click("Volume down")
        assertCall("media_player.volume_set", id, "volume_level" to 0.0)
        store.putLocal(EntityState(id, "playing", emptyMap()))
        idleMainLooper()
        click("Volume up")
        assertCall("media_player.volume_up", id)
    }

    private fun refusing(host: Activity) = testContext(host, session = testSession(store,
        subscribeTemplateWithError = { _, _, failed ->
            failed(JSONObject().put("code", "invalid_format")); {}
        }))

    @Test fun rejectedMushroomTextShowsTheSourceWithoutInjectedVariables() = atDensities { host ->
        val card = TileCardView(refusing(host), native("""{"type":"custom:mushroom-template-card",
            "primary":"{{ 1 + }}","secondary":"{{ user + }}"}"""))
        show(host, card)
        assertTrue(texts(card).toString(), texts(card).containsAll(listOf("{{ 1 + }}", "{{ user + }}")))
    }

    @Test fun aRejectedGaugeNameShowsTheOriginalExpression() = atDensities { host ->
        power(20)
        val card = ModernCircularGaugeCardView(refusing(host), native("""{"type":"custom:modern-circular-gauge",
            "entity":"sensor.desk_power","show_header":true,"name":"{{ 1 + }}"}"""))
        show(host, card)
        assertTrue(texts(card).toString(), "{{ 1 + }}" in texts(card))
    }

    @Test fun noConnectionIsNotATemplateRefusal() {
        val ctx = testContext(activity, session = testSession(store, subscribeTemplateWithError = { _, _, failed ->
            failed(null); {}
        }))
        val card = TileCardView(ctx, native("""{"type":"custom:mushroom-template-card","primary":"{{ 1 + }}"}"""))
        show(activity, card)
        assertFalse("{{ 1 + }}" in texts(card))
    }

    @Test fun emptyAndCurrentSelectOptionsSendNothing() {
        val id = "select.desk_mode"
        store.putLocal(EntityState(id, "Day", mapOf("options" to listOf("Day", "", "Night"))))
        val card = MushroomSelectCardView(controls(), native("""{"type":"custom:mushroom-select-card","entity":"$id"}"""))
        show(activity, card)
        val options = card.options()
        assertEquals(listOf("Day", "", "Night"), options)
        card.choose(options[1])
        card.choose(options[0])
        assertTrue(calls.isEmpty())
        card.choose(options[2])
        assertCall("select.select_option", id, "option" to "Night")
    }
}
