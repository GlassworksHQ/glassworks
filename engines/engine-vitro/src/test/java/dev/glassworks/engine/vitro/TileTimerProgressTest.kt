/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.widget.FrameLayout
import android.widget.ProgressBar
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.TileTimerProgress
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34], application = Application::class, qualifiers = "mdpi")
class TileTimerProgressTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private val initial = 1_800_000_000_000L
    private var now = initial
    private var calls = 0
    private lateinit var tile: TileCardView
    private val bar get() = checkNotNull(tile.findViewWithTag<TileTimerProgress>("tile-feature:timer-progress"))
    private val percent get() = checkNotNull(bar.createAccessibilityNodeInfo().rangeInfo).current.toInt()

    @After fun done() {
        activity.setContentView(View(activity))
        HaLocale.reset()
    }

    private fun state(value: String, left: String? = "0:00:30", duration: Any? = "0:01:00", finish: String? = "2027-01-15T08:01:00Z") {
        store.putLocal(EntityState("timer.tea", value, mapOf("duration" to duration, "remaining" to left,
            "finishes_at" to finish, "friendly_name" to "Tea", "restore" to true)))
        ShadowLooper.idleMainLooper()
    }

    private fun mount(version: String = "2027.1.0b0", id: String = "timer.tea", inline: Boolean = false) {
        val session = testSession(store, now = { now }, haConfig = { JSONObject().put("version", version) },
            callService = { _, _, _, _ -> calls++ })
        val cfg = JSONObject("""{"type":"tile","entity":"$id","features":[{"type":"timer-progress"}]}""")
        if (inline) cfg.put("features_position", "inline")
        tile = TileCardView(testContext(activity, session = session), LovelaceParser.parseCard(cfg))
        val dp = activity.resources.displayMetrics.density
        activity.setContentView(FrameLayout(activity).apply {
            addView(tile, FrameLayout.LayoutParams((320 * dp).toInt(), FrameLayout.LayoutParams.WRAP_CONTENT))
        })
        ShadowLooper.idleMainLooper()
        val root = activity.window.decorView
        root.measure(View.MeasureSpec.makeMeasureSpec((480 * dp).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((480 * dp).toInt(), View.MeasureSpec.EXACTLY))
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        root.dispatchWindowVisibilityChanged(View.VISIBLE)
        root.viewTreeObserver.dispatchOnGlobalLayout()
    }

    @Test fun onlyJanuaryTimersDraw() {
        state("paused")
        for (m in 10..12) {
            mount("2026.$m.0")
            assertNull(tile.findViewWithTag<View>("tile-feature:timer-progress"))
        }
        store.putLocal(EntityState("sensor.tea", "1", emptyMap()))
        mount(id = "sensor.tea")
        assertEquals(View.GONE, bar.visibility)
        mount()
        assertEquals(50, percent)
        assertEquals("Tea", bar.contentDescription)
        assertEquals(ProgressBar::class.java.name, bar.createAccessibilityNodeInfo().className)
        assertFalse(bar.performClick())
        assertEquals(0, calls)
    }

    @Test fun activeUsesTheAbsoluteEndEverySecondAndPausedKeepsTheSnapshot() {
        state("active")
        mount()
        assertEquals(100, percent)
        assertTrue(bar.isShown)
        assertTrue(bar.getLocalVisibleRect(android.graphics.Rect()))
        assertTrue(bar.ticking)
        now += 30_000
        ShadowLooper.idleMainLooper(999, TimeUnit.MILLISECONDS)
        assertEquals(100, percent)
        ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS)
        assertEquals(50, percent)
        state("paused", "0:00:15")
        assertFalse(bar.ticking)
        assertEquals(25, percent)
        now += 15_000
        state("active")
        assertEquals(25, percent)
        now += 20_000
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        assertEquals(0, percent)
        state("idle")
        assertEquals(0, percent)
        assertFalse(bar.ticking)
    }

    @Test fun aRestoredTimerCatchesUpAfterHidingAndDetachStopsTheClock() {
        state("active")
        mount()
        tile.setViewHidden(true)
        assertFalse(bar.ticking)
        now += 15_000
        tile.setViewHidden(false)
        assertEquals(75, percent)
        tile.setCulled(true)
        assertFalse(bar.ticking)
        tile.setCulled(false)
        assertTrue(bar.ticking)
        tile.visibility = View.INVISIBLE
        assertFalse(bar.ticking)
        tile.visibility = View.VISIBLE
        tile.dispatchWindowVisibilityChanged(View.GONE)
        assertFalse(bar.ticking)
        tile.dispatchWindowVisibilityChanged(View.VISIBLE)
        val old = bar
        assertTrue(old.ticking)
        activity.setContentView(View(activity))
        assertFalse(old.ticking)
    }

    @Test fun missingMalformedAndOvershootingDurationsNeverOverflowTheBar() {
        state("idle")
        mount()
        for (duration in listOf(null, 60, "0:00:00", "bad", "1:20")) {
            state("paused", duration = duration)
            assertEquals(0, percent)
        }
        state("active", left = null)
        assertEquals(0, percent)
        state("active", finish = "bad")
        assertEquals(0, percent)
        state("paused", "0:01:30")
        assertEquals(100, percent)
        state("paused", "0:00:01.5")
        assertEquals(3, percent)
        for (value in listOf("unknown", "unavailable")) {
            state(value)
            assertEquals(50, percent)
            assertFalse(bar.ticking)
        }
    }

    @Test fun fillStartsAtTheLogicalStartAndKeepsBothFeatureHeights() {
        state("paused")
        val metrics = activity.resources.displayMetrics
        val original = metrics.density
        try {
            for (dp in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) for (rtl in listOf(true, false)) {
                metrics.density = dp
                HaLocale.set(FrontendLocale(language = if (rtl) "he" else "en"), notify = false)
                for (inline in listOf(true, false)) {
                    mount(inline = inline)
                    val fill = bar.getChildAt(0)
                    assertTrue(bar.width > 0)
                    assertEquals((if (inline) 36 else 42) * dp, bar.height.toFloat(), 1.1f)
                    assertEquals(if (rtl) bar.width.toFloat() else 0f, fill.pivotX, .01f)
                    assertEquals(.5f, fill.scaleX, .001f)
                }
            }
        } finally { metrics.density = original }
    }
}
