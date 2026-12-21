/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.AreaCardView
import dev.glassworks.engine.vitro.cards.ButtonGroup
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HorizontalStackRow
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * Inline area controls too many for their track run past the card (`ha-control-button-group` doesn't clip): there they
 * take taps as they do in HA, and no stack around the card cuts them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class AreaControlsSpillTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private val calls = mutableListOf<String>()
    private val area = """{"type":"area","area":"den","display_type":"compact","features_position":"inline","features":[{"type":"area-controls"}]}"""
    private val tile = """{"type":"tile","entity":"light.desk"}"""

    @Before
    fun fillTheArea() {
        HaDisplay.applyAreas(JSONArray("""[{"area_id":"den","name":"Den"}]"""))
        val entities = JSONArray()
        for (id in listOf("light.desk", "fan.desk", "cover.blind", "switch.desk")) {
            entities.put(JSONObject().put("ei", id).put("ai", "den"))
            store.putLocal(EntityState(id, "on", mapOf("device_class" to "blind")))
        }
        HaDisplay.applyRegistry(JSONObject().put("entities", entities))
        store.markSnapshot(emptySet())
    }

    @After
    fun close() {
        HaDisplay.reset()
        HaLocale.set(FrontendLocale(), notify = false)
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())

    private fun buttons(v: View): List<View> =
        all(v).filterIsInstance<ButtonGroup>().first().let { g -> List(g.childCount) { g.getChildAt(it) } }

    private fun layOut(v: View, width: Int, height: Int = 60) {
        v.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, width, height)
    }

    private fun event(host: View, action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        MotionEvent.obtain(now, now, action, x, y, 0).let { host.dispatchTouchEvent(it); it.recycle() }
        ShadowLooper.idleMainLooper()
    }

    private fun tap(host: View, x: Float, y: Float): List<String> {
        calls.clear()
        event(host, MotionEvent.ACTION_DOWN, x, y)
        event(host, MotionEvent.ACTION_UP, x, y)
        return calls.toList()
    }

    private fun boxOf(v: View, host: ViewGroup) = Rect(0, 0, v.width, v.height).also { host.offsetDescendantRectToMyCoords(v, it) }

    /** An area card and a plain view side by side, 8 px apart, as the horizontal stack lays them out. */
    private fun row(width: Int, prepare: (AreaCardView) -> Unit = {}): HorizontalStackRow {
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(), accessToken = { null },
            callService = { domain, service, _, _ -> calls += "$domain.$service" },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        ).apply { viewType = "sections" }
        return HorizontalStackRow(activity, 8).apply {
            dividerDrawable = android.graphics.drawable.GradientDrawable().apply { setSize(8, 0) }
            showDividers = android.widget.LinearLayout.SHOW_DIVIDER_MIDDLE
            addView(AreaCardView(ctx, LovelaceParser.parseCard(JSONObject(area))).also(prepare))
            addView(View(activity))
            activity.setContentView(this)
            ShadowLooper.idleMainLooper()
            layOut(this, width)
        }
    }

    private fun checkSpilledTaps(rtl: Boolean) {
        HaLocale.set(FrontendLocale(language = if (rtl) "he" else "en"), notify = false)
        val row = row(500)
        val card = row.getChildAt(0)
        val last = boxOf(buttons(row).last(), row)
        val y = last.exactCenterY()
        // The last button's outer end is past the card, in the gap.
        val x = if (rtl) last.left + 2f else last.right - 2f
        assertTrue("$last past ${card.left}..${card.right}", x < card.left || x >= card.right)
        assertEquals(listOf("switch.turn_off"), tap(row, x, y))
        assertEquals("inside the card", listOf("light.turn_off"), tap(row, boxOf(buttons(row).first(), row).exactCenterX(), y))
        assertEquals("between buttons", emptyList<String>(), tap(row, if (rtl) last.right + 6f else last.left - 6f, y))

        // A finger that leaves the button, and one a scroll takes over, press nothing.
        calls.clear()
        event(row, MotionEvent.ACTION_DOWN, x, y)
        assertTrue(buttons(row).last().isPressed)
        event(row, MotionEvent.ACTION_CANCEL, x, y)
        assertFalse(buttons(row).last().isPressed)
        assertEquals(emptyList<String>(), calls)

        // Narrower, the same button is under the next card, which HA draws, and hits, first.
        layOut(row, 400)
        val covered = boxOf(buttons(row).last(), row)
        val next = row.getChildAt(1)
        assertTrue("$covered under ${next.left}..${next.right}", covered.centerX() in next.left until next.right)
        assertEquals("covered", emptyList<String>(), tap(row, covered.exactCenterX(), y))

        // Wide enough again: nothing past the card takes a tap.
        layOut(row, 1200)
        assertEquals("gap", emptyList<String>(), tap(row, if (rtl) card.left - 4f else card.right + 4f, y))
    }

    @Test
    fun aButtonPastTheCardTakesTaps() = checkSpilledTaps(rtl = false)

    @Test
    fun aButtonPastTheCardTakesTapsOnARightToLeftPage() = checkSpilledTaps(rtl = true)

    @Test
    fun aCardThatLeavesAndComesBackStillSpills() {
        val row = row(500)
        activity.setContentView(View(activity))
        assertFalse((row.getChildAt(0) as AreaCardView).contentSpills)
        activity.setContentView(row)
        // The same size: nothing inside is measured again.
        layOut(row, 500)
        assertTrue((row.getChildAt(0) as AreaCardView).contentSpills)
        val last = boxOf(buttons(row).last(), row)
        assertEquals(listOf("switch.turn_off"), tap(row, last.right - 2f, last.exactCenterY()))
    }

    @Test
    fun aCardMeasuredBeforeItIsInTheRowTakesTapsInTheGap() {
        // At the size the row gives it: once in the window, its buttons aren't measured again.
        val row = row(500) { layOut(it, 246) }
        assertEquals(246, row.getChildAt(0).width)
        val last = boxOf(buttons(row).last(), row)
        assertTrue(last.right - 2 >= row.getChildAt(0).right)
        assertEquals(listOf("switch.turn_off"), tap(row, last.right - 2f, last.exactCenterY()))
    }

    private fun render(card: String, width: Int): VitroView {
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.holdFirstBuildForStatesMs = 0
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN })
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"type":"panel","cards":[$card]}]}""")), null)
        ShadowLooper.idleMainLooper()
        layOut(vv, width, 800)
        return vv
    }

    /** The boxes between the area's buttons and the outermost stack that would cut what runs past them. */
    private fun cuts(vv: VitroView): List<String> {
        val outer = all(vv).filterIsInstance<HorizontalStackRow>().first()
        return generateSequence(buttons(vv).last().parent as View) { it.parent as? View }.takeWhile { it !== outer.parent }
            .filterIsInstance<ViewGroup>()
            .filter { it.clipChildren || (it.clipToPadding && it.paddingLeft + it.paddingRight > 0) }
            .map { it.javaClass.simpleName }.toList()
    }

    @Test
    fun noStackAroundTheCardCutsItsButtons() {
        val nests = mapOf(
            "row" to """{"type":"horizontal-stack","cards":[$area,$tile]}""",
            "column" to """{"type":"vertical-stack","cards":[$area]}""",
            "grid" to """{"type":"grid","columns":1,"square":false,"cards":[$area]}""",
            "titled grid" to """{"type":"grid","title":"Den","columns":1,"square":false,"cards":[$area]}""",
            "titled row" to """{"type":"horizontal-stack","title":"Den","cards":[$area]}""",
            "column in a row" to """{"type":"horizontal-stack","cards":[{"type":"vertical-stack","cards":[$area]}]}""",
        )
        for ((name, nest) in nests) {
            val vv = render("""{"type":"horizontal-stack","cards":[$nest,$tile]}""", if (name == "row") 900 else 460)
            assertTrue("$name: spills", all(vv).filterIsInstance<AreaCardView>().single().contentSpills)
            assertEquals(name, emptyList<String>(), cuts(vv))
            // Wide again: the rows clip as before.
            layOut(vv, 2600, 800)
            assertFalse("$name: fits", all(vv).filterIsInstance<AreaCardView>().single().contentSpills)
            assertTrue(name, all(vv).filterIsInstance<HorizontalStackRow>().all { it.clipChildren && it.clipToPadding })
        }
    }

    @Test
    fun aRowsOwnPaddingDoesNotCutItsButtons() {
        val row = row(500)
        row.setPadding(4, 0, 4, 0)
        layOut(row, 500)
        assertTrue((row.getChildAt(0) as AreaCardView).contentSpills)
        assertFalse(row.clipToPadding)
        layOut(row, 1200)
        assertTrue(row.clipToPadding)
    }
}
