/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.SeekBar
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.SheetSwipeRecognizer
import dev.glassworks.engine.vitro.cards.VerticalSliderPillView
import dev.glassworks.engine.vitro.cards.isSheetSwipeLocked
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
import java.time.Duration

/**
 * More Info's bottom sheet follows `ha-bottom-sheet`'s drag (frontend 20261125.1): a finger on the sheet drags it down;
 * a swipe down faster than 0.5 px/ms closes it, a slower release closes it past half its height and else puts it back
 * over 300 ms; a touch that starts on a control that drags on its own, or in content scrolled from its top, leaves the
 * sheet alone. The S1's window (960 × 480 dp) is a bottom sheet; a wide one is HA's dialog, which doesn't drag.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class MoreInfoSheetSwipeTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private var closed = 0
    private val dp get() = activity.resources.displayMetrics.density

    private fun idle(ms: Long = 20) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun sheet(): MoreInfoSheet {
        store.putLocal(EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen", "brightness" to 128, "supported_color_modes" to listOf("brightness"))))
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val sheet = MoreInfoSheet(ctx) { closed++ }
        val root = FrameLayout(activity)
        activity.setContentView(root)
        root.addView(sheet, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        sheet.show("light.kitchen")
        // The entrance runs out: the sheet rests at its place.
        idle(600)
        assertEquals(0f, panel(sheet).translationY, 0.01f)
        return sheet
    }

    private fun panel(sheet: MoreInfoSheet): View = sheet.surface

    /** A drag on [sheet] from ([x], [y]) (sheet px) down by [byDp] dp in [steps] moves over [overMs], released [holdMs] after. */
    private fun drag(sheet: MoreInfoSheet, x: Float, y: Float, byDp: Float, overMs: Long, steps: Int = 6, holdMs: Long = 0) {
        val t0 = android.os.SystemClock.uptimeMillis()
        fun send(action: Int, t: Long, yy: Float) {
            val ev = MotionEvent.obtain(t0, t, action, x, yy, 0)
            sheet.dispatchTouchEvent(ev)
            ev.recycle()
        }
        send(MotionEvent.ACTION_DOWN, t0, y)
        for (i in 1..steps) send(MotionEvent.ACTION_MOVE, t0 + overMs * i / steps, y + byDp * dp * i / steps)
        send(MotionEvent.ACTION_UP, t0 + overMs + holdMs, y + byDp * dp)
    }

    /** A point on the sheet's header, which drags it. */
    private fun onHeader(sheet: MoreInfoSheet): Pair<Float, Float> {
        val p = panel(sheet)
        return (p.left + p.width / 3f) to (p.top + p.translationY + 30f * dp)
    }

    @Test
    fun aSwipeDownClosesTheSheet() {
        val sheet = sheet()
        val (x, y) = onHeader(sheet)
        // 80 dp in 40 ms: 2 px/ms, past HA's 0.5.
        drag(sheet, x, y, byDp = 80f, overMs = 40)
        assertTrue("closing", sheet.isDismissed)
        idle(400)
        assertEquals(1, closed)
    }

    @Test
    fun theSheetFollowsTheFingerAndASlowShortDragPutsItBack() {
        val sheet = sheet()
        val (x, y) = onHeader(sheet)
        val t0 = android.os.SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, x, y, 0)
        sheet.dispatchTouchEvent(down)
        for (i in 1..10) {
            val mv = MotionEvent.obtain(t0, t0 + i * 100L, MotionEvent.ACTION_MOVE, x, y + i * 6f * dp, 0)
            sheet.dispatchTouchEvent(mv)
        }
        // Under the finger: 60 dp down.
        assertEquals(60f * dp, panel(sheet).translationY, 1f)
        // Held still 200 ms, then let go: no swipe, and 60 dp is less than half the sheet.
        val up = MotionEvent.obtain(t0, t0 + 1_200L, MotionEvent.ACTION_UP, x, y + 60f * dp, 0)
        sheet.dispatchTouchEvent(up)
        assertFalse(sheet.isDismissed)
        idle(400)
        assertEquals("back where it rests", 0f, panel(sheet).translationY, 0.5f)
        assertEquals(0, closed)
    }

    @Test
    fun aSlowDragPastHalfTheSheetClosesIt() {
        val sheet = sheet()
        val (x, y) = onHeader(sheet)
        val half = panel(sheet).height / 2f / dp
        drag(sheet, x, y, byDp = half + 20f, overMs = 2_000, steps = 20, holdMs = 300)
        assertTrue(sheet.isDismissed)
    }

    @Test
    fun aSwipeUpPutsItBack() {
        val sheet = sheet()
        val (x, y) = onHeader(sheet)
        val t0 = android.os.SystemClock.uptimeMillis()
        // Down 40 dp slowly, then quickly back up past where it started: HA's upward swipe snaps it back.
        sheet.dispatchTouchEvent(MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, x, y, 0))
        sheet.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 300, MotionEvent.ACTION_MOVE, x, y + 40f * dp, 0))
        sheet.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 340, MotionEvent.ACTION_MOVE, x, y - 200f * dp, 0))
        sheet.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 350, MotionEvent.ACTION_UP, x, y - 200f * dp, 0))
        assertFalse(sheet.isDismissed)
        idle(400)
        assertEquals(0f, panel(sheet).translationY, 0.5f)
    }

    @Test
    fun aDragThatStartsOnTheBrightnessSliderLeavesTheSheetAlone() {
        val sheet = sheet()
        val pill = all(sheet).filterIsInstance<VerticalSliderPillView>().single()
        val at = IntArray(2)
        val origin = IntArray(2)
        pill.getLocationInWindow(at)
        sheet.getLocationInWindow(origin)
        val x = at[0] - origin[0] + pill.width / 2f
        val y = at[1] - origin[1] + 20f * dp
        drag(sheet, x, y, byDp = 80f, overMs = 40)
        assertFalse("the slider's drag, not the sheet's", sheet.isDismissed)
        assertEquals(0f, panel(sheet).translationY, 0.5f)
    }

    @Test
    fun aTapOnTheSheetIsStillATap() {
        val sheet = sheet()
        val (x, y) = onHeader(sheet)
        // A finger that wobbles less than the touch slop: nothing moves, nothing closes.
        drag(sheet, x, y, byDp = 2f, overMs = 30, steps = 2)
        assertFalse(sheet.isDismissed)
        assertEquals(0f, panel(sheet).translationY, 0.01f)
    }

    @Test
    @Config(qualifiers = "w1440dp-h900dp-land-mdpi")
    fun hasCentredDialogDoesntDrag() {
        val sheet = sheet()
        val (x, y) = onHeader(sheet)
        drag(sheet, x, y, byDp = 120f, overMs = 40)
        assertFalse(sheet.isDismissed)
        assertEquals(0f, panel(sheet).translationY, 0.01f)
    }

    // ---- The parts, as HA's code has them ----

    @Test
    fun theRecognizerFollowsHasThresholds() {
        val r = SheetSwipeRecognizer(density = 1.5f)
        r.start(100f, 1_000)
        r.move(160f, 1_040) // 60 px = 40 CSS px in 40 ms: 1 CSS px/ms down
        assertEquals(-60f, r.delta, 0f)
        val fast = r.end(1_050)
        assertTrue(fast.isSwipe && fast.isDownward)
        // A finger that stopped 100 ms before letting go is no swipe.
        assertFalse(r.end(1_140).isSwipe)
        // 0.5 CSS px/ms exactly is no swipe; just past it is.
        r.start(0f, 0)
        r.move(30f, 40) // 20 CSS px in 40 ms
        assertFalse(r.end(41).isSwipe)
        r.move(31.5f, 40)
        assertTrue(r.end(41).isSwipe)
    }

    @Test
    fun swipeLockFollowsHasIsSwipeLocked() {
        val root = FrameLayout(activity)
        val content = FrameLayout(activity)
        val bar = SeekBar(activity)
        root.addView(content, FrameLayout.LayoutParams(200, 200))
        content.addView(bar, FrameLayout.LayoutParams(200, 40).apply { topMargin = 100 })
        root.measure(View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 200, 200)
        assertFalse("plain content", isSheetSwipeLocked(root, 50f, 50f))
        assertTrue("a slider (ha-slider)", isSheetSwipeLocked(root, 50f, 120f))
        // Content scrolled away from its top (`scrollTop > 0`).
        content.scrollTo(0, 5)
        assertTrue(isSheetSwipeLocked(root, 50f, 50f))
        content.scrollTo(0, 0)
        content.setTag(R.id.vitro_sheet_swipe_locked, true)
        assertTrue("tagged (a select container)", isSheetSwipeLocked(root, 50f, 50f))
    }
}
