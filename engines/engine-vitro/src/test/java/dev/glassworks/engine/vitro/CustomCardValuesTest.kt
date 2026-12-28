/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MiniGraphCardView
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
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper.idleMainLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CustomCardValuesTest {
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

    @Test fun aSecondReadingWithinAMinuteUpdatesTheGraphAndMaximum() {
        power(10)
        val reads = mutableListOf<Int>()
        val ctx = testContext(activity, session = testSession(store, now = ::now, fetchHistory = { ids, _, done ->
            val value = store[ids.single()]!!.state.toInt()
            reads += value
            done(mapOf(ids.single() to listOf(HistoryPoint(now() / 1000.0 - 60, 10.0), HistoryPoint(now() / 1000.0 - 1, value.toDouble()))))
        }))
        val card = MiniGraphCardView(ctx, native("""{"type":"custom:mini-graph-card","entities":["sensor.desk_power"],
            "cache":false,"show":{"extrema":true}}"""))
        activity.setContentView(card)
        idleMainLooper(61, TimeUnit.SECONDS)
        power(20)
        idleMainLooper(10, TimeUnit.SECONDS)
        assertEquals(listOf(10, 20), reads)
        power(200)
        idleMainLooper(2, TimeUnit.SECONDS)
        assertEquals(listOf(10, 20, 200), reads)
        assertTrue(texts(card).toString(), "200 W" in texts(card))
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
}
