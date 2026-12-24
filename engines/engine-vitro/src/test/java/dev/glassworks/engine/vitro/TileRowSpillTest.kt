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
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.ButtonGroup
import dev.glassworks.engine.vitro.cards.TextButtonGroup
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** A tile's rows of buttons that don't fit run past the card, as no box in HA's tile clips them, and take taps there. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TileRowSpillTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private val calls = ArrayList<String>()
    private var presets = "60,120,180,240,300"
    private val session = testSession(
        store = store,
        haConfig = { JSONObject().put("version", "2026.12.0") },
        callService = { d, s, data, _ -> calls += listOfNotNull("$d.$s", data?.opt("duration")).joinToString(" ") },
        callWs = { msg, done ->
            val timer = msg.optString("type") == "config/entity_registry/get"
            done(timer, if (timer) JSONObject("""{"options":{"timer":{"presets":[$presets]}}}""") else null, null)
        },
    )

    @After
    fun tearDown() = HaLocale.reset()

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())

    /** The tile on a page with room at both its sides. */
    private fun mount(id: String, feature: String): Pair<FrameLayout, TileCardView> {
        store.putLocal(EntityState(id, if (id.startsWith("vacuum")) "cleaning" else "idle", mapOf("supported_features" to 0x3FFF)))
        val card = JSONObject("""{"type":"tile","entity":"$id","features":[$feature]}""")
        val tile = TileCardView(testContext(activity, store, session = session), LovelaceParser.parseCard(card))
        val page = FrameLayout(activity)
        page.addView(tile, FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = 300 })
        activity.setContentView(page)
        return page to tile
    }

    private fun lay(page: FrameLayout, width: Int) {
        page.getChildAt(0).layoutParams.width = width
        repeat(2) {
            ShadowLooper.idleMainLooper()
            all(page).forEach(View::forceLayout)
            page.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY))
            page.layout(0, 0, 1000, 400)
        }
    }

    private fun boxOf(v: View, host: ViewGroup) = Rect(0, 0, v.width, v.height).also { host.offsetDescendantRectToMyCoords(v, it) }

    private fun tap(host: View, x: Float, y: Float): List<String> {
        calls.clear()
        val now = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            MotionEvent.obtain(now, now, action, x, y, 0).let { host.dispatchTouchEvent(it); it.recycle() }
            ShadowLooper.idleMainLooper()
        }
        return calls.toList()
    }

    private fun check(id: String, feature: String, last: String, least: Int, rtl: Boolean) {
        HaLocale.set(FrontendLocale(language = if (rtl) "he" else "en"), notify = false)
        val (page, tile) = mount(id, feature)
        lay(page, 120)
        val group = all(tile).first { it is ButtonGroup || it is TextButtonGroup } as ViewGroup
        val buttons = List(group.childCount) { boxOf(group.getChildAt(it), page) }
        val card = boxOf(tile, page)
        assertEquals("the first starts where the row does", if (rtl) boxOf(group, page).right else boxOf(group, page).left, buttons[0].let { if (rtl) it.right else it.left })
        assertTrue("$buttons", buttons.all { it.width() >= least })
        val end = buttons.last()
        assertTrue("$end past $card", if (rtl) end.left < card.left else end.right > card.right)
        assertTrue(tile.contentSpills)
        val cut = generateSequence(group as View) { it.parent as? View }.takeWhile { it !== tile }.filterIsInstance<ViewGroup>().filter { it.clipChildren }
        assertEquals("nothing cuts it", emptyList<String>(), cut.map { it.javaClass.simpleName }.toList())
        assertEquals(listOf(last), tap(page, if (rtl) end.left + 2f else end.right - 2f, end.exactCenterY()))

        // Taken out of the window and put back at the same size.
        activity.setContentView(View(activity))
        assertFalse(tile.contentSpills)
        activity.setContentView(page)
        assertTrue(tile.contentSpills)

        lay(page, 600)
        assertFalse("they fit", tile.contentSpills)
        assertEquals(boxOf(group, page).let { if (rtl) it.left else it.right }, boxOf(group.getChildAt(group.childCount - 1), page).let { if (rtl) it.left else it.right })
    }

    private val vacuum = """{"type":"vacuum-commands","commands":["start_pause","stop","clean_spot","locate","return_home"]}"""

    @Test
    fun iconButtonsKeepTheirIconsWidthPastTheCard() {
        for (rtl in listOf(false, true)) check("vacuum.a", vacuum, "vacuum.return_to_base", 20, rtl)
    }

    @Test
    fun aPresetIsNoWiderThanItsRow() {
        // "45 seconds" beside a narrow tile's name: "seconds" is wider than the row, and its button isn't.
        presets = "45,60"
        val (page, tile) = mount("timer.tea", """{"type":"timer-presets"}""")
        lay(page, 60)
        val group = all(tile).filterIsInstance<TextButtonGroup>().single()
        assertTrue("${group.at(0).longestWord()} in ${group.width}", group.at(0).longestWord() > group.width)
        assertEquals(group.width, group.at(0).width)
        assertEquals(group.width + 12, group.at(1).left)
    }

    @Test
    fun presetsKeepTheirWordsPastTheCard() {
        for (rtl in listOf(false, true)) check("timer.tea", """{"type":"timer-presets"}""", "timer.start 300", 24, rtl)
    }
}
