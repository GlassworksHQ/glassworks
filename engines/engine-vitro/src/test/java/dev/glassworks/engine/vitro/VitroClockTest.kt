/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ClockCardView
import dev.glassworks.engine.vitro.cards.HaStateDisplay
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * The seam the device parity run holds time still with ([VitroClock]): a card that shows a running clock reads it, so a
 * run that freezes it (and the page's `Date`, in HA's frontend) gets the same text on every draw. None of these cards
 * is given a `now` of its own: they read the clock the way the app's do.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VitroClockTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    /** The seconds' own text is 37 and the minute's 08 in every time zone of a whole-hour offset. */
    private val at = Instant.parse("2026-11-12T10:08:37Z").toEpochMilli()

    @After
    fun unfreeze() = VitroClock.reset()

    /** No `now`, no `haConfig`: what [VitroEngine] hands every card. */
    private fun ctx(store: EntityStore = EntityStore()) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun <V : View> show(view: V, widthPx: Int = 800): V {
        val host = FrameLayout(activity)
        activity.setContentView(host)
        host.addView(view, FrameLayout.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        view.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, widthPx, view.measuredHeight)
        ShadowLooper.idleMainLooper()
        return view
    }

    private fun View.texts(): List<String> =
        (if (this is ViewGroup) (0 until childCount).flatMap { getChildAt(it).texts() } else emptyList()) +
            listOfNotNull((this as? TextView)?.takeIf { it.visibility == View.VISIBLE }?.text?.toString())

    private fun timerTile(finishesAt: Long): TileCardView {
        val finishes = EntityStore.formatHaIso(finishesAt / 1000.0)
        val store = EntityStore().also {
            it.putLocal(EntityState("timer.laundry", "active", mapOf("friendly_name" to "Laundry", "duration" to "0:30:00", "remaining" to "0:30:00", "finishes_at" to finishes)))
        }
        return show(TileCardView(ctx(store), CardConfig("tile", JSONObject("""{"type": "tile", "entity": "timer.laundry"}"""))))
    }

    @Test
    fun theClockIsTheSystemsUntilTestsFreezeIt() {
        assertFalse(VitroClock.isFrozen)
        val before = System.currentTimeMillis()
        val read = VitroClock.now()
        assertTrue(read in before..System.currentTimeMillis())
        VitroClock.freeze(at)
        assertTrue(VitroClock.isFrozen)
        assertEquals(at, VitroClock.now())
        assertEquals(at, VitroClock.now())
        // A card's context takes it too, without being given one.
        assertEquals(at, ctx().now())
        VitroClock.reset()
        assertFalse(VitroClock.isFrozen)
        assertTrue(VitroClock.now() - System.currentTimeMillis() in -1000L..1000L)
    }

    @Test
    fun aTimersTimeLeftIsTheSeamsInstantNotTheSystemsClock() {
        VitroClock.freeze(at)
        // 12:31 to go, as the fake's timer: "12:31" on every draw while the clock stands still.
        val tile = timerTile(at + (12 * 60 + 31) * 1000L)
        assertTrue(tile.texts().toString(), "12:31" in tile.texts())
        // The tile redraws every second (the timer is active) and real time moves on: the text doesn't.
        ShadowLooper.idleMainLooper(7, TimeUnit.SECONDS)
        assertTrue(tile.texts().toString(), "12:31" in tile.texts())
        assertFalse(tile.texts().toString(), tile.texts().any { it == "12:30" || it == "12:29" })
        // And it follows the seam when the seam moves (the next draw is a second away).
        VitroClock.freeze(at + 60_000L)
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        assertTrue(tile.texts().toString(), "11:31" in tile.texts())
    }

    @Test
    fun theTimerTextOfTheStateDisplayHelpersReadsTheSeamToo() {
        VitroClock.freeze(at)
        val timer = EntityState("timer.t", "active", mapOf("remaining" to "0:30:00", "finishes_at" to EntityStore.formatHaIso((at + 125_000L) / 1000.0)))
        assertEquals("2:05", HaStateDisplay.timerDisplay(timer, VitroClock.now()) {})
        assertEquals(125.0, HaStateDisplay.timerRemaining(timer, ctx().now())!!, 0.0)
    }

    @Test
    fun hiddenSecondsStillTurnTheMinuteAndDateAtMidnight() {
        val midnight = Instant.parse("2026-11-13T00:00:00Z").toEpochMilli()
        VitroClock.freeze(midnight - 1000)
        val raw = JSONObject("""{"type":"clock","time_zone":"UTC","time_format":"24","date_format":"iso"}""")
        val card = show(ClockCardView(ctx(), CardConfig("clock", raw)), 400)
        assertEquals("23:59", card.renderedTime)
        assertEquals("2026-11-12", card.renderedDate)
        VitroClock.freeze(midnight)
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        assertEquals("00:00", card.renderedTime)
        assertEquals("2026-11-13", card.renderedDate)
    }

    @Test
    fun resumingJustBeforeTheMinuteCatchesUpAndSchedulesItsNextChange() {
        val minute = Instant.parse("2026-11-12T11:15:00Z").toEpochMilli()
        VitroClock.freeze(minute - 120_000)
        val raw = JSONObject("""{"type":"clock","time_zone":"UTC","time_format":"24"}""")
        val card = show(ClockCardView(ctx(), CardConfig("clock", raw)), 400)
        card.setCulled(true)
        VitroClock.freeze(minute - 1000)
        ShadowLooper.idleMainLooper(6, TimeUnit.SECONDS)
        assertEquals("11:13", card.renderedTime)
        card.setCulled(false)
        assertEquals("11:14", card.renderedTime)
        VitroClock.freeze(minute)
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        assertEquals("11:15", card.renderedTime)
    }

    @Test
    fun aClockWithSecondsShowsTheSeamsTimeAndHoldsIt() {
        VitroClock.freeze(at)
        val card = show(ClockCardView(ctx(), CardConfig("clock", JSONObject("""{"type": "clock", "show_seconds": true}"""))), 400)
        assertTrue(card.texts().toString(), "37" in card.texts())
        assertTrue(card.texts().toString(), "08" in card.texts())
        // Ticks every second, and real time passes: the same digits on every one.
        ShadowLooper.idleMainLooper(6, TimeUnit.SECONDS)
        assertTrue(card.texts().toString(), "37" in card.texts())
        // Moved by the seam, it shows that instant at its next tick.
        VitroClock.freeze(at + 2_000L)
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        assertTrue(card.texts().toString(), "39" in card.texts())
        assertFalse(card.texts().toString(), "37" in card.texts())
    }

    @Test
    fun aHeldClockStandsOnAWholeSecondOnly() {
        // A page's clock starts at the held instant and its tick lands a whole second later: a part second would put
        // the page's seconds and Vitro's out of step.
        try {
            VitroClock.hold(at + 250L)
            org.junit.Assert.fail("a part second was held")
        } catch (e: IllegalArgumentException) {
            assertFalse("left as it was", VitroClock.isFrozen)
        }
        VitroClock.hold(at)
        assertEquals(at, VitroClock.instant())
    }
}
