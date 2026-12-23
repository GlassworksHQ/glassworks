/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.HaCodeDialog
import dev.glassworks.engine.vitro.cards.HaControlSwitchView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.VerticalTogglePillView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * Shared `ha-control-switch` gesture contract across `MoreInfoLock` (#3820), tile `toggle` (#3819),
 * `MoreInfoToggle`, and `VerticalTogglePillView` (HA `ha-control-switch.ts` 2026.10 / 2026.11 / 2026.12).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ControlSwitchGesturesTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = ArrayList<String>()

    @After
    fun tearDown() {
        HaLocale.reset()
        HaDisplay.reset()
        HaCodeDialog.lastView = null
        HaCodeDialog.lastShown = null
    }

    private fun idle() = ShadowLooper.idleMainLooper()
    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun ctx(codeEntry: JSONObject? = null) = VitroCardContext(
        context = activity,
        haBase = FakeHaServer.BASE,
        store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { domain, service, _, _ -> calls += "$domain.$service" },
        callServiceThen = { domain, service, _, _, done ->
            calls += "$domain.$service"
            done(true)
        },
        callWs = { msg, done ->
            if (msg.optString("type") == "config/entity_registry/get") {
                done(codeEntry != null, codeEntry, null)
            }
        },
        navigate = {},
        openMoreInfo = {},
        fetchHistory = { _, _, _ -> },
        subscribeTemplate = { _, _ -> {} },
    )

    private fun gesture(
        view: View,
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
        durationMs: Long,
        cancel: Boolean = false,
        secondFinger: Boolean = false,
    ) {
        val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, x0, y0, 0)
        view.dispatchTouchEvent(down)
        down.recycle()
        if (secondFinger) {
            val props = arrayOf(
                MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER },
                MotionEvent.PointerProperties().apply { id = 1; toolType = MotionEvent.TOOL_TYPE_FINGER },
            )
            val coords = arrayOf(
                MotionEvent.PointerCoords().apply { x = x0; y = y0 },
                MotionEvent.PointerCoords().apply { x = x0 + 20f; y = y0 },
            )
            val p2 = MotionEvent.obtain(
                0L,
                durationMs / 2,
                MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                2,
                props,
                coords,
                0,
                0,
                1f,
                1f,
                0,
                0,
                0,
                0,
            )
            view.dispatchTouchEvent(p2)
            p2.recycle()
        }
        val move = MotionEvent.obtain(0L, durationMs / 2, MotionEvent.ACTION_MOVE, (x0 + x1) / 2f, (y0 + y1) / 2f, 0)
        view.dispatchTouchEvent(move)
        move.recycle()
        val endAction = if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP
        val end = MotionEvent.obtain(0L, durationMs, endAction, x1, y1, 0)
        view.dispatchTouchEvent(end)
        end.recycle()
        idle()
    }

    private fun openLock(state: String, vararg attrs: Pair<String, Any?>): Pair<MoreInfoSheet, HaControlSwitchView> {
        store.putLocal(EntityState("lock.front", state, mapOf("friendly_name" to "Front") + attrs))
        val sheet = MoreInfoSheet(ctx()) {}
        activity.setContentView(sheet)
        sheet.show("lock.front")
        idle()
        sheet.measure(
            View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
        )
        sheet.layout(0, 0, 480, 800)
        val sw = all(sheet).filterIsInstance<HaControlSwitchView>().single { it.isShown }
        return sheet to sw
    }

    @Test
    fun moreInfoLockSwipeUpAlwaysLocksAndNeverUnlocks() {
        val (_, sw) = openLock("locked")
        // Swipe UP while locked must call lock.lock (never lock.unlock!).
        gesture(sw, 60f, 180f, 60f, 120f, durationMs = 40L)
        assertEquals("swipe up on locked lock must lock, not unlock", listOf("lock.lock"), calls)

        // Swipe DOWN while locked unlocks.
        calls.clear()
        gesture(sw, 60f, 120f, 60f, 180f, durationMs = 40L)
        assertEquals(listOf("lock.unlock"), calls)

        // Swipe DOWN while already unlocked still calls unlock (not lock).
        calls.clear()
        val (_, swUnlocked) = openLock("unlocked")
        gesture(swUnlocked, 60f, 120f, 60f, 180f, durationMs = 40L)
        assertEquals("swipe down on unlocked lock must unlock, not lock", listOf("lock.unlock"), calls)

        // Swipe UP while unlocked locks.
        calls.clear()
        gesture(swUnlocked, 60f, 180f, 60f, 120f, durationMs = 40L)
        assertEquals(listOf("lock.lock"), calls)

        // Slow drag, sideways drag, cancel, second finger send nothing.
        calls.clear()
        gesture(swUnlocked, 60f, 180f, 60f, 120f, durationMs = 500L) // slow drag
        gesture(swUnlocked, 20f, 150f, 100f, 150f, durationMs = 40L) // sideways
        gesture(swUnlocked, 60f, 180f, 60f, 120f, durationMs = 40L, cancel = true)
        gesture(swUnlocked, 60f, 180f, 60f, 120f, durationMs = 40L, secondFinger = true)
        assertTrue("slow/sideways/cancel/second-finger must send nothing: $calls", calls.isEmpty())

        // Tap (< 9 dp) toggles.
        gesture(swUnlocked, 60f, 150f, 62f, 151f, durationMs = 30L)
        assertEquals(listOf("lock.lock"), calls)

        // Locking / unlocking states stay interactive; unavailable ignores swipes and taps.
        calls.clear()
        val (_, swLocking) = openLock("locking")
        gesture(swLocking, 60f, 180f, 60f, 120f, durationMs = 40L)
        gesture(swLocking, 60f, 120f, 60f, 180f, durationMs = 40L)
        assertEquals(listOf("lock.lock", "lock.unlock"), calls)

        calls.clear()
        val (_, swUnavailable) = openLock("unavailable")
        gesture(swUnavailable, 60f, 180f, 60f, 120f, durationMs = 40L)
        gesture(swUnavailable, 60f, 150f, 60f, 150f, durationMs = 30L)
        assertTrue("unavailable lock sends nothing: $calls", calls.isEmpty())

        // Code-protected lock: swipe down still opens code dialog instead of calling unlock directly.
        calls.clear()
        store.putLocal(EntityState("lock.front", "locked", mapOf("friendly_name" to "Front", "code_format" to "^\\d{4}$")))
        val codeSheet = MoreInfoSheet(ctx(JSONObject().put("entity_id", "lock.front").put("options", JSONObject()))) {}
        activity.setContentView(codeSheet)
        codeSheet.show("lock.front")
        idle()
        val codeSw = all(codeSheet).filterIsInstance<HaControlSwitchView>().single { it.isShown }
        gesture(codeSw, 60f, 120f, 60f, 180f, durationMs = 40L)
        assertTrue("code-protected lock waits for code dialog", calls.isEmpty())
        assertNotNull("code dialog opened on swipe down", HaCodeDialog.lastShown)
    }

    private fun mountTileToggle(state: String, rtl: Boolean = false): Pair<TrackingParent, View> {
        HaLocale.set(FrontendLocale(language = if (rtl) "he" else "en"), notify = false)
        store.putLocal(EntityState("switch.lamp", state, mapOf("friendly_name" to "Lamp")))
        val tile = TileCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"switch.lamp","features":[{"type":"toggle"}]}""")))
        val parent = TrackingParent(activity)
        parent.addView(tile, FrameLayout.LayoutParams(400, ViewGroup.LayoutParams.WRAP_CONTENT))
        activity.setContentView(parent)
        parent.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST),
        )
        parent.layout(0, 0, 400, parent.measuredHeight)
        idle()
        val bar = all(tile).first { it.tag == "tile-feature:toggle" }
        return parent to bar
    }

    private class TrackingParent(context: android.content.Context) : FrameLayout(context) {
        var disallowedOnDown = false
        var disallowCount = 0
        override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
            if (disallowIntercept) disallowCount++
            super.requestDisallowInterceptTouchEvent(disallowIntercept)
        }
    }

    @Test
    fun tileToggleIsOneSwitchWithDirectionalSwipesAndAllowsPageScroll() {
        val (parent, bar) = mountTileToggle("on")
        // Role is SWITCH, checked=true, single clickable control (no separate On/Off radio halves).
        val info = AccessibilityNodeInfo.obtain()
        bar.onInitializeAccessibilityNodeInfo(info)
        assertEquals(android.widget.Switch::class.java.name, info.className)
        assertTrue(info.isCheckable)
        assertTrue(info.isChecked)

        // Tap anywhere (including right/on side) toggles off.
        gesture(bar, 300f, 20f, 302f, 20f, durationMs = 30L)
        assertEquals(listOf("switch.turn_off"), calls)

        // Swipe right in LTR always turns on, even when already on.
        calls.clear()
        val (_, barOn) = mountTileToggle("on")
        gesture(barOn, 100f, 20f, 200f, 20f, durationMs = 40L)
        assertEquals(listOf("switch.turn_on"), calls)

        // Swipe left in LTR always turns off, even inside the right half.
        calls.clear()
        gesture(barOn, 320f, 20f, 220f, 20f, durationMs = 40L)
        assertEquals(listOf("switch.turn_off"), calls)

        // Slow horizontal drag, vertical drag (page scroll), cancel, second finger send nothing.
        calls.clear()
        parent.disallowCount = 0
        val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 200f, 20f, 0)
        bar.dispatchTouchEvent(down)
        down.recycle()
        assertEquals("horizontal switch must not block vertical scroll on ACTION_DOWN", 0, parent.disallowCount)
        val up = MotionEvent.obtain(0L, 40L, MotionEvent.ACTION_CANCEL, 200f, 80f, 0)
        bar.dispatchTouchEvent(up)
        up.recycle()
        gesture(barOn, 100f, 20f, 200f, 20f, durationMs = 500L) // slow drag
        gesture(barOn, 200f, 5f, 200f, 65f, durationMs = 40L) // vertical scroll
        gesture(barOn, 100f, 20f, 200f, 20f, durationMs = 40L, secondFinger = true)
        assertTrue("slow/vertical/cancel/second-finger must send nothing: $calls", calls.isEmpty())

        // RTL: swipe left turns on, swipe right turns off.
        calls.clear()
        val (_, rtlBar) = mountTileToggle("off", rtl = true)
        gesture(rtlBar, 220f, 20f, 120f, 20f, durationMs = 40L) // swipe left -> on in RTL
        assertEquals(listOf("switch.turn_on"), calls)
        calls.clear()
        gesture(rtlBar, 120f, 20f, 220f, 20f, durationMs = 40L) // swipe right -> off in RTL
        assertEquals(listOf("switch.turn_off"), calls)

        // Keyboard: Enter toggles; ArrowLeft in RTL turns on when off.
        calls.clear()
        store.putLocal(EntityState("switch.lamp", "off", mapOf("friendly_name" to "Lamp")))
        idle()
        rtlBar.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals(listOf("switch.turn_on"), calls)
    }

    @Test
    fun verticalTogglePillIgnoresSlowDragAndFollowsSwipeDirection() {
        val events = ArrayList<Boolean>()
        val pill = VerticalTogglePillView(activity, 0xFF2196F3.toInt(), dark = true).apply {
            onToggle = { events += it }
        }
        val frame = FrameLayout(activity)
        frame.addView(pill, FrameLayout.LayoutParams(130, 280))
        activity.setContentView(frame)
        frame.measure(
            View.MeasureSpec.makeMeasureSpec(130, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(280, View.MeasureSpec.EXACTLY),
        )
        frame.layout(0, 0, 130, 280)
        pill.setOn(false)

        // Slow vertical drag sends nothing.
        gesture(pill, 60f, 180f, 60f, 120f, durationMs = 500L)
        assertTrue("slow drag on VerticalTogglePillView must do nothing: $events", events.isEmpty())

        // Sideways drag, cancel, second finger send nothing.
        gesture(pill, 20f, 140f, 100f, 140f, durationMs = 40L)
        gesture(pill, 60f, 180f, 60f, 120f, durationMs = 40L, cancel = true)
        gesture(pill, 60f, 180f, 60f, 120f, durationMs = 40L, secondFinger = true)
        assertTrue("sideways/cancel/second-finger must do nothing: $events", events.isEmpty())

        // Fast swipe up sets true; fast swipe down sets false.
        gesture(pill, 60f, 180f, 60f, 120f, durationMs = 40L)
        assertEquals(listOf(true), events)
        gesture(pill, 60f, 120f, 60f, 180f, durationMs = 40L)
        assertEquals(listOf(true, false), events)
    }
}
