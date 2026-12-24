package dev.glassworks.notifications

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.ViewBlock
import dev.glassworks.engine.ViewProblem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.concurrent.CompletableFuture

/** A dashboard view in a notification's card (`"size": "card"`), with a page that answers when the test says so. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-mdpi")
class ViewInCardTest {
    private var t = 0L
    private var screenOn = true
    private val hub = NotificationsHub()
    private val center = NotificationCenter(
        NotificationStore({ t }),
        object : NotificationOutputs {
            override fun render(cards: List<NotificationStore.Entry>, page: NotificationStore.Entry?, list: List<NotificationStore.Entry>) =
                hub.publish(NotificationsHub.State(cards, page, list))
            override fun wake(overNight: Boolean) {}
            override fun play(sound: Sound, critical: Boolean) {}
        },
        {}, { false }, { "http://homeassistant.local:8123" }, { t }, { _, _ -> CompletableFuture<Unit>() },
    ).also { hub.attach(it) }

    /** One ask of the page: what for, how to answer it, and whether it was let go. */
    private class Ask(val block: ViewBlock, val answer: (View?, ViewProblem?) -> Unit) { var closed = false }

    private val asks = ArrayList<Ask>()
    private var drawsViews = true
    private val touches = ArrayList<Int>()

    private val root = FrameLayout(Robolectric.buildActivity(Activity::class.java).setup().get()).also { (it.context as Activity).setContentView(it) }

    private val overlay = root.let {
        NotificationOverlay(root.context, hub, images = null, now = { t }).also {
            root.addView(it, FrameLayout.LayoutParams(-1, -1))
            it.dispatchWindowVisibilityChanged(View.VISIBLE)
            it.screenOn = { screenOn }
            it.openBlock = { block, done ->
                if (!drawsViews) null else Ask(block, done).let { a -> asks += a; AutoCloseable { a.closed = true } }
            }
            hub.addListener { s -> it.update(s) }
        }
    }

    private fun views(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
    }

    /** The S1's screen: Robolectric's window has a title bar on it. */
    private fun layout() {
        root.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 960, 480)
    }

    private fun later(ms: Long) { t += ms; shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)); layout() }

    /** What the page would draw: a view that takes touches. */
    private fun thermostat(height: Int = 120) = object : View(overlay.context) {
        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), height)
        override fun onTouchEvent(e: MotionEvent): Boolean { touches += e.actionMasked; return true }
    }

    private fun post(extra: String = "", title: String = "Heating", url: String = "/panel-cards/heating") {
        center.handle("It's cold downstairs", title, """{"url":"$url","size":"card"$extra}""")
        later(10)
    }

    private fun holder() = views(overlay).filterIsInstance<ViewInCard>().singleOrNull()
    private fun text(s: String) = views(overlay).filterIsInstance<TextView>().firstOrNull { it.text.toString() == s }

    /** Whether a person sees [v]. */
    private fun seen(v: View?): Boolean = v != null && v.isShown && generateSequence(v) { it.parent as? View }.all { it.alpha > 0f }

    private fun tap(v: View) {
        val at = android.graphics.Rect(0, 0, v.width, v.height).also { overlay.offsetDescendantRectToMyCoords(v, it) }
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(0, 10, action, at.exactCenterX(), at.exactCenterY(), 0)
            overlay.dispatchTouchEvent(e)
            e.recycle()
        }
        later(10)
    }

    @Test
    fun theCardHoldsTheViewAndTakesTouches() {
        post(""","actions":[{"action":"boost","title":"Boost"}]""")
        val ask = asks.single()
        assertEquals("panel-cards", ask.block.dashboard)
        assertEquals("heating", ask.block.view)
        assertFalse("not grown on screen: it waits for the view", seen(text("Heating")))
        val view = thermostat()
        ask.answer(view, null)
        later(10)
        assertTrue(seen(view))
        assertTrue(seen(text("Heating")) && seen(text("Boost")))
        assertNull("the dashboard stays", hub.state.page)
        tap(view)
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), touches)
    }

    @Test
    fun aViewThatIsLateDoesntHoldTheNotificationBack() {
        post()
        later(NotificationOverlay.VIEW_WAIT_MS)
        assertTrue(seen(text("Heating")))
    }

    @Test
    fun whatTheCardCantHoldOpensAsHalfTheScreen() {
        for (problem in ViewProblem.entries - ViewProblem.OFFLINE) {
            post(""","tag":"heating"""")
            asks.last().answer(null, problem)
            later(10)
            assertEquals("$problem", ViewSize.HALF, hub.state.page?.notification?.size)
            assertTrue(hub.state.cards.isEmpty())
            assertNull(holder())
            center.handle("clear_notification", "", """{"tag":"heating"}""")
        }
        drawsViews = false // the browser engine
        post()
        assertEquals(ViewSize.HALF, hub.state.page?.notification?.size)
    }

    @Test
    fun awayItSaysSoAndAsksAgain() {
        post()
        asks.single().answer(null, ViewProblem.OFFLINE)
        later(10)
        assertTrue(seen(text("Waiting for Home Assistant")))
        later(ViewInCard.RETRY_MS)
        assertEquals(2, asks.size)
        assertTrue("one at a time", asks[0].closed)
        asks[1].answer(thermostat(), null)
        later(10)
        assertNull(text("Waiting for Home Assistant"))
    }

    /** A normal card folds after 15 s, but not from under someone's finger. */
    @Test
    fun usingItKeepsIt() {
        post(title = "Left alone")
        asks.last().answer(thermostat(), null)
        later(16_000)
        assertNull("folded into the list", holder())
        assertTrue(asks.last().closed)
        center.handle("clear_notification", "", """{"tag":"x"}""")

        post(title = "Used")
        val view = thermostat()
        asks.last().answer(view, null)
        later(10)
        tap(view)
        later(60_000)
        assertTrue(seen(view))
        assertFalse(asks.last().closed)
    }

    /** Another notification's news doesn't rebuild the card a finger may be on, and a same-tag update keeps the view. */
    @Test
    fun theViewStaysThroughChanges() {
        post(""","tag":"heating"""")
        val view = thermostat()
        asks.single().answer(view, null)
        later(10)
        val card = holder()!!.parent
        center.handle("Rinsing", "Washer", """{"live_update":true,"tag":"w","critical_text":"Rinse"}""")
        overlay.update(hub.state)
        assertSame("the same card", card, holder()!!.parent)
        post(""","tag":"heating"""", title = "Warmer now")
        assertEquals("the page isn't asked again", 1, asks.size)
        assertTrue(seen(text("Warmer now")) && seen(view))
        assertNull(text("Heating"))
        post(""","tag":"heating"""", url = "/panel-cards/other")
        assertEquals("another view", 2, asks.size)
        assertTrue(asks[0].closed)
    }

    /** Two notifications that show the same view, without a tag, are two: using one doesn't keep the other. */
    @Test
    fun anotherNotificationOfTheSameViewStartsAnew() {
        post(title = "Used")
        val view = thermostat()
        asks.last().answer(view, null)
        later(10)
        tap(view)
        post(title = "Another")
        assertEquals(2, asks.size)
        asks.last().answer(thermostat(), null)
        later(16_000)
        assertTrue("folded: the first is back in front", seen(text("Used")))
        assertNull(text("Another"))
    }

    @Test
    fun aNewerCardInFrontLetsItGoAndItComesBack() {
        post()
        asks.single().answer(thermostat(), null)
        center.handle("On the porch", "Parcel", "")
        later(10)
        assertTrue(asks[0].closed)
        assertNull(holder())
        hub.dismiss(hub.state.cards.first { it.notification.title == "Parcel" }.id)
        later(10)
        assertEquals(2, asks.size)
        assertNotNull(holder())
    }

    /** With the screen off nothing runs, and what it showed isn't seen again before it's drawn anew. */
    @Test
    fun theScreenOffLetsItGo() {
        post(""","priority":"high"""")
        val old = thermostat()
        asks.single().answer(old, null)
        later(10)
        val height = holder()!!.height
        screenOn = false
        overlay.update(hub.state)
        assertTrue(asks[0].closed)
        screenOn = true
        overlay.update(hub.state)
        later(10)
        assertEquals(2, asks.size)
        assertFalse("may no longer be so", seen(old))
        assertEquals("its room stays", height, holder()!!.height)
        val new = thermostat()
        asks[1].answer(new, null)
        later(10)
        assertTrue(seen(new))
    }

    @Test
    fun moreInfoOpenedFromItIsNotCovered() {
        post(""","priority":"high"""")
        val view = thermostat()
        asks.single().answer(view, null)
        later(10)
        val use = asks.single().block.use!!
        use.onSheet(true)
        assertTrue("opened from elsewhere, the card stays to be seen", seen(view))
        use.onSheet(false)
        tap(view)
        use.onSheet(true)
        assertFalse(seen(view))
        use.onSheet(false)
        assertTrue(seen(view))
        // The screen went off with it open: nobody says any more when it closes.
        use.onSheet(true)
        screenOn = false
        overlay.update(hub.state)
        screenOn = true
        overlay.update(hub.state)
        later(NotificationOverlay.VIEW_WAIT_MS)
        assertTrue(seen(text("Heating")))
    }

    @Test
    fun aTallViewScrollsInTheCard() {
        post(""","actions":[{"action":"boost","title":"Boost"}]""")
        val view = thermostat(2_000)
        asks.single().answer(view, null)
        later(10)
        val boost = text("Boost")!!
        val at = android.graphics.Rect(0, 0, boost.width, boost.height).also { overlay.offsetDescendantRectToMyCoords(boost, it) }
        assertTrue("its button is on the screen: $at of ${overlay.height}", at.bottom <= overlay.height)
        val card = holder()!!.parent.parent.parent as View // its text and the view scroll in it
        assertEquals("clear of the screen's edge, as at the top", 480 - NotificationOverlay.MARGIN_DP.toInt(), android.graphics.Rect(0, 0, card.width, card.height).also { overlay.offsetDescendantRectToMyCoords(card, it) }.bottom)
        assertTrue(views(overlay).filterIsInstance<android.widget.ScrollView>().any { it.canScrollVertically(1) })
    }
}
