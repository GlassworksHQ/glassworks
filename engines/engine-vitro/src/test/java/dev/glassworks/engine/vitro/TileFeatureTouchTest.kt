/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.engine.vitro.cards.AreaCardView
import dev.glassworks.engine.vitro.cards.FeatureColumn
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroAccess
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/**
 * `ha-tile-container` (frontend 20261125.5): its `.container` stops every click and only the info (`.content`,
 * `pointer-events: none`) lets one through to the card's `.background` (#3832). Real touches, through the card.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h800dp-port-mdpi")
class TileFeatureTouchTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = mutableListOf<String>()
    private val opened = mutableListOf<String>()
    private val ctx by lazy {
        testContext(activity, store, session = testSession(store, callService = { d, s, _, _ -> calls += "$d.$s" }, openMoreInfo = { opened += it }))
    }
    private val language = HaLocale.current

    @After fun restore() {
        HaDisplay.reset()
        HaLocale.set(language, notify = false)
    }

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) List(v.childCount) { all(v.getChildAt(it)) }.flatten() else emptyList()

    private fun <T : View> show(view: T): T {
        val page = ScrollView(activity).apply {
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(view, LinearLayout.LayoutParams(400, ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(View(activity), LinearLayout.LayoutParams(400, 4_000))
            })
        }
        activity.setContentView(page, FrameLayout.LayoutParams(400, 700))
        showWindow(activity.window.decorView)
        idle(500)
        calls.clear(); opened.clear()
        return view
    }

    private fun tile(features: String, more: String = "", entity: String = "climate.hall") =
        show(TileCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "$entity"$more, "features": [$features]}"""))))

    private fun boxIn(card: View, v: View) = Rect(0, 0, v.width, v.height).also { (card as ViewGroup).offsetDescendantRectToMyCoords(v, it) }

    /** What a tap at ([x], [y]) of [card] does. */
    private fun tap(card: View, x: Int, y: Int): List<String> {
        calls.clear(); opened.clear()
        val at = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(at, at, action, x.toFloat(), y.toFloat(), 0).let { card.dispatchTouchEvent(it); it.recycle() }
        idle(1_500)
        return calls + opened
    }

    private fun column(card: View) = all(card).filterIsInstance<FeatureColumn>().single()

    private fun put(id: String, state: String, vararg attributes: Pair<String, Any?>) = store.putLocal(EntityState(id, state, attributes.toMap() + ("friendly_name" to "It")))

    private fun putClimate(state: String) = put(
        "climate.hall", state,
        "supported_features" to 0xFFF, "hvac_modes" to listOf("off", "heat", "cool"), "preset_modes" to listOf("eco", "home"), "fan_modes" to listOf("low", "high"),
        "temperature" to 20, "min_temp" to 7, "max_temp" to 30,
    )

    /** Every feature that can be off, over its whole height: what's off, what's between, and the edge around it. */
    @Test
    fun nothingInTheFeaturesReachesTheTile() {
        putClimate("unavailable")
        put("cover.blind", "unavailable", "supported_features" to 15)
        put("switch.pump", "unavailable")
        put("number.level", "unavailable", "min" to 0, "max" to 10, "step" to 1)
        put("light.desk", "unavailable", "supported_color_modes" to listOf("brightness"))
        put("fan.desk", "unavailable", "supported_features" to 1, "percentage_step" to 1)
        for ((entity, feature) in listOf(
            "climate.hall" to """{"type": "climate-hvac-modes"}""", "climate.hall" to """{"type": "climate-preset-modes", "style": "dropdown"}""",
            "climate.hall" to """{"type": "target-temperature"}""", "cover.blind" to """{"type": "cover-open-close"}""", "cover.blind" to """{"type": "cover-position"}""",
            "switch.pump" to """{"type": "toggle"}""", "number.level" to """{"type": "numeric-input", "style": "buttons"}""", "number.level" to """{"type": "numeric-input"}""",
            "light.desk" to """{"type": "light-brightness"}""", "fan.desk" to """{"type": "fan-speed"}""",
        )) {
            val card = tile(feature, entity = entity)
            val column = boxIn(card, column(card))
            val row = boxIn(card, column(card).getChildAt(0))
            for (y in row.bottom + 1 until column.bottom step 6) for (x in column.left + 2 until column.right step 9)
                assertEquals("$feature at $x, $y", emptyList<String>(), tap(card, x, y))
            assertEquals("$feature: the info is the tile's", listOf(entity), tap(card, row.right - 20, row.centerY()))
        }
    }

    /** The one that matters most: a tile whose own tap would unlock the door, under a Lock button that's off (#3820). */
    @Test
    fun aTapOnTheLockButtonOfALockedDoorNeverUnlocksIt() {
        put("lock.door", "locked")
        val card = tile("""{"type": "lock-commands"}""", """, "tap_action": {"action": "toggle"}""", "lock.door")
        val buttons = all(column(card).getChildAt(1)).filter { it.contentDescription != null }
        val off = buttons.single { !it.isEnabled }
        val box = boxIn(card, off)
        for (x in box.left + 2 until box.right step 5) assertEquals("Lock, at $x", emptyList<String>(), tap(card, x, box.centerY()))
        val on = boxIn(card, buttons.single { it.isEnabled })
        assertEquals("between the two", emptyList<String>(), tap(card, (minOf(box.right, on.right) + maxOf(box.left, on.left)) / 2, box.centerY()))
        val row = boxIn(card, column(card).getChildAt(0))
        assertEquals("the tile's own tap does unlock it", listOf("lock.unlock"), tap(card, row.right - 20, row.centerY()))
    }

    @Test
    fun aGapBetweenTwoButtonsDoesNothingAndTheButtonsWork() {
        put("cover.blind", "open", "supported_features" to 15, "current_position" to 50)
        val card = tile("""{"type": "cover-open-close"}""", entity = "cover.blind")
        val buttons = all(column(card).getChildAt(1)).filter { it.isClickable }.map { boxIn(card, it) }.sortedBy { it.left }
        assertEquals(3, buttons.size)
        for ((a, b) in buttons.zipWithNext()) {
            assertTrue("a gap between $a and $b", b.left > a.right)
            assertEquals(emptyList<String>(), tap(card, (a.right + b.left) / 2, a.centerY()))
        }
        assertEquals(listOf("cover.open_cover"), tap(card, buttons.first().centerX(), buttons.first().centerY()))
    }

    /** Beside the info, in both directions: the feature's side is its own, the info's the tile's. */
    @Test
    fun aFeatureBesideTheInfoKeepsItsTouchesToo() {
        putClimate("unavailable")
        for (rtl in listOf(false, true)) {
            HaLocale.set(language.copy(language = if (rtl) "he" else "en"), notify = false)
            val card = tile("""{"type": "climate-hvac-modes"}""", """, "features_position": "inline"""")
            val slot = boxIn(card, column(card).inlineSlot!!)
            for (x in slot.left + 2 until slot.right - 1 step 5) assertEquals("rtl $rtl at $x", emptyList<String>(), tap(card, x, slot.centerY()))
            assertEquals("above it, still beside the info", emptyList<String>(), tap(card, slot.centerX(), slot.top - 3))
            assertEquals("rtl $rtl", listOf("climate.hall"), tap(card, if (rtl) slot.right + 40 else slot.left - 40, slot.centerY()))
        }
    }

    @Test
    fun anAreaCardsControlsKeepTheirsToo() {
        HaDisplay.applyAreas(JSONArray("""[{"area_id": "den", "name": "Den"}]"""))
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray().put(JSONObject().put("ei", "light.desk").put("ai", "den"))))
        put("light.desk", "unavailable")
        val area = show(AreaCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "area", "area": "den", "display_type": "compact",
            "tap_action": {"action": "perform-action", "perform_action": "script.area"}, "features": [{"type": "area-controls", "controls": ["light"]}]}"""))))
        val column = boxIn(area, column(area))
        val row = boxIn(area, column(area).getChildAt(0))
        assertEquals("under the buttons", emptyList<String>(), tap(area, column.centerX(), column.bottom - 3))
        assertEquals("the card's own", listOf("script.area"), tap(area, row.centerX(), row.centerY()))
    }

    @Test
    fun aScrollThatStartsOnTheFeaturesMovesThePage() {
        putClimate("unavailable")
        val card = tile("""{"type": "climate-hvac-modes"}""")
        val page = card.parent.parent as ScrollView
        val feature = boxIn(card, column(card).getChildAt(1))
        for ((what, y) in listOf("a button that's off" to feature.centerY(), "the edge under it" to feature.bottom + 6)) {
            page.scrollTo(0, 0)
            calls.clear(); opened.clear()
            val at = SystemClock.uptimeMillis()
            fun send(action: Int, dy: Int, ms: Long) = MotionEvent.obtain(at, at + ms, action, 200f, (y - dy).toFloat() + card.top, 0).let { page.dispatchTouchEvent(it); it.recycle() }
            send(MotionEvent.ACTION_DOWN, 0, 0)
            for (i in 1..10) send(MotionEvent.ACTION_MOVE, i * 5, i * 16L)
            send(MotionEvent.ACTION_CANCEL, 50, 200)
            assertTrue("$what: ${page.scrollY}", page.scrollY > 20)
            assertEquals(what, emptyList<String>(), calls + opened)
        }
    }

    @Test
    fun disabledCoverTiltValveOpenAndTiltSliderNeverTriggerTileToggle() {
        // Cover open with tilt 100 and tap_action: toggle -> tapping disabled Open Tilt sends nothing.
        put("cover.blind", "open", "supported_features" to (1 or 2 or 16 or 32 or 64 or 128), "current_tilt_position" to 100)
        val tiltCard = tile("""{"type": "cover-tilt"}""", """, "tap_action": {"action": "toggle"}""", "cover.blind")
        val tiltButtons = all(column(tiltCard).getChildAt(1)).filter { it.contentDescription != null }
        val openTilt = tiltButtons.single { !it.isEnabled }
        val openTiltBox = boxIn(tiltCard, openTilt)
        assertEquals("disabled Open Tilt must not toggle cover", emptyList<String>(), tap(tiltCard, openTiltBox.centerX(), openTiltBox.centerY()))
        val tiltInfoRow = boxIn(tiltCard, column(tiltCard).getChildAt(0))
        assertEquals("tile info row still toggles cover", listOf("cover.close_cover"), tap(tiltCard, tiltInfoRow.right - 20, tiltInfoRow.centerY()))

        // Page scroll starting on disabled Open Tilt scrolls the ScrollView and sends nothing.
        val page = tiltCard.parent.parent as ScrollView
        page.scrollTo(0, 0)
        calls.clear(); opened.clear()
        val at = SystemClock.uptimeMillis()
        fun send(action: Int, dy: Int, ms: Long) = MotionEvent.obtain(
            at, at + ms, action, openTiltBox.centerX().toFloat(), (openTiltBox.centerY() - dy).toFloat() + tiltCard.top, 0,
        ).let { page.dispatchTouchEvent(it); it.recycle() }
        send(MotionEvent.ACTION_DOWN, 0, 0)
        for (i in 1..10) send(MotionEvent.ACTION_MOVE, i * 5, i * 16L)
        send(MotionEvent.ACTION_CANCEL, 50, 200)
        assertTrue("scroll starting on disabled Open Tilt must move page: ${page.scrollY}", page.scrollY > 20)
        assertEquals(emptyList<String>(), calls + opened)

        // Valve unknown with position 100 -> Open button disabled; tapping it must not toggle valve.
        put("valve.main", "unknown", "supported_features" to (1 or 2 or 8), "current_position" to 100)
        val valveCard = tile("""{"type": "valve-open-close"}""", """, "tap_action": {"action": "toggle"}""", "valve.main")
        val valveButtons = all(column(valveCard).getChildAt(1)).filter { it.contentDescription != null && it.visibility == View.VISIBLE }
        val disabledOpen = valveButtons.single { !it.isEnabled }
        val openBox = boxIn(valveCard, disabledOpen)
        assertEquals("disabled valve Open must not toggle valve", emptyList<String>(), tap(valveCard, openBox.centerX(), openBox.centerY()))

        // Unavailable cover tilt slider -> tapping disabled slider must not toggle cover.
        put("cover.blind", "unavailable", "supported_features" to (1 or 2 or 128), "current_tilt_position" to 50)
        val sliderCard = tile("""{"type": "cover-tilt-position"}""", """, "tap_action": {"action": "toggle"}""", "cover.blind")
        val sliderBox = boxIn(sliderCard, column(sliderCard).getChildAt(1))
        assertEquals("disabled tilt slider must not toggle cover", emptyList<String>(), tap(sliderCard, sliderBox.centerX(), sliderBox.centerY()))
    }

    @Test
    fun talkBackAndTheKeyboardFindNothingNew() {
        putClimate("heat")
        val card = tile("""{"type": "climate-hvac-modes"}""")
        VitroAccess.applyDefaults(card)
        val column = column(card)
        assertFalse(column.isClickable)
        assertFalse(column.isFocusable)
        assertFalse(column.createAccessibilityNodeInfo().isClickable)
        assertTrue("the tile is still one", card.isClickable && card.createAccessibilityNodeInfo().isClickable)
    }
}
