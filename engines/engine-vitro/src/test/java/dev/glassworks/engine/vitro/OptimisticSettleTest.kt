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
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.ServiceCallOutcome
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroCardContext.Companion.OPTIMISTIC_SETTLE_MS
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * [VitroCardContext.callOptimistic]'s settle: a value HA accepted but never reported for the entity (the device didn't
 * take it, or doesn't report back) goes back to the last state HA delivered after [OPTIMISTIC_SETTLE_MS], for every
 * caller: the tile's slider and HA's toggle here. HA's own state for the entity, an event or a reconnect's snapshot,
 * always wins; a refusal still goes back at once; only HA's states are ever gone back to.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OptimisticSettleTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    /** The calls' answers, oldest first. */
    private val answers = ArrayList<(Boolean) -> Unit>()

    private val ctx by lazy {
        VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
            callServiceThen = { _, _, _, _, done -> answers += done },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun later(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun answer(ok: Boolean) {
        answers.removeAt(0)(ok)
        idle()
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun light(brightness: Int) = EntityState("light.desk", "on", mapOf("supported_color_modes" to listOf("brightness"), "brightness" to brightness))

    /** The tile's brightness slider, dropped at [percent] %. */
    private fun dropBrightness(percent: Double) {
        val tile = TileCardView(ctx, JSONObject("""{"type": "tile", "entity": "light.desk", "features": [{"type": "light-brightness"}]}""")
            .let { CardConfig("tile", it) })
        val slider = all(tile).filterIsInstance<HaHorizontalSliderView>().single()
        slider.layout(0, 0, 1000, 40)
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val t = SystemClock.uptimeMillis()
            val e = MotionEvent.obtain(t, t, action, (percent * 10).toFloat(), 20f, 0)
            slider.dispatchTouchEvent(e)
            e.recycle()
        }
        idle()
    }

    private fun brightness() = store["light.desk"]!!.attributes["brightness"]

    /** Home Assistant's answer comes on the socket's thread, and reaches a card on the main one (#3817). */
    @Test fun aServiceCallAnswersOnTheMainThread() {
        val heard = ArrayList<Pair<Boolean, Any>>()
        fun main() = Looper.myLooper() === Looper.getMainLooper()
        ctx.callServiceThen("light", "turn_on", null, null) { heard += main() to it }
        ctx.callServiceWithOutcome("lock", "open", null, null) { heard += main() to it }
        ctx.callOptimistic(null, "valve", "open_valve", null) { heard += main() to it }
        while (answers.isNotEmpty()) answers.removeAt(0).let { done -> Thread { done(false) }.apply { start(); join() } }
        assertEquals("not before the main thread's turn", 0, heard.size)
        idle()
        assertEquals(listOf(true to false, true to ServiceCallOutcome.REFUSED, true to false), heard)
    }

    @Test fun aSliderValueHaAcceptedButNeverReportedGoesBack() {
        val ha = light(255).also(store::putLocal)
        dropBrightness(50.0)
        assertEquals(130, brightness()) // shown at once
        answer(true)
        later(OPTIMISTIC_SETTLE_MS - 1)
        assertEquals(130, brightness()) // still waiting for HA's state
        later(1)
        assertSame(ha, store["light.desk"])
    }

    @Test fun aToggleHaAcceptedButNeverReportedGoesBack() {
        val ha = EntityState("switch.fan", "off", emptyMap()).also(store::putLocal)
        ctx.toggleEntity("switch.fan")
        assertEquals("on", store["switch.fan"]!!.state)
        answer(true)
        later(OPTIMISTIC_SETTLE_MS)
        assertSame(ha, store["switch.fan"])
    }

    @Test fun haStateWithinTheSettleTimeStays() {
        light(255).also(store::putLocal)
        dropBrightness(50.0)
        answer(true)
        later(OPTIMISTIC_SETTLE_MS / 2)
        // HA's state_changed, the same value the slider proposed or another one: HA's object, kept.
        val reported = light(128).also(store::putLocal)
        later(OPTIMISTIC_SETTLE_MS * 2)
        assertSame(reported, store["light.desk"])
    }

    @Test fun aReconnectSnapshotWins() {
        light(255).also(store::putLocal)
        dropBrightness(50.0)
        answer(true)
        // A reconnect's snapshot repeats the light with the proposed value: a new object from HA, kept.
        store.applyCompressedEvent(JSONObject("""{"a": {"light.desk": {"s": "on", "a": {"supported_color_modes": ["brightness"], "brightness": 130}}}}"""), emptySet())
        val snap = store["light.desk"]
        later(OPTIMISTIC_SETTLE_MS * 2)
        assertSame(snap, store["light.desk"])
        assertEquals(130, brightness())
    }

    @Test fun twoAcceptedWritesNeverReportedGoBackToHaNotToTheFirst() {
        val ha = light(255).also(store::putLocal)
        dropBrightness(50.0)
        dropBrightness(25.0)
        answer(true)
        answer(true)
        assertEquals(66, brightness()) // the newest
        later(OPTIMISTIC_SETTLE_MS)
        assertSame(ha, store["light.desk"])
    }

    @Test fun aNewerWriteTakesOverTheWait() {
        val ha = light(255).also(store::putLocal)
        dropBrightness(50.0)
        answer(true)
        later(OPTIMISTIC_SETTLE_MS - 1_000)
        dropBrightness(25.0) // before the first one's settle time
        later(1_000)
        assertEquals(66, brightness()) // the first one's settle time passing doesn't touch the newer value
        answer(true)
        later(OPTIMISTIC_SETTLE_MS - 1)
        assertEquals(66, brightness())
        later(1)
        assertSame(ha, store["light.desk"])
    }

    /** Seeds the light as HA delivers it: a snapshot, so the store has HA's own state behind any proposal. */
    private fun deliver(brightness: Int): EntityState {
        store.applyCompressedEvent(JSONObject("""{"a": {"light.desk": {"s": "on", "a": {"supported_color_modes": ["brightness"], "brightness": $brightness}}}}"""))
        return store["light.desk"]!!
    }

    private fun diff(json: String) {
        store.applyCompressedEvent(JSONObject("""{"c": {"light.desk": $json}}"""))
        idle()
    }

    @Test fun anUnrelatedDiffAfterAnIgnoredWriteShowsHasValueAtOnce() {
        // 100 % -> 60 %, the device ignores it, HA's next diff only bumps last_updated (or power, rssi): it applies to
        // HA's own state, so HA's brightness shows on that diff, not 5 s later, and stays.
        deliver(255)
        dropBrightness(60.0)
        assertEquals(153, brightness()) // round(60 * 255 / 100)
        answer(true)
        diff("""{"+": {"lu": 1700000009.0, "a": {"rssi": -60}}}""")
        assertEquals(255, brightness())
        assertEquals(-60, store["light.desk"]!!.attributes["rssi"])
        later(OPTIMISTIC_SETTLE_MS * 2)
        assertEquals(255, brightness())
    }

    @Test fun theFirstWritesDiffShowsUntilTheSecondsArrives() {
        // Two quick drops: HA's diff for the first arrives while the second shows. A diff names no request, so it
        // shows (HA's first value) until the second one's diff arrives, as ha-control-slider follows the state between
        // two separate drops.
        deliver(255)
        dropBrightness(50.0)
        dropBrightness(25.0)
        assertEquals(66, brightness())
        answer(true)
        diff("""{"+": {"a": {"brightness": 130}}}""")
        assertEquals(130, brightness())
        answer(true)
        diff("""{"+": {"a": {"brightness": 66}}}""")
        assertEquals(66, brightness())
        later(OPTIMISTIC_SETTLE_MS * 2)
        assertEquals(66, brightness())
    }

    @Test fun aRefusalStillGoesBackAtOnce() {
        val ha = light(255).also(store::putLocal)
        dropBrightness(50.0)
        answer(false)
        assertSame(ha, store["light.desk"])
        // And a write after the refusal settles from HA's state too.
        dropBrightness(25.0)
        answer(true)
        later(OPTIMISTIC_SETTLE_MS)
        assertSame(ha, store["light.desk"])
        assertTrue(answers.isEmpty())
    }
}
