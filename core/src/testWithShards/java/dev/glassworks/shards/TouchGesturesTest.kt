/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** The gestures shards may hear of (#3919): each one made as a person makes it, and what's close to one but isn't. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TouchGesturesTest {
    private val made = ArrayList<String>()
    private val gestures = TouchGestures { made += "$it" }
    private var area = TouchGestures.Area(1280, 800, 1f)
    private var downAt = 0L

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** One event with [points], the fingers down now, about finger [index]. */
    private fun send(action: Int, points: List<Pair<Float, Float>>, index: Int = 0, watch: Boolean = true) {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) downAt = now
        val ids = Array(points.size) { n -> MotionEvent.PointerProperties().apply { id = n } }
        val at = Array(points.size) { n -> MotionEvent.PointerCoords().apply { x = points[n].first; y = points[n].second; pressure = 1f; size = 1f } }
        val full = action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        val ev = MotionEvent.obtain(downAt, now, full, points.size, ids, at, 0, 0, 1f, 1f, 0, 0, 0, 0)
        gestures.touch(ev, area, watch)
        ev.recycle()
    }

    private fun send(action: Int, at: Pair<Float, Float>, watch: Boolean = true) = send(action, listOf(at), watch = watch)

    private fun tap(at: Pair<Float, Float>, ms: Long = 60, pause: Long = 150, watch: Boolean = true) {
        send(MotionEvent.ACTION_DOWN, at, watch = watch)
        pass(ms)
        send(MotionEvent.ACTION_UP, at)
        pass(pause)
    }

    /** Two fingers from [a] and [b], each moved by its own way in five steps over [ms], then lifted. */
    private fun twoFingers(a: Pair<Float, Float>, b: Pair<Float, Float>, wayA: Pair<Float, Float>, wayB: Pair<Float, Float> = wayA, ms: Long = 250, apart: Long = 30) {
        send(MotionEvent.ACTION_DOWN, a)
        pass(apart)
        send(MotionEvent.ACTION_POINTER_DOWN, listOf(a, b), index = 1)
        fun at(p: Pair<Float, Float>, way: Pair<Float, Float>, n: Int) = p.first + way.first * n / 5 to p.second + way.second * n / 5
        for (n in 1..5) {
            pass(ms / 5)
            send(MotionEvent.ACTION_MOVE, listOf(at(a, wayA, n), at(b, wayB, n)))
        }
        send(MotionEvent.ACTION_POINTER_UP, listOf(at(a, wayA, 5), at(b, wayB, 5)), index = 1)
        send(MotionEvent.ACTION_UP, at(a, wayA, 5))
        pass(2_000)
    }

    @Test fun `a run of corner taps is one gesture, counted when it's over`() {
        repeat(3) { tap(TOP_RIGHT) }
        assertEquals("not two taps first", emptyList<String>(), made)
        pass(400)
        assertEquals(listOf("CornerTaps(TOP_RIGHT, 3)"), made)
        pass(1_500) // sooner, the next corner also makes a sequence with this one
        repeat(2) { tap(BOTTOM_LEFT) }
        pass(400)
        assertEquals("CornerTaps(BOTTOM_LEFT, 2)", made.last())
        assertEquals(2, made.size)
    }

    @Test fun `taps before a hold, a drag or a long touch in their corner are still a run`() {
        val taps = "CornerTaps(TOP_RIGHT, 2)"
        repeat(2) { tap(TOP_RIGHT) }
        send(MotionEvent.ACTION_DOWN, TOP_RIGHT)
        pass(1_100)
        send(MotionEvent.ACTION_UP, TOP_RIGHT)
        assertEquals(listOf(taps, "CornerHold(TOP_RIGHT)"), made)
        made.clear()
        repeat(2) { tap(TOP_RIGHT) }
        send(MotionEvent.ACTION_DOWN, TOP_RIGHT)
        send(MotionEvent.ACTION_MOVE, TOP_RIGHT.first - 40 to TOP_RIGHT.second)
        assertEquals("as the drag begins", listOf(taps), made)
        send(MotionEvent.ACTION_UP, TOP_RIGHT)
        made.clear()
        repeat(2) { tap(TOP_RIGHT) }
        tap(TOP_RIGHT, ms = 500, pause = 2_000)
        assertEquals(listOf(taps), made)
    }

    @Test fun `moves Android batched into one event count, each of them`() {
        /** One move event through [places], each a place for every finger. */
        fun batched(vararg places: List<Pair<Float, Float>>) {
            fun coords(at: List<Pair<Float, Float>>) = Array(at.size) { n -> MotionEvent.PointerCoords().apply { x = at[n].first; y = at[n].second; pressure = 1f; size = 1f } }
            val ids = Array(places[0].size) { n -> MotionEvent.PointerProperties().apply { id = n } }
            val now = SystemClock.uptimeMillis()
            val ev = MotionEvent.obtain(downAt, now, MotionEvent.ACTION_MOVE, ids.size, ids, coords(places[0]), 0, 0, 1f, 1f, 0, 0, 0, 0)
            places.drop(1).forEach { ev.addBatch(now, coords(it), 0) }
            assertEquals(places.size - 1, ev.historySize)
            gestures.touch(ev, area, true)
            ev.recycle()
        }
        // There and back between two events: a drag, not a hold.
        send(MotionEvent.ACTION_DOWN, TOP_RIGHT)
        batched(listOf(TOP_RIGHT.first - 40 to TOP_RIGHT.second), listOf(TOP_RIGHT))
        pass(1_100)
        send(MotionEvent.ACTION_UP, TOP_RIGHT)
        // A pinch on the way to where a swipe ends, then the swipe without it.
        val a = 600f to 400f
        val b = 720f to 400f
        val ends = listOf(340f to 400f, 460f to 400f)
        for (between in listOf(listOf(580f to 400f, 460f to 400f), listOf(470f to 400f, 590f to 400f))) {
            assertEquals(emptyList<String>(), made)
            send(MotionEvent.ACTION_DOWN, a)
            send(MotionEvent.ACTION_POINTER_DOWN, listOf(a, b), index = 1)
            pass(200)
            batched(between, ends)
            send(MotionEvent.ACTION_POINTER_UP, ends, index = 1)
            send(MotionEvent.ACTION_UP, ends[0])
            pass(2_000)
        }
        assertEquals(listOf("TwoFingerSwipe(LEFT)"), made)
    }

    @Test fun `one tap, slow taps, long taps and taps elsewhere are nothing`() {
        tap(TOP_RIGHT, pause = 2_000)
        repeat(3) { tap(TOP_RIGHT, pause = 700) }
        repeat(3) { tap(TOP_RIGHT, ms = 450) }
        repeat(3) { tap(CENTER) }
        pass(2_000)
        assertEquals(emptyList<String>(), made)
    }

    @Test fun `taps in the settings' corner are never reported`() {
        repeat(5) { tap(TOP_LEFT) }
        repeat(2) { tap(TOP_LEFT) }
        pass(2_000)
        assertEquals(emptyList<String>(), made)
    }

    @Test fun `corners in an order are reported at each tap, and start again after a repeat, another place or a pause`() {
        tap(TOP_LEFT, pause = 600)
        tap(BOTTOM_RIGHT, pause = 600)
        tap(TOP_RIGHT, pause = 600)
        assertEquals(listOf("CornerSequence([TOP_LEFT, BOTTOM_RIGHT])", "CornerSequence([TOP_LEFT, BOTTOM_RIGHT, TOP_RIGHT])"), made)
        made.clear()
        tap(CENTER)
        tap(TOP_LEFT)
        assertEquals("a touch elsewhere", emptyList<String>(), made)
        tap(TOP_LEFT)
        tap(BOTTOM_LEFT)
        assertEquals("a repeat", listOf("CornerSequence([TOP_LEFT, BOTTOM_LEFT])"), made)
        made.clear()
        pass(1_500)
        tap(TOP_RIGHT)
        assertEquals("a pause", emptyList<String>(), made)
    }

    @Test fun `a sequence keeps its last eight corners`() {
        repeat(6) { tap(TOP_RIGHT); tap(BOTTOM_LEFT) }
        assertEquals("CornerSequence([" + List(4) { "TOP_RIGHT, BOTTOM_LEFT" }.joinToString() + "])", made.last())
    }

    @Test fun `a corner held still for a second is a hold, once, and a drag or a hold elsewhere isn't`() {
        send(MotionEvent.ACTION_DOWN, TOP_LEFT)
        pass(990)
        assertEquals(emptyList<String>(), made)
        pass(20)
        assertEquals(listOf("CornerHold(TOP_LEFT)"), made)
        pass(3_000)
        send(MotionEvent.ACTION_UP, TOP_LEFT)
        made.clear()
        send(MotionEvent.ACTION_DOWN, TOP_RIGHT)
        send(MotionEvent.ACTION_MOVE, TOP_RIGHT.first - 40 to TOP_RIGHT.second)
        pass(2_000)
        send(MotionEvent.ACTION_UP, TOP_RIGHT)
        send(MotionEvent.ACTION_DOWN, CENTER)
        pass(2_000)
        send(MotionEvent.ACTION_UP, CENTER)
        assertEquals(emptyList<String>(), made)
    }

    @Test fun `two and three fingers held are different gestures, and four are none`() {
        fun hold(fingers: Int) {
            val at = List(fingers) { n -> 400f + 100 * n to 400f }
            send(MotionEvent.ACTION_DOWN, at[0])
            for (n in 1 until fingers) {
                pass(40)
                send(MotionEvent.ACTION_POINTER_DOWN, at.take(n + 1), index = n)
            }
            pass(1_100)
            send(MotionEvent.ACTION_CANCEL, at[0])
        }
        hold(2)
        hold(3)
        hold(4)
        assertEquals(listOf("FingerHold(2)", "FingerHold(3)"), made)
    }

    @Test fun `two fingers side by side are a swipe each way`() {
        val a = 600f to 400f
        val b = 720f to 380f
        for (way in listOf(-260f to 20f, 260f to -20f, 20f to -230f, 0f to 230f)) twoFingers(a, b, way)
        assertEquals(listOf("LEFT", "RIGHT", "UP", "DOWN").map { "TwoFingerSwipe($it)" }, made)
    }

    @Test fun `a pinch, a turn, a slow drag, a short move and fingers landing apart are the dashboard's`() {
        val a = 500f to 400f
        val b = 700f to 400f
        twoFingers(a, b, 150f to 0f, -150f to 0f) // a pinch in
        twoFingers(a, b, -200f to 0f, 200f to 0f) // and out
        twoFingers(a, b, 0f to -150f, 0f to 150f) // a turn
        twoFingers(a, b, 260f to 0f, 120f to 0f) // a drag that zooms
        twoFingers(a, b, 260f to 0f, ms = 1_200) // a map's drag
        twoFingers(a, b, 60f to 0f)
        twoFingers(a, b, 200f to 190f) // neither across nor down
        twoFingers(a, b, 260f to 0f, apart = 400)
        assertEquals(emptyList<String>(), made)
    }

    @Test fun `a scroll joined by a second finger isn't a gesture`() {
        send(MotionEvent.ACTION_DOWN, CENTER)
        send(MotionEvent.ACTION_MOVE, CENTER.first to CENTER.second - 40)
        send(MotionEvent.ACTION_POINTER_DOWN, listOf(CENTER.first to CENTER.second - 40, 800f to 400f), index = 1)
        pass(1_500)
        send(MotionEvent.ACTION_CANCEL, CENTER)
        assertEquals(emptyList<String>(), made)
    }

    @Test fun `a touch that isn't the dashboard's is no gesture and ends the run before it`() {
        repeat(2) { tap(TOP_RIGHT) }
        tap(TOP_RIGHT, watch = false)
        pass(2_000)
        assertEquals("the taps before it count", listOf("CornerTaps(TOP_RIGHT, 2)"), made)
        made.clear()
        tap(TOP_RIGHT)
        tap(BOTTOM_LEFT, watch = false)
        tap(BOTTOM_LEFT)
        pass(2_000)
        send(MotionEvent.ACTION_DOWN, TOP_RIGHT, watch = false)
        pass(2_000)
        send(MotionEvent.ACTION_UP, TOP_RIGHT)
        assertEquals(emptyList<String>(), made)
    }

    @Test fun `where a finger lifts or another lands counts, though no move said so`() {
        repeat(2) {
            send(MotionEvent.ACTION_DOWN, TOP_RIGHT)
            pass(60)
            send(MotionEvent.ACTION_UP, TOP_RIGHT.first - 40 to TOP_RIGHT.second)
            pass(150)
        }
        pass(2_000)
        val from = listOf(CENTER, CENTER.first + 100 to CENTER.second)
        send(MotionEvent.ACTION_DOWN, CENTER)
        send(MotionEvent.ACTION_POINTER_DOWN, listOf(CENTER.first to CENTER.second - 40, from[1]), index = 1)
        pass(1_500)
        send(MotionEvent.ACTION_CANCEL, CENTER)
        assertEquals("neither taps nor a hold", emptyList<String>(), made)
        send(MotionEvent.ACTION_DOWN, CENTER)
        send(MotionEvent.ACTION_POINTER_DOWN, from, index = 1)
        pass(200)
        send(MotionEvent.ACTION_POINTER_UP, from.map { it.first - 200 to it.second }, index = 1)
        send(MotionEvent.ACTION_UP, CENTER.first - 200 to CENTER.second)
        assertEquals(listOf("TwoFingerSwipe(LEFT)"), made)
    }

    @Test fun `corners and swipes fit a small, dense screen`() {
        area = TouchGestures.Area(480, 480, 2f)
        // 80 dp would be a third of this screen: a quarter is the most.
        repeat(2) { tap(470f to 470f) }
        pass(400)
        repeat(2) { tap(350f to 350f) }
        pass(400)
        twoFingers(200f to 200f, 300f to 200f, 130f to 0f)
        assertEquals(listOf("CornerTaps(BOTTOM_RIGHT, 2)", "TwoFingerSwipe(RIGHT)"), made)
    }

    private companion object {
        val TOP_LEFT = 10f to 10f
        val TOP_RIGHT = 1270f to 10f
        val BOTTOM_LEFT = 10f to 790f
        val BOTTOM_RIGHT = 1270f to 790f
        val CENTER = 640f to 400f
    }
}
