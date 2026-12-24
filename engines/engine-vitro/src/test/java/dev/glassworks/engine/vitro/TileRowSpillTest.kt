/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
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
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroView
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
        callServiceThen = { d, s, data, _, _ -> calls += listOfNotNull("$d.$s", data?.opt("duration")).joinToString(" ") },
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

    /** A dashboard as wide as four small tiles, with [first] in the first of them and [others] after it, drawn. */
    private fun dashboard(first: String, others: String, layout: (String, String) -> String): Pair<VitroView, Bitmap> {
        val vitro = VitroView(activity, store, 0xFF000000.toInt()).apply { holdFirstBuildForStatesMs = 0 }
        vitro.useTestSession(session)
        activity.setContentView(vitro)
        vitro.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"type":"panel","cards":[${layout(first, others)}]}]}""")), null)
        ShadowLooper.idleMainLooper()
        // At the window's own height, which it takes again as taps go by: the row fills the panel view, its buttons in the middle of it.
        val height = (vitro.parent as View).height
        repeat(3) {
            ShadowLooper.idleMainLooper()
            vitro.measure(View.MeasureSpec.makeMeasureSpec(330, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            vitro.layout(0, 0, 330, height)
        }
        return vitro to Bitmap.createBitmap(330, height, Bitmap.Config.ARGB_8888).also { vitro.draw(Canvas(it)) }
    }

    /**
     * Home Assistant's page, asked at every spot of an Unlock button that runs over the next tile (`elementFromPoint`,
     * 2026.12, left to right and right to left): the tile is on top and takes the tap, and only the gap is the button's.
     */
    @Test
    @Config(qualifiers = "w330dp-h600dp-mdpi")
    fun aTapOnTheNextTileNeverUnlocksTheDoor() {
        store.putLocal(EntityState("lock.front", "locked", emptyMap()))
        store.putLocal(EntityState("light.desk", "on", emptyMap()))
        val lock = { features: String -> """{"type":"tile","entity":"lock.front","features_position":"inline","features":[$features]}""" }
        val layouts = mapOf<String, (String, String) -> String>(
            "row" to { a, b -> """{"type":"horizontal-stack","cards":[$a,$b,$b,$b]}""" },
            "grid" to { a, b -> """{"type":"grid","columns":4,"square":false,"cards":[$a,$b,$b,$b]}""" },
            "columns" to { a, b -> """{"type":"horizontal-stack","cards":[{"type":"vertical-stack","cards":[$a,$b]},{"type":"vertical-stack","cards":[$b,$b]},$b,$b]}""" },
            "titled column" to { a, b -> """{"type":"horizontal-stack","cards":[$a,{"type":"vertical-stack","title":"Den","cards":[$b]},$b,$b]}""" },
        )
        fun light(action: String) = """{"type":"tile","entity":"light.desk","tap_action":$action,"icon_tap_action":$action}"""
        // Android offers a touch to the tile on top first. One that has no use for it is where the button under it could get it.
        val neighbors = mapOf(
            light("""{"action":"perform-action","perform_action":"light.toggle"}""") to listOf("light.toggle"),
            light("""{"action":"none"}""") to emptyList(),
            """{"type":"markdown","content":"Hi"}""" to emptyList(),
        )
        for (rtl in listOf(false, true)) for ((neighbor, its) in neighbors) for ((nest, layout) in layouts) {
            val name = "$nest of $neighbor"
            HaLocale.set(FrontendLocale(language = if (rtl) "he" else "en"), notify = false)
            // First: only the page put on the screen last takes taps.
            val (_, bare) = dashboard(lock(""), neighbor, layout)
            val (vitro, drawn) = dashboard(lock("""{"type":"lock-commands"}"""), neighbor, layout)
            val own = all(vitro).filterIsInstance<TileCardView>().first { t -> all(t).any { it is ButtonGroup } }
            // Its place on that page too: the last of two 14.25 px buttons, 12 px apart, from 50.25 px.
            val from = all(own).filterIsInstance<ButtonGroup>().single().let { boxOf(it, vitro) }
            val card = boxOf(own, vitro)
            for (box in List(2) { all(own).filterIsInstance<ButtonGroup>().single().getChildAt(it) as ViewGroup }) {
                assertEquals("$name: an icon as wide as its narrow button", box.width to box.width, box.getChildAt(0).run { width to height })
            }
            assertEquals("$name, rtl $rtl: the row in the tile", 50.25, (if (rtl) card.right - from.right else from.left - card.left).toDouble(), 1.0)
            val unlock = boxOf(all(own).filterIsInstance<ButtonGroup>().single().getChildAt(1), vitro)
            val tiles = all(vitro).filterIsInstance<CardSurface>().filter { it !== own }.map { boxOf(it, vitro) }
            var over = 0
            var past = 0
            for (y in unlock.top + 1 until unlock.bottom step 5) for (x in unlock.left until unlock.right) {
                val at = "$name, rtl $rtl: $x, $y of $unlock"
                val tile = tiles.firstOrNull { it.contains(x, y) }
                if (tile != null) {
                    over++
                    assertEquals(at, its, tap(vitro, x + 0.5f, y + 0.5f))
                    // What's behind a tile shows past its round corners, 12 px. The tap there is the tile's all the same.
                    val corner = minOf(x - tile.left, tile.right - 1 - x) < 12 && minOf(y - tile.top, tile.bottom - 1 - y) < 12
                    if (!corner) assertEquals("$at: the tile is on top", bare.getPixel(x, y), drawn.getPixel(x, y))
                } else if (!boxOf(own, vitro).contains(x, y)) {
                    past++
                    // A round corner of the button is still the button's.
                    assertEquals(at, listOf("lock.unlock"), tap(vitro, x + 0.5f, y + 0.5f))
                }
            }
            assertTrue("$name, rtl $rtl: $unlock over $tiles, $past px beside them", over > 0 && past > 0)
        }
    }
}
