/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.ActionConfirmation
import dev.glassworks.engine.vitro.cards.HaConfirmDialog
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ActionGestures
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.bindDoubleTapAction
import dev.glassworks.engine.vitro.ui.bindHoldAction
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * The action handler every native card shares ([ActionGestures]), timed on Robolectric's clock against HA's
 * `action-handler-directive.ts` (frontend 20261125.1): a 250 ms double-tap window, a 500 ms hold that runs on
 * release, a 10 px touch slop, and a touch the view loses running nothing. At mdpi one px is one CSS px.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class ActionGesturesTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = ArrayList<String>()
    private val moreInfo = ArrayList<String>()
    private val events = ArrayList<String>()

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { domain, service, data, _ -> calls += "$domain.$service ${data?.optString("entity_id")}" },
        navigate = {}, openMoreInfo = { moreInfo += it },
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private val looper get() = shadowOf(Looper.getMainLooper())

    @Before
    fun clearPendingWindow() {
        // The double-tap window is shared by every view (HA's one action-handler): let one test's end before the next.
        looper.idleFor(Duration.ofSeconds(1))
    }

    /** A 100 px square on screen whose tap, hold and double tap note themselves in [events]. */
    private fun target(hold: Boolean = false, doubleTap: Boolean = false, style: ActionGestures.Style = ActionGestures.Style.HA): View {
        val root = FrameLayout(activity)
        val v = View(activity).apply {
            isClickable = true
            setOnClickListener { events += "tap" }
        }
        root.addView(v, FrameLayout.LayoutParams(100, 100))
        root.addView(View(activity), FrameLayout.LayoutParams(100, 100).apply { topMargin = 100 })
        activity.setContentView(root, ViewGroup.LayoutParams(200, 200))
        if (hold) {
            v.setOnLongClickListener(null)
            ActionGestures.bindHold(v) { events += "hold" }
            v.isLongClickable = true
        }
        if (doubleTap) ActionGestures.bindDoubleTap(v, { events += "double" }, style)
        looper.idle()
        return v
    }

    private var downAt = 0L

    private fun touch(v: View, action: Int, x: Float = 50f, y: Float = 50f) {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) downAt = now
        val ev = MotionEvent.obtain(downAt, now, action, x, y, 0)
        v.dispatchTouchEvent(ev)
        ev.recycle()
    }

    private fun tap(v: View, x: Float = 50f, y: Float = 50f) {
        touch(v, MotionEvent.ACTION_DOWN, x, y)
        looper.idleFor(Duration.ofMillis(40))
        touch(v, MotionEvent.ACTION_UP, x, y)
        looper.idle()
    }

    /**
     * A tap with no time between its press and release, and none after: a card's press animation makes Robolectric's
     * clock jump when the looper idles, which would pull two taps apart.
     */
    private fun quickTap(v: View, x: Float, y: Float) {
        touch(v, MotionEvent.ACTION_DOWN, x, y)
        touch(v, MotionEvent.ACTION_UP, x, y)
    }

    private fun after(ms: Long) = looper.idleFor(Duration.ofMillis(ms))

    @Test
    fun withoutADoubleTapATapRunsAtOnce() {
        // A view with a hold has the handler; without a double tap its tap is the view's click, on release.
        val v = target(hold = true)
        tap(v)
        assertEquals(listOf("tap"), events)
    }

    @Test
    fun withADoubleTapATapWaitsHasWindowThenRuns() {
        val v = target(doubleTap = true)
        tap(v)
        assertEquals("nothing yet: the tap waits for a second one", emptyList<String>(), events)
        // The window runs from the release.
        after(ActionGestures.DOUBLE_TAP_MS - 1)
        assertEquals(emptyList<String>(), events)
        after(2)
        assertEquals(listOf("tap"), events)
        // The next tap opens its own window: a tap, not a double tap.
        tap(v)
        after(ActionGestures.DOUBLE_TAP_MS)
        assertEquals(listOf("tap", "tap"), events)
    }

    @Test
    fun aSecondTapInsideTheWindowIsTheDoubleTapAlone() {
        val v = target(hold = true, doubleTap = true)
        tap(v)
        after(100)
        tap(v)
        assertEquals(listOf("double"), events)
        after(1000)
        assertEquals("no tap after it", listOf("double"), events)
    }

    @Test
    fun aTapOnAnotherViewOpensItsOwnWindowAndTheFirstTapStillRuns() {
        val a = target(doubleTap = true)
        val b = View(activity).apply {
            isClickable = true
            setOnClickListener { events += "tap b" }
        }
        (a.parent as ViewGroup).removeViewAt(1)
        (a.parent as ViewGroup).addView(b, FrameLayout.LayoutParams(100, 100).apply { topMargin = 100 })
        ActionGestures.bindDoubleTap(b, { events += "double b" })
        looper.idle()
        tap(a)
        after(50)
        tap(b)
        after(1000)
        // HA's dblClickTarget: b's tap didn't pair with a's, and a's own window still ran its tap.
        assertEquals(listOf("tap", "tap b"), events)
    }

    @Test
    fun aHoldRunsOnReleaseAndNeverATapOrADoubleTap() {
        val v = target(hold = true, doubleTap = true)
        touch(v, MotionEvent.ACTION_DOWN)
        after(ActionGestures.HOLD_MS - 1)
        touch(v, MotionEvent.ACTION_UP)
        looper.idle()
        after(1000)
        assertEquals("let go before the hold time: a tap (after the window)", listOf("tap"), events)
        events.clear()

        touch(v, MotionEvent.ACTION_DOWN)
        after(ActionGestures.HOLD_MS)
        assertEquals("held, but HA runs the hold on release", emptyList<String>(), events)
        assertEquals(HapticFeedbackConstants.LONG_PRESS, shadowOf(v).lastHapticFeedbackPerformed())
        after(2000)
        touch(v, MotionEvent.ACTION_UP)
        looper.idle()
        after(1000)
        assertEquals(listOf("hold"), events)
    }

    @Test
    fun aTapThenAHoldRunsTheTapWhenItsWindowEndsThenTheHold() {
        val v = target(hold = true, doubleTap = true)
        tap(v)
        after(100)
        // The second press is held: the first tap's window ends while it's down, and its tap runs then.
        touch(v, MotionEvent.ACTION_DOWN)
        after(ActionGestures.HOLD_MS)
        assertEquals(listOf("tap"), events)
        touch(v, MotionEvent.ACTION_UP)
        looper.idle()
        after(1000)
        assertEquals(listOf("tap", "hold"), events)
    }

    @Test
    fun aTouchTheViewLosesOrThatMovesRunsNothing() {
        val v = target(hold = true, doubleTap = true)
        // Taken by a scroll (ACTION_CANCEL), held or not.
        touch(v, MotionEvent.ACTION_DOWN)
        after(ActionGestures.HOLD_MS + 100)
        touch(v, MotionEvent.ACTION_CANCEL)
        touch(v, MotionEvent.ACTION_DOWN)
        after(40)
        touch(v, MotionEvent.ACTION_CANCEL)
        // Past HA's 10 px slop: a drag, not a tap or a hold.
        touch(v, MotionEvent.ACTION_DOWN)
        touch(v, MotionEvent.ACTION_MOVE, 50f, 61f)
        touch(v, MotionEvent.ACTION_UP, 50f, 61f)
        touch(v, MotionEvent.ACTION_DOWN)
        after(ActionGestures.HOLD_MS + 100)
        touch(v, MotionEvent.ACTION_MOVE, 61f, 50f)
        touch(v, MotionEvent.ACTION_UP, 61f, 50f)
        // A second finger: a pinch.
        touch(v, MotionEvent.ACTION_DOWN)
        touch(v, MotionEvent.ACTION_POINTER_DOWN)
        touch(v, MotionEvent.ACTION_UP)
        looper.idle()
        after(1000)
        assertEquals(emptyList<String>(), events)
        // Inside the slop, it's still a tap.
        touch(v, MotionEvent.ACTION_DOWN)
        touch(v, MotionEvent.ACTION_MOVE, 56f, 56f)
        touch(v, MotionEvent.ACTION_UP, 56f, 56f)
        looper.idle()
        after(1000)
        assertEquals(listOf("tap"), events)
    }

    @Test
    fun aDoubleTapAsksForItsConfirmationFirst() {
        store.putLocal(EntityState("light.porch", "off", mapOf("friendly_name" to "Porch")))
        val v = target()
        val ctx = ctx()
        v.bindDoubleTapAction(ctx, ActionConfig("toggle", confirmation = ActionConfirmation(text = "Turn the porch light on?")), "light.porch")
        tap(v)
        after(100)
        tap(v)
        // HA's handleAction: the confirmation dialog, and nothing runs until it's confirmed.
        val dialog = HaConfirmDialog.lastShown!!
        assertTrue(dialog.isShowing)
        assertEquals("Turn the porch light on?", HaConfirmDialog.lastView!!.textView.text.toString())
        assertEquals(emptyList<String>(), calls)
        HaConfirmDialog.lastView!!.confirmButton.performClick()
        looper.idle()
        after(1000)
        assertEquals(listOf("light.turn_on light.porch"), calls)
        assertEquals("the double tap alone: no tap", emptyList<String>(), events)
    }

    @Test
    fun talkBacksLongPressRunsTheHoldAtOnce() {
        val v = target()
        v.bindHoldAction(ctx(), ActionConfig("more-info"), "light.porch")
        // No touch down: the view's long click is the hold.
        assertTrue(v.performLongClick())
        assertEquals(listOf("light.porch"), moreInfo)
        // A touch's own long press (Android's, at its timeout) is the handler's to time: nothing runs then.
        moreInfo.clear()
        touch(v, MotionEvent.ACTION_DOWN)
        after(ActionGestures.HOLD_MS - 50)
        assertEquals(emptyList<String>(), moreInfo)
        after(100)
        touch(v, MotionEvent.ACTION_UP)
        looper.idle()
        assertEquals(listOf("light.porch"), moreInfo)
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun bubbleCardTimesItsDoubleTapItself() {
        // Bubble Card's tap-actions.js: a 200 ms window from the last release, per element.
        val v = target(doubleTap = true, style = ActionGestures.Style.BUBBLE)
        tap(v)
        after(ActionGestures.Style.BUBBLE.doubleTapMs + 10)
        assertEquals(listOf("tap"), events)
        tap(v)
        after(120)
        tap(v)
        after(1000)
        assertEquals(listOf("tap", "double"), events)
    }

    @Test
    fun aTileRunsItsDoubleTapAndItsIconItsOwn() {
        store.putLocal(EntityState("light.porch", "off", mapOf("friendly_name" to "Porch")))
        val card = LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "light.porch",
            "double_tap_action": {"action": "toggle"}, "icon_tap_action": {"action": "none"},
            "icon_double_tap_action": {"action": "toggle"},
            "icon_hold_action": {"action": "perform-action", "perform_action": "script.turn_on", "data": {"entity_id": "script.night"}}}"""))
        val tile = TileCardView(ctx(), card)
        activity.setContentView(tile, ViewGroup.LayoutParams(300, ViewGroup.LayoutParams.WRAP_CONTENT))
        looper.idle()
        tile.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        tile.layout(0, 0, 300, tile.measuredHeight)
        // The card (touched right of its icon): a tap waits (more-info, the tile's default), a double tap toggles.
        tap(tile, 250f, 20f)
        after(1000)
        assertEquals(listOf("light.porch"), moreInfo)
        quickTap(tile, 250f, 20f)
        quickTap(tile, 250f, 20f)
        after(1000)
        assertEquals(listOf("light.porch"), moreInfo)
        assertEquals(listOf("light.turn_on light.porch"), calls)
        // The icon: interactive with only a hold and a double tap. Its double tap and hold are its own; its tap is the
        // card's tap_action (hui-tile-card's _handleIconAction), once the icon's own window ends.
        val icon = icon(tile)
        assertTrue(icon.isClickable)
        moreInfo.clear()
        calls.clear()
        quickTap(icon, 10f, 10f)
        quickTap(icon, 10f, 10f)
        after(1000)
        assertEquals("the icon's double tap: its own toggle", listOf("light.turn_off light.porch"), calls)
        assertEquals("no tap with it", emptyList<String>(), moreInfo)
        touch(icon, MotionEvent.ACTION_DOWN, 10f, 10f)
        after(ActionGestures.HOLD_MS)
        touch(icon, MotionEvent.ACTION_UP, 10f, 10f)
        looper.idle()
        assertEquals("the icon's hold: its own", listOf("light.turn_off light.porch", "script.turn_on script.night"), calls)
        tap(icon, 10f, 10f)
        after(1000)
        assertEquals("the icon's tap: the card's more-info", listOf("light.porch"), moreInfo)
    }

    @Test
    fun aHeldPressThatSlidesOffTheCardRunsNothing() {
        // HA's action handler: past the slop the press is a drag, held or not (cancel() before touchend). A real card:
        // a tile with a hold, held 500 ms, then slid off and let go there.
        store.putLocal(EntityState("light.porch", "on", mapOf("friendly_name" to "Porch")))
        val tile = TileCardView(ctx(), LovelaceParser.parseCard(JSONObject(
            """{"type": "tile", "entity": "light.porch", "hold_action": {"action": "more-info"}, "double_tap_action": {"action": "toggle"}}""",
        )))
        activity.setContentView(tile, ViewGroup.LayoutParams(300, ViewGroup.LayoutParams.WRAP_CONTENT))
        looper.idle()
        touch(tile, MotionEvent.ACTION_DOWN, 250f, 20f)
        after(ActionGestures.HOLD_MS + 50)
        touch(tile, MotionEvent.ACTION_MOVE, 250f, 400f)
        touch(tile, MotionEvent.ACTION_UP, 250f, 400f)
        looper.idle()
        after(1000)
        assertEquals(emptyList<String>(), moreInfo)
        assertEquals(emptyList<String>(), calls)
        // Held and let go where it went down: the hold.
        touch(tile, MotionEvent.ACTION_DOWN, 250f, 20f)
        after(ActionGestures.HOLD_MS + 50)
        touch(tile, MotionEvent.ACTION_UP, 250f, 20f)
        looper.idle()
        assertEquals(listOf("light.porch"), moreInfo)
    }

    @Test
    fun bubbleCardKeepsAHoldInsideItsDeadZoneAndDropsItPast() {
        // tap-actions.js: a hold survives a finger that moves up to 15 px (holdReleaseDeadZone), not past it.
        val v = target(hold = true, style = ActionGestures.Style.BUBBLE)
        ActionGestures.style(v, ActionGestures.Style.BUBBLE)
        touch(v, MotionEvent.ACTION_DOWN)
        after(ActionGestures.HOLD_MS + 50)
        touch(v, MotionEvent.ACTION_MOVE, 50f, 62f)
        touch(v, MotionEvent.ACTION_UP, 50f, 62f)
        looper.idle()
        assertEquals(listOf("hold"), events)
        events.clear()
        touch(v, MotionEvent.ACTION_DOWN)
        after(ActionGestures.HOLD_MS + 50)
        touch(v, MotionEvent.ACTION_MOVE, 50f, 70f)
        touch(v, MotionEvent.ACTION_UP, 50f, 70f)
        looper.idle()
        after(1000)
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun withNoDoubleTapNoHandlerIsBound() {
        val v = target()
        v.bindDoubleTapAction(ctx(), null, null)
        assertNull(ActionGestures.find(v))
        assertNull(ActionConfig.doubleTap(JSONObject("""{"double_tap_action": {"action": "none"}}""")))
        // HA's hasAction: a config without an action still makes the tap wait.
        assertNotNull(ActionConfig.doubleTap(JSONObject("""{"double_tap_action": {}}""")))
    }

    // ---- A card that turns into HA's error card mid-press ([ActionGestures.clear]) runs nothing it was timing

    @Test
    fun aClearedHandlerEndsTheHoldItWasTiming() {
        var haptics = 0
        val v = object : View(activity) {
            override fun performHapticFeedback(feedbackConstant: Int): Boolean {
                haptics++
                return true
            }
        }.apply { isClickable = true }
        activity.setContentView(FrameLayout(activity).apply { addView(v, FrameLayout.LayoutParams(100, 100)) }, ViewGroup.LayoutParams(200, 200))
        ActionGestures.bindHold(v) { events += "hold" }
        v.isLongClickable = true
        looper.idle()
        touch(v, MotionEvent.ACTION_DOWN)
        after(100)
        ActionGestures.clear(v)
        after(ActionGestures.HOLD_MS * 2)
        assertEquals("no long-press haptic for a press the card no longer takes", 0, haptics)
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun aClearedHandlerDropsBubblesTapWaitingForASecondOne() {
        val v = target(doubleTap = true, style = ActionGestures.Style.BUBBLE)
        tap(v)
        ActionGestures.clear(v)
        after(1000)
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun clearingACardDropsTheTapItsRowLeftInTheSharedWindow() {
        // The row's tap waits for a second one; the card around it fails meanwhile.
        val row = target(doubleTap = true)
        tap(row)
        ActionGestures.clear(row.parent as View)
        after(1000)
        assertEquals(emptyList<String>(), events)
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** The tile's icon box (HA's ha-tile-icon). */
    private fun icon(tile: TileCardView): View = all(tile).single { tile.isIconView(it) }

    /** A Bubble menu's tap may move within Android's slop, but not past a state that changed during the press (#3544, #3959). */
    @Test
    fun aMenusTapThatMovesALittleOpensUnlessTheStateChangedDuringThePress() {
        val slop = android.view.ViewConfiguration.get(activity).scaledTouchSlop
        for ((hold, double) in listOf(true to false, false to true)) for (changes in listOf(false, true)) for (moved in listOf(0f, 7f, slop + 1f)) {
            var state = "a"
            val v = target(hold, double, ActionGestures.Style.BUBBLE_MENU)
            ActionGestures.style(v, ActionGestures.Style.BUBBLE_MENU)
            ActionGestures.guardTap(v) { state }
            events.clear()
            touch(v, MotionEvent.ACTION_DOWN)
            touch(v, MotionEvent.ACTION_MOVE, x = 50f + moved)
            if (changes) state = "b"
            touch(v, MotionEvent.ACTION_UP, x = 50f + moved)
            after(400)
            assertEquals("hold $hold, double tap $double, moved $moved, changed $changes", if (changes || moved > slop) emptyList() else listOf("tap"), events)
        }
    }
}
