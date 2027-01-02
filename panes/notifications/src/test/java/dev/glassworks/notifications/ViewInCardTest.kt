/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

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

    /** What changes on the panel hasn't reached the overlay yet. */
    private var late = false
    private val touches = ArrayList<Int>()

    /** A picture comes once the test says so. */
    private val fetched = java.util.concurrent.CountDownLatch(1)

    private val root = FrameLayout(Robolectric.buildActivity(Activity::class.java).setup().get()).also { (it.context as Activity).setContentView(it) }

    private val overlay = root.let {
        NotificationOverlay(root.context, hub, images = { fetched.await(5, java.util.concurrent.TimeUnit.SECONDS); ImageFetch.Failed(HaImages.REFUSED) }, now = { t }).also {
            root.addView(it, FrameLayout.LayoutParams(-1, -1))
            it.dispatchWindowVisibilityChanged(View.VISIBLE)
            it.screenOn = { screenOn }
            it.openBlock = { block, done ->
                if (!drawsViews) null else Ask(block, done).let { a -> asks += a; AutoCloseable { a.closed = true } }
            }
            hub.addListener { s -> if (!late) it.update(s) }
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

    private fun touch(at: android.graphics.Rect, action: Int, dy: Float = 0f) {
        val e = MotionEvent.obtain(0, 10, action, at.exactCenterX(), at.exactCenterY() + dy, 0)
        overlay.dispatchTouchEvent(e)
        e.recycle()
    }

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

    /** An update came in just before the page said it can't draw the view, so that was said of a notification that is gone. */
    @Test
    fun anUpdateDoesntLoseThatItOpensAsHalf() {
        post(""","tag":"heating"""")
        late = true
        post(""","tag":"heating"""", title = "Warmer now")
        asks.single().answer(null, ViewProblem.NEEDS_WEB)
        assertNull(hub.state.page)
        late = false
        overlay.update(hub.state)
        later(10)
        assertEquals("Warmer now", hub.state.page?.notification?.title)
        assertEquals(ViewSize.HALF, hub.state.page?.notification?.size)
        assertNull(holder())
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

    /** An automation sends the temperature again while someone turns the thermostat. */
    @Test
    fun anUpdateLeavesTheFingerAndThePlaceAlone() {
        post(""","tag":"heating"""")
        val view = thermostat(1_000)
        asks.single().answer(view, null)
        later(10)
        val scroll = views(overlay).filterIsInstance<android.widget.ScrollView>().first { it.canScrollVertically(1) }
        scroll.scrollTo(0, 150)
        val finger = android.graphics.Rect().also { assertTrue(view.getGlobalVisibleRect(it)) } // the part the card shows
        touch(finger, MotionEvent.ACTION_DOWN)
        post(""","tag":"heating","actions":[{"action":"boost","title":"Boost"}]""", title = "Warmer now")
        assertTrue(seen(text("Warmer now")) && seen(text("Boost")))
        assertEquals(150, scroll.scrollY)
        touch(finger, MotionEvent.ACTION_MOVE, 3f)
        touch(finger, MotionEvent.ACTION_UP, 3f)
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP), touches)
        assertEquals(1, asks.size)
    }

    @Test
    fun itsPictureComesInLater() {
        post(""","image":"/api/camera_proxy/camera.porch"""")
        val view = thermostat()
        asks.single().answer(view, null)
        later(10)
        val card = holder()
        fetched.countDown()
        val until = System.currentTimeMillis() + 5_000
        fun said() = views(overlay).filterIsInstance<TextView>().any { "refused" in it.text }
        while (!said() && System.currentTimeMillis() < until) { Thread.sleep(10); later(10) }
        assertTrue(said())
        assertSame(card, holder())
        assertTrue(seen(view))
    }

    /** Home Assistant's own dialog or Assist is up, and nobody hears it close: the card waits in the list, to open again. */
    @Test
    fun aDialogItCantFollowSendsItToTheList() {
        post(""","priority":"high"""")
        val view = thermostat()
        asks.single().answer(view, null)
        later(10)
        tap(view)
        asks.single().block.use!!.onDialog()
        later(10)
        assertNull(holder())
        assertTrue(asks[0].closed)
        assertTrue("found again", seen(text("1 notification")) && seen(text("  ·  Show all")))
    }

    /** TalkBack presses a card without a touch. */
    @Test
    fun talkBackUsesItToo() {
        post()
        val view = thermostat()
        asks.single().answer(view, null)
        later(10)
        holder()!!.onRequestSendAccessibilityEvent(view, android.view.accessibility.AccessibilityEvent.obtain(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_CLICKED))
        later(60_000)
        assertTrue(seen(view))
    }

    /** The view had to open as half the screen: an update doesn't try the card again and close it under the person. */
    @Test
    fun anUpdateOfAHalfViewStaysOpen() {
        val opened = ArrayList<String?>()
        overlay.onPage = { opened += it }
        post(""","tag":"heating"""")
        asks.single().answer(null, ViewProblem.NEEDS_WEB)
        later(10)
        center.handle("", "Next", """{"url":"/next/0","size":"half"}""")
        post(""","tag":"heating"""", title = "Warmer now")
        assertEquals("Warmer now", hub.state.page?.notification?.title)
        assertEquals(ViewSize.HALF, hub.state.page?.notification?.size)
        assertEquals(1, asks.size)
        assertFalse("never back to the dashboard: $opened", null in opened)
        // Another view has its own try.
        post(""","tag":"heating"""", url = "/panel-cards/other")
        assertEquals(2, asks.size)
    }

    @Test
    fun openedFromTheListItIsInFront() {
        post(title = "First")
        asks.single().answer(thermostat(), null)
        val first = hub.state.list.single().id
        center.handle("On the porch", "Parcel", "")
        later(10)
        assertNull(holder())
        hub.show(first)
        later(10)
        assertNotNull(holder())
    }

    /** The cards stand on the notification's glass, so they're drawn for its colors, and again when those change. */
    @Test
    fun theCardsAreDrawnForTheGlass() {
        post()
        val first = asks.single().block
        assertTrue(first.clearCards)
        assertEquals(overlay.look.colors.tx, first.ink.text)
        assertEquals("the glass is solid", 255, android.graphics.Color.alpha(first.ink.ground!!))
        overlay.theme = { dev.glassworks.theme.Themes.pick("glassworks/light") }
        overlay.applyTheme()
        later(10)
        assertEquals(2, asks.size)
        assertFalse(asks[1].block.ink.dark)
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

    /** It was used, went behind another card and came back: an update still leaves it where it is. */
    @Test
    fun usedItStaysAfterItWasBehindAnother() {
        post(""","tag":"heating"""")
        val view = thermostat()
        asks.single().answer(view, null)
        later(10)
        tap(view)
        center.handle("On the porch", "Parcel", "")
        later(10)
        hub.dismiss(hub.state.cards.first { it.notification.title == "Parcel" }.id)
        later(10)
        asks.last().answer(thermostat(), null)
        post(""","tag":"heating"""", title = "Warmer now")
        later(60_000)
        assertTrue(seen(text("Warmer now")))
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
        var occupied = false
        overlay.onOccupied = { column, _, _ -> occupied = column != null }
        post(""","priority":"high"""")
        val view = thermostat()
        asks.single().answer(view, null)
        later(10)
        val use = asks.single().block.use!!
        assertTrue(occupied)
        use.onSheet(true)
        assertFalse(occupied)
        assertFalse(seen(view))
        use.onSheet(false)
        assertTrue(occupied)
        assertTrue(seen(view))
        // The screen went off with it open, or Home Assistant did: the next view hears when it closes.
        use.onSheet(true)
        screenOn = false
        overlay.update(hub.state)
        screenOn = true
        overlay.update(hub.state)
        later(NotificationOverlay.VIEW_WAIT_MS)
        assertEquals(2, asks.size)
        asks[1].answer(null, ViewProblem.OFFLINE)
        later(ViewInCard.RETRY_MS)
        val next = asks[2].block.use!!
        assertTrue(next.aside)
        assertFalse("under the sheet", seen(text("Heating")))
        next.onSheet(false)
        assertTrue(seen(text("Heating")))
        // One that isn't up any more has nothing to wait for.
        overlay.theme = { dev.glassworks.theme.Themes.pick("glassworks/light") }
        overlay.applyTheme()
        assertFalse(asks[3].block.use!!.aside)
    }

    @Test
    fun theHeaderCanStillBeSwipedAfterScrollingTheViewUnderIt() {
        post()
        asks.single().answer(thermostat(2_000), null)
        later(300)
        val scroll = views(overlay).filterIsInstance<android.widget.ScrollView>().first { it.canScrollVertically(1) }
        scroll.scrollTo(0, 360)
        val header = views(overlay).filterIsInstance<TextView>().first { it.text.startsWith("Home Assistant") }
        val at = android.graphics.Rect().also { header.getDrawingRect(it); overlay.offsetDescendantRectToMyCoords(header, it) }
        fun send(action: Int, dx: Float) {
            val e = MotionEvent.obtain(0, 10, action, at.exactCenterX() + dx, at.exactCenterY(), 0)
            overlay.dispatchTouchEvent(e)
            e.recycle()
        }
        send(MotionEvent.ACTION_DOWN, 0f)
        send(MotionEvent.ACTION_MOVE, 100f)
        send(MotionEvent.ACTION_UP, 100f)
        later(300)
        assertTrue(hub.state.cards.isEmpty())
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
