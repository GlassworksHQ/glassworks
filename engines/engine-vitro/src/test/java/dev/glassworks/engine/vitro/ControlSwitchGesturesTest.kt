/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.engine.vitro.cards.ButtonGroup
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.HaCodeDialog
import dev.glassworks.engine.vitro.cards.HaControlButton
import dev.glassworks.engine.vitro.cards.HaControlSwitchView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.MushroomLockCardView
import dev.glassworks.engine.vitro.cards.TextControlButton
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
import java.util.concurrent.TimeUnit

/**
 * Shared `ha-control-switch` gesture and keyboard contract across `MoreInfoLock` (#3820),
 * tile `toggle` (#3819), `MoreInfoToggle`, `VerticalTogglePillView`, and `guardTap` on lock buttons.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ControlSwitchGesturesTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = ArrayList<String>()
    private val pendingReplies = ArrayList<(Boolean) -> Unit>()
    private var deferReplies = false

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
            if (deferReplies) pendingReplies += done else done(true)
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
        downAtMs: Long = 100L,
        cancel: Boolean = false,
        secondFinger: Boolean = false,
        onBeforeUp: (() -> Unit)? = null,
    ) {
        val down = MotionEvent.obtain(downAtMs, downAtMs, MotionEvent.ACTION_DOWN, x0, y0, 0)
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
                downAtMs,
                downAtMs + durationMs / 2,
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
        val move = MotionEvent.obtain(
            downAtMs,
            downAtMs + durationMs / 2,
            MotionEvent.ACTION_MOVE,
            (x0 + x1) / 2f,
            (y0 + y1) / 2f,
            0,
        )
        view.dispatchTouchEvent(move)
        move.recycle()
        val moveEnd = MotionEvent.obtain(downAtMs, downAtMs + durationMs, MotionEvent.ACTION_MOVE, x1, y1, 0)
        view.dispatchTouchEvent(moveEnd)
        moveEnd.recycle()
        onBeforeUp?.invoke()
        val endAction = if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP
        val end = MotionEvent.obtain(downAtMs, downAtMs + durationMs, endAction, x1, y1, 0)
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

    private fun HaControlSwitchView.onTop(): Boolean = getChildAt(0).top == paddingTop

    @Test
    fun moreInfoLockSwipeUpAlwaysLocksAndNeverUnlocks() {
        val (_, sw) = openLock("locked")
        // Swipe UP while locked calls lock.lock (never lock.unlock).
        gesture(sw, 60f, 180f, 60f, 120f, durationMs = 40L)
        assertEquals("swipe up on locked lock must lock, not unlock", listOf("lock.lock"), calls)

        // Short diagonal move (dx=7, dy=-8 -> hypot 10.63 >= 9): slow does nothing, fast locks; NEVER unlocks.
        calls.clear()
        gesture(sw, 60f, 150f, 67f, 142f, durationMs = 120L)
        assertTrue("slow diagonal dx=7 dy=-8 on locked lock must not unlock: $calls", calls.isEmpty())
        gesture(sw, 60f, 150f, 67f, 142f, durationMs = 20L)
        assertEquals("fast diagonal dx=7 dy=-8 up on locked lock locks, not unlocks", listOf("lock.lock"), calls)

        // Swipe DOWN while locked unlocks; refused call reverts knob back to top.
        calls.clear()
        deferReplies = true
        pendingReplies.clear()
        gesture(sw, 60f, 120f, 60f, 180f, durationMs = 40L)
        assertEquals(listOf("lock.unlock"), calls)
        assertFalse("optimistically moved to unlocked", sw.onTop())
        pendingReplies.removeAt(0)(false)
        idle()
        assertTrue("refused swipe reverts switch to locked", sw.onTop())
        deferReplies = false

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

        // Tap (< 9 dp) on a fresh unlocked lock calls lock; long stationary press (> 500 ms, < 9 dp) on a fresh locked lock calls unlock.
        calls.clear()
        val (_, swTap) = openLock("unlocked")
        gesture(swTap, 60f, 150f, 62f, 151f, durationMs = 30L)
        assertEquals(listOf("lock.lock"), calls)
        calls.clear()
        val (_, swLong) = openLock("locked")
        gesture(swLong, 60f, 150f, 61f, 150f, durationMs = 700L)
        assertEquals("long stationary press toggles", listOf("lock.unlock"), calls)

        // Arrow keys do NOT unlock a locked lock (D-pad moves focus to the Open button below); held Enter acts once and consumes repeats.
        calls.clear()
        val (keySheet, swKeys) = openLock("locked", "supported_features" to 1)
        val openBelow = all(keySheet).filterIsInstance<TextControlButton>().first { it.isShown }
        assertTrue(swKeys.requestFocus())
        assertTrue(swKeys.isFocused)
        assertFalse("DPAD_DOWN must not be consumed by lock switch", swKeys.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
        assertFalse("DPAD_UP must not be consumed by lock switch", swKeys.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP)))
        assertTrue("arrow keys must not call lock/unlock: $calls", calls.isEmpty())
        val moved = swKeys.focusSearch(View.FOCUS_DOWN)
        assertNotNull("focusSearch(FOCUS_DOWN) finds focusable control below lock switch", moved)
        assertTrue("focus can move to control below lock switch", moved === openBelow || moved!!.requestFocus())
        assertTrue(swKeys.requestFocus())
        assertTrue(swKeys.dispatchKeyEvent(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0)))
        assertTrue(swKeys.dispatchKeyEvent(KeyEvent(0L, 100L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 1)))
        assertTrue(swKeys.dispatchKeyEvent(KeyEvent(0L, 200L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SPACE, 2)))
        assertEquals("held Enter/Space fires once on repeatCount==0", listOf("lock.unlock"), calls)

        // State becomes unavailable during press -> gesture ends and releasing sends nothing.
        calls.clear()
        val (_, swMid) = openLock("locked")
        gesture(swMid, 60f, 120f, 60f, 180f, durationMs = 40L, onBeforeUp = {
            store.putLocal(EntityState("lock.front", "unavailable", mapOf("friendly_name" to "Front")))
            idle()
        })
        assertTrue("becoming unavailable mid-press cancels gesture: $calls", calls.isEmpty())

        // Locking, unlocking, open, opening states allow swipe; unavailable ignores swipes and taps.
        for (st in listOf("locking", "unlocking", "open", "opening")) {
            calls.clear()
            val (_, swState) = openLock(st)
            gesture(swState, 60f, 180f, 60f, 120f, durationMs = 40L)
            gesture(swState, 60f, 120f, 60f, 180f, durationMs = 40L)
            assertEquals("state=$st swipe up/down", listOf("lock.lock", "lock.unlock"), calls)
        }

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

    @Test
    fun moreInfoSheetDispatchesLockSwipeDownToUnlockWithoutDraggingSheet() {
        val (sheet, sw) = openLock("locked")
        val rect = Rect(0, 0, sw.width, sw.height)
        sheet.offsetDescendantRectToMyCoords(sw, rect)
        val cx = rect.exactCenterX()
        val y0 = rect.top + 40f
        val y1 = rect.top + 120f
        gesture(sheet, cx, y0, cx, y1, durationMs = 40L)
        assertEquals("swipe down through real MoreInfoSheet unlocks", listOf("lock.unlock"), calls)
    }

    @Test
    fun lockButtonsAcrossSurfacesRejectSwipesViaGuardTap() {
        // 1. More Info unknown buttons + Open button + jammed buttons.
        store.putLocal(EntityState("lock.front", "unknown", mapOf("friendly_name" to "Front", "supported_features" to 1)))
        val sheet = MoreInfoSheet(ctx()) {}
        activity.setContentView(sheet)
        sheet.show("lock.front")
        idle()
        sheet.measure(View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        sheet.layout(0, 0, 480, 800)
        val unknownUnlock = all(sheet).filterIsInstance<HaControlButton>().first { it.isShown && it.contentDescription == "Unlock" }
        gesture(unknownUnlock, 10f, 20f, 50f, 20f, durationMs = 40L) // swipe inside button -> guarded!
        assertTrue("swipe on MoreInfo unknown unlock sends nothing: $calls", calls.isEmpty())
        val openBtn = all(sheet).filterIsInstance<TextControlButton>().first { it.isShown }
        gesture(openBtn, 10f, 20f, 50f, 20f, durationMs = 40L)
        assertTrue("swipe on MoreInfo open button sends nothing: $calls", calls.isEmpty())

        store.putLocal(EntityState("lock.front", "jammed", mapOf("friendly_name" to "Front")))
        idle()
        val jammedUnlock = all(sheet).filterIsInstance<TextControlButton>().first { it.isShown }
        gesture(jammedUnlock, 10f, 20f, 50f, 20f, durationMs = 40L)
        assertTrue("swipe on MoreInfo jammed unlock sends nothing: $calls", calls.isEmpty())

        // 2. Tile lock-commands feature: swipe on Unlock sends nothing; disabled Lock absorbs tap (doesn't trigger tile tap_action).
        store.putLocal(EntityState("lock.front", "locked", mapOf("friendly_name" to "Front")))
        val tile = TileCardView(
            ctx(),
            LovelaceParser.parseCard(
                JSONObject(
                    """{"type":"tile","entity":"lock.front","tap_action":{"action":"call-service","service":"switch.turn_on","data":{"entity_id":"switch.marker"}},"features":[{"type":"lock-commands"}]}""",
                ),
            ),
        )
        activity.setContentView(FrameLayout(activity).apply { addView(tile, FrameLayout.LayoutParams(400, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        tile.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST))
        tile.layout(0, 0, 400, tile.measuredHeight)
        idle()
        val lockGroup = all(tile).first { it.tag == "tile-feature:lock-commands" } as ButtonGroup
        val lockBtn = lockGroup.getChildAt(0)
        val unlockBtn = lockGroup.getChildAt(1)
        gesture(unlockBtn, 10f, 20f, 50f, 20f, durationMs = 40L)
        assertTrue("swipe on tile lock-commands Unlock sends nothing: $calls", calls.isEmpty())
        // Lock button is disabled while locked, yet stays clickable so tapping it doesn't reach tile tap_action.
        assertFalse(lockBtn.isEnabled)
        assertTrue(lockBtn.isClickable)
        val lockRect = Rect(0, 0, lockBtn.width, lockBtn.height)
        tile.offsetDescendantRectToMyCoords(lockBtn, lockRect)
        gesture(tile, lockRect.exactCenterX(), lockRect.exactCenterY(), lockRect.exactCenterX(), lockRect.exactCenterY(), durationMs = 30L)
        assertTrue("tapping disabled Lock button must not trigger tile tap_action: $calls", calls.isEmpty())

        // 3. Entities lock row: swipe inside Unlock button sends nothing.
        val entities = EntitiesCardView(
            ctx(),
            LovelaceParser.parseCard(JSONObject("""{"type":"entities","entities":["lock.front"]}""")),
        )
        activity.setContentView(FrameLayout(activity).apply { addView(entities, FrameLayout.LayoutParams(400, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        entities.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST))
        entities.layout(0, 0, 400, entities.measuredHeight)
        idle()
        val rowUnlock = all(entities).first { it.isClickable && it.contentDescription?.toString()?.startsWith("Unlock") == true }
        gesture(rowUnlock, 5f, 10f, 45f, 10f, durationMs = 40L)
        assertTrue("swipe on entities lock row button sends nothing: $calls", calls.isEmpty())

        // 4. Mushroom lock card: swipe inside Unlock button and Open button sends nothing.
        val mush = MushroomLockCardView(
            ctx(),
            LovelaceParser.parseCard(JSONObject("""{"type":"custom:mushroom-lock-card","entity":"lock.front"}""")),
        )
        activity.setContentView(FrameLayout(activity).apply { addView(mush, FrameLayout.LayoutParams(400, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        mush.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST))
        mush.layout(0, 0, 400, mush.measuredHeight)
        idle()
        val mushUnlock = mush.buttons[1]
        assertEquals(View.VISIBLE, mushUnlock.visibility)
        gesture(mushUnlock, 10f, 20f, 50f, 20f, durationMs = 40L)
        assertTrue("swipe on Mushroom lock Unlock sends nothing: $calls", calls.isEmpty())

        store.putLocal(EntityState("lock.front", "unlocked", mapOf("friendly_name" to "Front", "supported_features" to 1)))
        idle()
        mush.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST))
        mush.layout(0, 0, 400, mush.measuredHeight)
        val mushOpen = mush.buttons[3]
        assertEquals(View.VISIBLE, mushOpen.visibility)
        gesture(mushOpen, 10f, 20f, 50f, 20f, durationMs = 40L)
        assertTrue("swipe on Mushroom lock Open sends nothing: $calls", calls.isEmpty())

        // 5. Mid-press state flip on entities lock row drops tap (#3913) and unavailable lock row button absorbs taps (#3916).
        calls.clear()
        var moreInfoOpened = false
        val rowCtx = VitroCardContext(
            context = activity,
            haBase = FakeHaServer.BASE,
            store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN },
            callService = { domain, service, _, _ -> calls += "$domain.$service" },
            callWs = { _, done -> done(false, null, null) },
            navigate = {},
            openMoreInfo = { moreInfoOpened = true },
            fetchHistory = { _, _, _ -> },
            subscribeTemplate = { _, _ -> {} },
        )
        store.putLocal(EntityState("lock.front", "unlocked", mapOf("friendly_name" to "Front")))
        val rowCard = EntitiesCardView(
            rowCtx,
            LovelaceParser.parseCard(JSONObject("""{"type":"entities","entities":[{"entity":"lock.front","tap_action":{"action":"call-service","service":"switch.turn_on","data":{"entity_id":"switch.marker"}}}]}""")),
        )
        activity.setContentView(FrameLayout(activity).apply { addView(rowCard, FrameLayout.LayoutParams(400, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        rowCard.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST))
        rowCard.layout(0, 0, 400, rowCard.measuredHeight)
        idle()
        val rowLockBtn = all(rowCard).first { it.isClickable && it.contentDescription?.toString()?.startsWith("Lock") == true }
        gesture(rowLockBtn, 10f, 10f, 10f, 10f, durationMs = 30L, onBeforeUp = {
            store.putLocal(EntityState("lock.front", "locked", mapOf("friendly_name" to "Front")))
            idle()
        })
        assertTrue("mid-press lock state change on entities row must drop tap instead of unlocking: $calls", calls.isEmpty())

        // Unavailable lock button stays clickable so tapping it does not fall through to the row's tap_action (#3916).
        calls.clear()
        moreInfoOpened = false
        store.putLocal(EntityState("lock.front", "unavailable", mapOf("friendly_name" to "Front")))
        idle()
        assertFalse(rowLockBtn.isEnabled)
        assertTrue(rowLockBtn.isClickable)
        val rowBtnRect = Rect(0, 0, rowLockBtn.width, rowLockBtn.height)
        rowCard.offsetDescendantRectToMyCoords(rowLockBtn, rowBtnRect)
        gesture(rowCard, rowBtnRect.exactCenterX(), rowBtnRect.exactCenterY(), rowBtnRect.exactCenterX(), rowBtnRect.exactCenterY(), durationMs = 30L)
        assertTrue("tapping unavailable lock row button must not trigger row tap_action: $calls", calls.isEmpty())
        assertFalse("tapping unavailable lock row button must not open more-info", moreInfoOpened)
    }

    private fun mountTileToggleInScroll(
        state: String,
        rtl: Boolean = false,
        assumed: Boolean = false,
        tapService: String? = null,
    ): Triple<ScrollView, TileCardView, ViewGroup> {
        HaLocale.set(FrontendLocale(language = if (rtl) "he" else "en"), notify = false)
        val attrs = mutableMapOf<String, Any?>("friendly_name" to "Lamp")
        if (assumed) attrs["assumed_state"] = true
        store.putLocal(EntityState("switch.lamp", state, attrs))
        val tapPart = tapService?.let { ""","tap_action":{"action":"call-service","service":"$it","data":{"entity_id":"switch.marker"}}""" }.orEmpty()
        val tile = TileCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"switch.lamp"$tapPart,"features":[{"type":"toggle"}]}""")))
        val scroll = ScrollView(activity)
        val col = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(tile, LinearLayout.LayoutParams(400, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(View(activity), LinearLayout.LayoutParams(400, 1200))
        }
        scroll.addView(col, FrameLayout.LayoutParams(400, ViewGroup.LayoutParams.WRAP_CONTENT))
        activity.setContentView(scroll)
        scroll.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY),
        )
        scroll.layout(0, 0, 400, 500)
        idle()
        val holder = all(tile).first { it.tag == "tile-feature:toggle" } as ViewGroup
        return Triple(scroll, tile, holder)
    }

    @Test
    fun tileToggleIsOneSwitchWithDirectionalSwipesExplicitButtonsAndRealScroll() {
        val (scroll, _, holder) = mountTileToggleInScroll("on")
        val bar = holder.getChildAt(0)
        val explicitGroup = holder.getChildAt(1) as ButtonGroup
        assertEquals(View.VISIBLE, bar.visibility)
        assertEquals(View.GONE, explicitGroup.visibility)

        // Role is SWITCH, checked=true.
        val info = AccessibilityNodeInfo.obtain()
        bar.onInitializeAccessibilityNodeInfo(info)
        assertEquals(android.widget.Switch::class.java.name, info.className)
        assertTrue(info.isCheckable)
        assertTrue(info.isChecked)

        // Vertical scroll dispatched through real ScrollView starting on switch scrolls page and sends nothing.
        val rect = Rect(0, 0, bar.width, bar.height)
        scroll.offsetDescendantRectToMyCoords(bar, rect)
        gesture(scroll, rect.exactCenterX(), rect.exactCenterY(), rect.exactCenterX(), rect.exactCenterY() - 120f, durationMs = 40L)
        assertTrue("vertical scroll through ScrollView must scroll the page", scroll.scrollY > 0)
        assertTrue("vertical scroll through ScrollView must not toggle switch: $calls", calls.isEmpty())

        // Fresh ScrollView (previous vertical swipe started a fling): horizontal swipe right reaches switch and turns on.
        val (hScroll, _, hHolder) = mountTileToggleInScroll("on")
        val hBar = hHolder.getChildAt(0)
        val hRect = Rect(0, 0, hBar.width, hBar.height)
        hScroll.offsetDescendantRectToMyCoords(hBar, hRect)
        gesture(hScroll, hRect.left + 80f, hRect.exactCenterY(), hRect.left + 200f, hRect.exactCenterY(), durationMs = 40L)
        assertEquals(listOf("switch.turn_on"), calls)

        // Horizontal swipe left turns off, even inside the right half.
        calls.clear()
        gesture(bar, 320f, 20f, 220f, 20f, durationMs = 40L)
        assertEquals(listOf("switch.turn_off"), calls)

        // Tap anywhere toggles; arrow keys are NOT consumed; held Enter acts once.
        calls.clear()
        val (_, _, holderTap) = mountTileToggleInScroll("on")
        val barTap = holderTap.getChildAt(0)
        gesture(barTap, 300f, 20f, 302f, 20f, durationMs = 30L)
        assertEquals(listOf("switch.turn_off"), calls)
        calls.clear()
        assertTrue(barTap.requestFocus())
        assertTrue(barTap.isFocused)
        assertFalse(barTap.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)))
        assertFalse(barTap.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT)))
        assertTrue(barTap.dispatchKeyEvent(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0)))
        assertTrue(barTap.dispatchKeyEvent(KeyEvent(0L, 100L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 1)))
        assertEquals(listOf("switch.turn_on"), calls)

        // Slow drag, vertical drag, cancel, second finger, mid-press unavailable send nothing.
        calls.clear()
        gesture(barTap, 100f, 20f, 200f, 20f, durationMs = 500L)
        gesture(barTap, 200f, 5f, 200f, 65f, durationMs = 40L)
        gesture(barTap, 100f, 20f, 200f, 20f, durationMs = 40L, secondFinger = true)
        gesture(barTap, 100f, 20f, 200f, 20f, durationMs = 40L, onBeforeUp = {
            store.putLocal(EntityState("switch.lamp", "unavailable", mapOf("friendly_name" to "Lamp")))
            idle()
        })
        assertTrue("slow/vertical/second-finger/mid-press-unavailable must send nothing: $calls", calls.isEmpty())

        // Disabled switch stays clickable so tapping it does not reach tile tap_action.
        calls.clear()
        val (_, disTile, disHolder) = mountTileToggleInScroll("unavailable", tapService = "switch.turn_on")
        val disBar = disHolder.getChildAt(0)
        assertFalse(disBar.isEnabled)
        assertTrue(disBar.isClickable)
        val disRect = Rect(0, 0, disBar.width, disBar.height)
        disTile.offsetDescendantRectToMyCoords(disBar, disRect)
        gesture(disTile, disRect.exactCenterX(), disRect.exactCenterY(), disRect.exactCenterX(), disRect.exactCenterY(), durationMs = 30L)
        assertTrue("tapping disabled tile toggle must not trigger tile tap_action: $calls", calls.isEmpty())

        // RTL: swipe left turns on, swipe right turns off.
        calls.clear()
        val (_, _, rtlHolder) = mountTileToggleInScroll("off", rtl = true)
        val rtlBar = rtlHolder.getChildAt(0)
        gesture(rtlBar, 220f, 20f, 120f, 20f, durationMs = 40L)
        assertEquals(listOf("switch.turn_on"), calls)
        calls.clear()
        gesture(rtlBar, 120f, 20f, 220f, 20f, durationMs = 40L)
        assertEquals(listOf("switch.turn_off"), calls)

        // Explicit Off and On buttons for assumed_state and unknown (with guardTap against swipes, #3915).
        for ((st, assumed) in listOf("on" to true, "unknown" to false)) {
            calls.clear()
            val (_, _, expHolder) = mountTileToggleInScroll(st, assumed = assumed)
            val swView = expHolder.getChildAt(0)
            val grp = expHolder.getChildAt(1) as ButtonGroup
            assertEquals("state=$st assumed=$assumed hides switch", View.GONE, swView.visibility)
            assertEquals("state=$st assumed=$assumed shows button group", View.VISIBLE, grp.visibility)
            assertEquals(2, grp.childCount)
            // Swiping inside Off or On button sends nothing (#3915).
            gesture(grp.getChildAt(0), 10f, 20f, 50f, 20f, durationMs = 40L)
            gesture(grp.getChildAt(1), 10f, 20f, 50f, 20f, durationMs = 40L)
            assertTrue("swipe inside explicit Off/On buttons must send nothing: $calls", calls.isEmpty())
            grp.getChildAt(0).performClick() // Off
            grp.getChildAt(1).performClick() // On
            assertEquals("state=$st assumed=$assumed Off then On", listOf("switch.turn_off", "switch.turn_on"), calls)
        }
    }

    @Test
    fun midPressStateChangeAndDragAwayReturnDropTapsOnSwitches() {
        // 1. Unlocked lock pressed to lock; auto-lock reports locking before lift -> tap dropped (#3913).
        val (_, swLock) = openLock("unlocked")
        gesture(swLock, 60f, 150f, 60f, 150f, durationMs = 30L, onBeforeUp = {
            store.putLocal(EntityState("lock.front", "locking", mapOf("friendly_name" to "Front")))
            idle()
        })
        assertTrue("mid-press unlock->locking must drop tap instead of unlocking: $calls", calls.isEmpty())

        // 2. Dragging more than 9 dp away and returning within 9 dp must not count as a tap (#3914).
        val (_, swReturn) = openLock("locked")
        val t0 = 100L
        for ((action, y, t) in listOf(
            Triple(MotionEvent.ACTION_DOWN, 150f, t0),
            Triple(MotionEvent.ACTION_MOVE, 110f, t0 + 30L),
            Triple(MotionEvent.ACTION_MOVE, 150f, t0 + 60L),
            Triple(MotionEvent.ACTION_UP, 150f, t0 + 90L),
        )) {
            val ev = MotionEvent.obtain(t0, t, action, 60f, y, 0)
            swReturn.dispatchTouchEvent(ev)
            ev.recycle()
        }
        assertTrue("drag away and back on locked switch must not tap/unlock: $calls", calls.isEmpty())

        // 3. Same mid-press state flip and drag-away-return on tile toggle switch.
        val (_, _, tileHolder) = mountTileToggleInScroll("off")
        val tileBar = tileHolder.getChildAt(0)
        gesture(tileBar, 100f, 20f, 100f, 20f, durationMs = 30L, onBeforeUp = {
            store.putLocal(EntityState("switch.lamp", "on", mapOf("friendly_name" to "Lamp")))
            idle()
        })
        assertTrue("mid-press state change on tile toggle must drop tap: $calls", calls.isEmpty())

        for ((action, x, t) in listOf(
            Triple(MotionEvent.ACTION_DOWN, 100f, t0),
            Triple(MotionEvent.ACTION_MOVE, 140f, t0 + 30L),
            Triple(MotionEvent.ACTION_MOVE, 100f, t0 + 60L),
            Triple(MotionEvent.ACTION_UP, 100f, t0 + 90L),
        )) {
            val ev = MotionEvent.obtain(t0, t, action, x, 20f, 0)
            tileBar.dispatchTouchEvent(ev)
            ev.recycle()
        }
        assertTrue("drag away and back on tile toggle must not tap: $calls", calls.isEmpty())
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

        // Slow vertical drag, diagonal dx=7 dy=-8, sideways drag, cancel, second finger send nothing.
        gesture(pill, 60f, 180f, 60f, 120f, durationMs = 500L)
        gesture(pill, 60f, 150f, 67f, 142f, durationMs = 120L)
        gesture(pill, 20f, 140f, 100f, 140f, durationMs = 40L)
        gesture(pill, 60f, 180f, 60f, 120f, durationMs = 40L, cancel = true)
        gesture(pill, 60f, 180f, 60f, 120f, durationMs = 40L, secondFinger = true)
        assertTrue("slow/diagonal/sideways/cancel/second-finger must do nothing: $events", events.isEmpty())

        // Fast swipe up sets true; fast swipe down sets false.
        gesture(pill, 60f, 180f, 60f, 120f, durationMs = 40L)
        assertEquals(listOf(true), events)
        gesture(pill, 60f, 120f, 60f, 180f, durationMs = 40L)
        assertEquals(listOf(true, false), events)
    }

    @Test
    fun refusedTileToggleStaysOffAndRetriesTurnOn() {
        deferReplies = true
        pendingReplies.clear()
        try {
            val (_, _, holder) = mountTileToggleInScroll("off")
            val bar = holder.getChildAt(0)

            fun isChecked(): Boolean {
                val info = AccessibilityNodeInfo.obtain()
                bar.onInitializeAccessibilityNodeInfo(info)
                return info.isChecked
            }

            assertFalse(isChecked())

            // Tap flips switch immediately while HA processes turn_on.
            gesture(bar, 100f, 20f, 102f, 20f, durationMs = 30L)
            assertEquals(listOf("switch.turn_on"), calls)
            assertTrue("tap flips switch immediately", isChecked())

            // HA refuses with no state event: switch reverts to off and next tap retries turn_on.
            pendingReplies.removeAt(0)(false)
            idle()
            assertFalse("refused tap reverts switch to off", isChecked())

            calls.clear()
            gesture(bar, 100f, 20f, 102f, 20f, durationMs = 30L)
            assertEquals("retry after refusal sends turn_on, not turn_off", listOf("switch.turn_on"), calls)
            assertTrue("retry tap flips switch immediately", isChecked())
            pendingReplies.removeAt(0)(false)
            idle()
            assertFalse("refused retry reverts switch to off", isChecked())

            // Swipe right flips switch immediately; refusal reverts to off.
            calls.clear()
            gesture(bar, 100f, 20f, 200f, 20f, durationMs = 40L)
            assertEquals(listOf("switch.turn_on"), calls)
            assertTrue("swipe flips switch immediately", isChecked())
            pendingReplies.removeAt(0)(false)
            idle()
            assertFalse("refused swipe reverts switch to off", isChecked())

            // Key press flips switch immediately; accepted without state settles back after OPTIMISTIC_SETTLE_MS.
            calls.clear()
            assertTrue(bar.requestFocus())
            assertTrue(bar.dispatchKeyEvent(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0)))
            assertEquals(listOf("switch.turn_on"), calls)
            assertTrue("key flips switch immediately", isChecked())
            pendingReplies.removeAt(0)(true)
            idle()
            assertTrue("confirmed call stays checked while awaiting state", isChecked())
            ShadowLooper.idleMainLooper(VitroCardContext.OPTIMISTIC_SETTLE_MS + 100L, TimeUnit.MILLISECONDS)
            assertFalse("missing state event settles switch back to live off", isChecked())
        } finally {
            deferReplies = false
        }
    }
}
