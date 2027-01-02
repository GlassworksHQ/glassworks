/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.HandPace
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.onceStill
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

/** A page that's moved while the cards below its first screen are still being built ([HandPace]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1280dp-h800dp-mdpi")
class HandPaceTest {
    @get:Rule val mainThread = MainThreadChecks()
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private lateinit var activity: Activity
    private lateinit var vv: VitroView
    private val store = EntityStore()
    private val chunks = ArrayList<Int>()
    private var built = false

    @Before fun setUp() {
        HaDisplay.reset()
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    }

    @After fun tearDown() {
        ShadowChoreographer.setPaused(false)
        pass(100)
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun tile(i: Int) = JSONObject().put("type", "tile").put("entity", "sensor.t_$i")
    private fun list(i: Int, rows: Int) = JSONObject().put("type", "entities").put("title", "List $i").put("entities", JSONArray((0 until rows).map { "sensor.t_$it" }))

    /** What each look at the clock costs, ms. */
    private var costMs = 25L

    /** Opens a page of [cards], up to its first screen. With 25 ms a look a chunk makes one card, and every frame is a busy one. */
    private fun open(cards: List<JSONObject>, sections: Boolean = false) {
        val view = if (sections) JSONObject().put("type", "sections").put("sections", JSONArray().put(JSONObject().put("type", "grid").put("cards", JSONArray(cards))))
        else JSONObject().put("cards", JSONArray(cards))
        openView(view)
    }

    /** Opens [view] as the dashboard's first view, up to its first screen. */
    private fun openView(view: JSONObject) {
        val states = JSONObject()
        for (i in 0 until 200) states.put("sensor.t_$i", JSONObject().put("s", "${1_000 + i}").put("a", JSONObject().put("friendly_name", "Sensor $i")))
        store.applyCompressedEvent(JSONObject().put("a", states), emptySet())
        store.markSnapshot(emptySet())
        vv = VitroView(activity, store, Color.BLACK)
        var now = 0L
        costMs = 25
        vv.scheduler.sliceClock = { now += costMs; now }
        vv.scheduler.hand.workClock = vv.scheduler.sliceClock
        vv.scheduler.onChunk = { chunks += it.size }
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN })
        vv.onMetrics = { built = true }
        activity.setContentView(vv)
        pass(0)
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(view).put(JSONObject().put("title", "Other").put("path", "other").put("cards", JSONArray().put(tile(0)))))), null)
        var told = false
        vv.onFirstScreenDrawn = { told = true }
        while (!told && !built) pass(16)
        assertTrue("cards are still to come", vv.buildInProgress)
        chunks.clear()
    }

    private var downAt = 0L
    private fun touch(action: Int, x: Float, y: Float) = MotionEvent.obtain(downAt, SystemClock.uptimeMillis(), action, x, y, 0).let { vv.dispatchTouchEvent(it); it.recycle() }
    private fun down() { downAt = SystemClock.uptimeMillis(); touch(MotionEvent.ACTION_DOWN, 640f, 600f) }

    /** One frame with the finger [dx], [dy] from where it came down. */
    private fun move(dx: Float, dy: Float) { touch(MotionEvent.ACTION_MOVE, 640f + dx, 600f + dy); pass(16) }

    /** What's left below what's seen of the page as it is. */
    private fun below() = vv.currentScroll()!!.let { it.getChildAt(0).height - it.scrollY - it.height }
    private fun finish() { var n = 0; while (!built && n++ < 3_000) pass(16); assertTrue("the whole page is there", built) }
    private fun texts(v: View = vv.viewCache.getValue(0)): List<String> = when (v) {
        is TextView -> listOf(v.text.toString())
        // A list's row draws its own words, and says them.
        is ViewGroup -> listOfNotNull(v.contentDescription?.toString()) + (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> listOfNotNull(v.contentDescription?.toString())
    }

    @Test fun underAFingerItBuildsInSmallStepsUntilAScreenIsReadyAndThenWaits() {
        open(List(160) { tile(it) })
        down()
        var frames = 0
        // In each column.
        fun ready() = vv.scheduler.hand.ahead(vv.scheduler.building!!, vv.currentScroll()!!)
        val screen = vv.currentScroll()!!.height
        while (ready() < screen && frames++ < 400) move((frames % 2).toFloat(), 0f)
        assertTrue("a screen is ready after $frames frames", ready() >= screen)
        assertTrue("one card at a time: $chunks", chunks.isNotEmpty() && chunks.all { it <= 1 })
        assertTrue("cards are still to come", vv.buildInProgress)
        chunks.clear()
        repeat(20) { move((it % 2).toFloat(), 0f) }
        assertEquals("nothing is built now: ${ready()} ready of $screen after $frames frames", emptyList<Int>(), chunks)
        // The finger rests on the page, and stays.
        pass(HandPace.STILL_MS)
        repeat(4) { pass(16) }
        assertTrue("it goes on right away: $chunks", chunks.isNotEmpty())
        finish()
    }

    /** The frames of an easy scroll have time left: the page goes on in them, a card each, though a screen is ready. */
    @Test fun framesWithRoomAreUsed() {
        open(List(160) { tile(it) })
        down()
        costMs = 0
        fun ready() = vv.scheduler.building?.let { vv.scheduler.hand.ahead(it, vv.currentScroll()!!) } ?: Int.MAX_VALUE
        var n = 0
        while (ready() < vv.currentScroll()!!.height && n++ < 400) move((n % 2).toFloat(), 0f)
        chunks.clear()
        repeat(20) { move((it % 2).toFloat(), 0f) }
        assertTrue("it goes on, a card a frame: $chunks", chunks.size >= 5 && chunks.all { it <= 1 })
    }

    /** A graph takes a frame and more: it waits for the page to stand, unless it's about to be seen. */
    @Test fun aBigCardWaitsForThePageToStandAndSmallOnesGoPastIt() {
        open(List(120) { tile(it) } + JSONObject().put("type", "history-graph").put("entities", JSONArray().put("sensor.t_1")) + List(60) { tile(120 + it) })
        down()
        costMs = 0
        fun left() = vv.viewCache.unfinished[0]?.steps?.map { it.card.type }.orEmpty()
        var n = 0
        while (left().size > 20 && n++ < 400) move((n % 2).toFloat(), 0f)
        assertTrue("small ones after it are made: ${left()}", left().size <= 20)
        assertEquals("it's still to come", 1, left().count { it == "history-graph" })
        pass(HandPace.STILL_MS)
        repeat(4) { pass(16) }
        assertEquals("made once the page stands", 0, left().count { it == "history-graph" })
        finish()
    }

    /** The finger is faster than the page: the card whose place is in view comes first, a big one too, and the page builds at full speed. */
    @Test fun anEmptyPlaceInViewIsFilledFirstAndAtFullSpeed() {
        open(List(120) { tile(it) } + JSONObject().put("type", "history-graph").put("entities", JSONArray().put("sensor.t_1")) + List(60) { tile(120 + it) })
        down()
        costMs = 0
        fun left() = vv.viewCache.unfinished[0]?.steps?.map { it.card.type }.orEmpty()
        var n = 0
        while (left().size > 40 && n++ < 400) move((n % 2).toFloat(), 0f)
        assertEquals("the graph waits", 1, left().count { it == "history-graph" })
        costMs = 5
        chunks.clear()
        repeat(4) {
            vv.currentScroll()!!.let { it.scrollTo(0, it.getChildAt(0).height) }
            pass(16)
        }
        assertTrue("it still moves", vv.scheduler.hand.moving)
        assertEquals("the graph is made", 0, left().count { it == "history-graph" })
        assertTrue("several cards a frame: $chunks", chunks.any { it > 1 })
        finish()
    }

    /** One swipe, and the page comes to rest: what's left comes at once, at the pace of a page nobody touched. */
    @Test fun afterASwipeTheRestComesAtOnce() {
        fun framesToTheEnd(): Int { var n = 0; while (!built && n++ < 3_000) pass(16); return n }
        open(List(160) { tile(it) })
        val untouched = framesToTheEnd()
        built = false
        open(List(160) { tile(it) })
        down()
        for (i in 1..12) move(0f, -20f * i)
        touch(MotionEvent.ACTION_UP, 640f, 360f)
        var at = -1
        while (vv.currentScroll()!!.scrollY != at) { at = vv.currentScroll()!!.scrollY; repeat(3) { pass(16) } }
        assertTrue("cards are still to come", vv.buildInProgress)
        val after = framesToTheEnd()
        assertTrue("$after frames after the swipe, $untouched without one", after <= untouched + HandPace.STILL_MS / 16 + 2)
    }

    @Test fun aHandThatNeverStopsGetsThePageAllTheSame() {
        open(List(160) { tile(it) })
        down()
        var n = 0
        while (!built && n++ < 2_000) move((n % 2).toFloat(), 0f)
        assertTrue("whole after $n frames", built)
    }

    /** The page is there in time: the finger drags it up as fast as it's built, and never comes to its end. */
    @Test fun aScrollNeverRunsIntoTheEndOfWhatsReady() {
        open(List(160) { tile(it) })
        down()
        var least = Int.MAX_VALUE
        for (i in 1..60) { move(0f, -8f * i); if (vv.buildInProgress) least = minOf(least, below()) }
        assertTrue("$least px were left", least > 0)
        touch(MotionEvent.ACTION_UP, 640f, 120f)
        finish()
    }

    /** A list comes a few rows at a time, and is the very same in the end. */
    @Test fun aLongListIsBuiltInPartsAndComesOutTheSame() {
        for (sections in listOf(false, true)) {
            val cards = List(12) { tile(it) } + List(24) { list(it, 14) }
            built = false
            open(cards, sections)
            finish()
            val plain = texts()
            val near = changed("66666")
            assertTrue("lists show it", near > 0)
            built = false
            open(cards, sections)
            down()
            var parts = 0
            repeat(200) { n ->
                move((n % 2).toFloat(), 0f)
                if (vv.viewCache.unfinished[0]?.steps?.firstOrNull()?.parts != null) parts++
            }
            assertTrue("in parts", parts > 0)
            touch(MotionEvent.ACTION_UP, 640f, 600f)
            finish()
            assertEquals("sections $sections", plain, texts())
            // Each of them goes on as any other card does.
            assertEquals("sections $sections", near, changed("77777"))
        }
    }

    /** How many lists show a new value: those far from the screen do once they come near. */
    private fun changed(value: String): Int {
        store.applyCompressedEvent(JSONObject("""{"c": {"sensor.t_13": {"+": {"s": "$value"}}}}"""))
        pass(1_500)
        return texts().count { it.replace(",", "").endsWith(value) && "Sensor 13" in it }
    }

    /** Names came while a list was half made, or the page was left: nothing half made stays. */
    @Test fun aHalfMadeListIsBegunAgainOrGoesWithThePage() {
        val cards = List(12) { tile(it) } + List(24) { list(it, 14) }
        open(cards)
        down()
        fun half() = vv.viewCache.unfinished[0]?.steps?.firstOrNull()?.parts
        fun untilHalf() { var n = 0; while (half() == null && n++ < 200) move((n % 2).toFloat(), 0f); assertTrue("half made", half() != null) }
        untilHalf()
        val old = half()
        store.renotifyAll()
        repeat(4) { move((it % 2).toFloat(), 0f) }
        assertFalse("begun again", old === half())
        untilHalf()
        touch(MotionEvent.ACTION_UP, 640f, 600f)
        vv.navigateToView("other")
        pass(200)
        assertFalse("it went with the page", vv.viewCache.unfinished[0]?.steps?.any { it.parts != null } == true)
        built = false
        vv.navigateToView(null)
        finish()
        assertEquals("all of them", 24, texts().count { it.startsWith("List ") })
    }

    /** What builds the whole page again waits for the finger to go and the page to rest, also when a frame of the swipe takes long. */
    @Test fun whatRebuildsThePageWaitsUntilItRests() {
        open(List(160) { tile(it) })
        var ran = 0
        vv.onceStill { ran++ }
        assertEquals("nobody touched it", 1, ran)
        down()
        move(0f, -20f)
        vv.onceStill { ran++ }
        // A finger that's on the page, in frames that take longer than a page needs to stand still.
        repeat(4) { pass(HandPace.STILL_MS + 30); move(0f, -20f * it) }
        pass(600)
        assertEquals("the finger is still on it", 1, ran)
        touch(MotionEvent.ACTION_UP, 640f, 560f)
        pass(HandPace.QUIET_MS - 50)
        assertEquals("it just left", 1, ran)
        pass(400)
        assertEquals(2, ran)
        finish()
    }

    /** TalkBack, a wheel or a key scrolls without a finger. */
    @Test fun aScrollWithoutAFingerCountsToo() {
        open(List(160) { tile(it) })
        repeat(6) { vv.currentScroll()!!.scrollBy(0, 4); pass(16) }
        assertTrue("one card at a time: $chunks", chunks.all { it <= 1 })
        assertTrue(vv.scheduler.hand.moving)
        pass(HandPace.STILL_MS)
        assertFalse(vv.scheduler.hand.moving)
        finish()
    }

    /** #5747: a hidden section's unplaced slots don't count as empty spots in view, and its cards are still built in the end. */
    @Test fun aHiddenSectionDoesNotForceFullSpeedWhileMoving() {
        fun fullTile(i: Int) = tile(i).put("grid_options", JSONObject().put("columns", 12))
        val hiddenCount = 14
        val hidden = JSONObject()
            .put("type", "grid")
            .put("visibility", JSONArray().put(JSONObject().put("condition", "state").put("entity", "sensor.t_0").put("state", "off")))
            .put("cards", JSONArray(List(hiddenCount) { fullTile(it) }))
        val visible = JSONObject()
            .put("type", "grid")
            .put("cards", JSONArray(List(24) { fullTile(hiddenCount + it) }))
        openView(JSONObject().put("type", "sections").put("sections", JSONArray().put(hidden).put(visible)))
        down()
        costMs = 5
        // Move through the remaining visible cards and into the hidden section's steps too.
        var n = 0
        while (vv.buildInProgress && n++ < 30) move((n % 2).toFloat(), 0f)
        assertTrue("one card at most per step while moving: $chunks", chunks.isNotEmpty() && chunks.all { it <= 1 })
        touch(MotionEvent.ACTION_UP, 640f, 600f)
        finish()
        val allTexts = texts()
        for (i in 0 until hiddenCount) {
            assertTrue("hidden section card $i was built", "Sensor $i" in allTexts)
        }
    }
}
