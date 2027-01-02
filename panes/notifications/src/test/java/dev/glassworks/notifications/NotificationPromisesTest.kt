/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.notifications

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import dev.glassworks.engine.ViewBlock
import dev.glassworks.engine.ViewProblem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.time.Duration
import java.util.concurrent.CompletableFuture

/**
 * Documented promises in `docs/notifications.md` around picture previews, card-view picture taps,
 * and live activities with `"size": "card"`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-mdpi")
class NotificationPromisesTest {
    private var t = 0L
    private var activities = 0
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

    private val png = ByteArrayOutputStream().also {
        Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()

    private class Ask(val block: ViewBlock, val answer: (View?, ViewProblem?) -> Unit)
    private val asks = ArrayList<Ask>()

    private val root = FrameLayout(Robolectric.buildActivity(Activity::class.java).setup().get()).also {
        (it.context as Activity).setContentView(it)
    }

    private val overlay = NotificationOverlay(
        root.context,
        hub,
        images = NotificationImages { ImageFetch.Ok(png, "image/png") },
        now = { t },
    ).also {
        root.addView(it, FrameLayout.LayoutParams(-1, -1))
        it.dispatchWindowVisibilityChanged(View.VISIBLE)
        it.screenOn = { true }
        it.onActivity = { activities++ }
        it.openBlock = { block, done ->
            Ask(block, done).let { a -> asks += a; AutoCloseable {} }
        }
        hub.addListener(it::update)
    }

    private fun views(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
    }

    private fun layout() {
        root.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 960, 480)
    }

    private fun settle(ms: Long = 10) {
        t += ms
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        layout()
    }

    private fun until(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!ok()) {
            assertTrue(what, System.currentTimeMillis() < end)
            Thread.sleep(5)
            settle()
        }
    }

    private fun pictureView() = views(overlay).firstOrNull { it.isShown && it.javaClass.simpleName == "Rounded" }
    private fun previewImage() = views(overlay).filterIsInstance<ImageView>().firstOrNull { it.isShown }

    @Test
    fun tappingAPictureEnlargesItAndBackTapOrCriticalAlertClosesIt() {
        center.handle("Someone is at the porch", "Porch", """{"image":"/api/camera_proxy/camera.porch","priority":"high"}""")
        settle()
        until("card picture loads") { pictureView() != null }
        val thumb = pictureView()!!
        assertEquals(notificationText("notifications.openPicture"), thumb.contentDescription)

        thumb.performClick()
        settle()
        assertEquals(1, activities)
        assertTrue(overlay.coversScreen)
        assertTrue(overlay.hidesBehind)
        val enlarged = previewImage()
        assertNotNull("enlarged preview image is shown", enlarged)
        assertEquals("Porch", enlarged!!.contentDescription)
        assertNull("card column is hidden behind the preview", pictureView())

        assertTrue("Back closes the enlarged picture", overlay.back())
        settle()
        assertNull(previewImage())
        assertFalse(overlay.coversScreen)
        assertNotNull("card is visible again", pictureView())

        // Tapping the enlarged image itself closes it too.
        pictureView()!!.performClick()
        settle()
        previewImage()!!.performClick()
        settle()
        assertNull(previewImage())
        assertFalse(overlay.coversScreen)

        // A critical alert closes an open picture preview automatically.
        pictureView()!!.performClick()
        settle()
        assertNotNull(previewImage())
        center.handle("Water under the sink", "Leak", """{"priority":"critical"}""")
        settle()
        assertNull("critical alert closed the picture preview", previewImage())
        assertTrue(overlay.coversScreen)
    }

    @Test
    fun tappingAPictureOnACardViewOpensTheDashboardViewAsHalf() {
        center.handle(
            "Living room is cold",
            "Heating",
            """{"url":"/panel-cards/heating","size":"card","image":"/api/camera_proxy/camera.living"}""",
        )
        settle()
        asks.single().answer(View(overlay.context), null)
        settle()
        until("card picture loads") { pictureView() != null }
        val thumb = pictureView()!!
        assertEquals(NotificationOverlay.OPEN_THE_VIEW, thumb.contentDescription)

        thumb.performClick()
        settle()
        val page = hub.state.page
        assertNotNull("dashboard view opened", page)
        assertEquals("http://homeassistant.local:8123/panel-cards/heating", page!!.notification.url)
        assertEquals(ViewSize.HALF, page.notification.size)
        assertNull("did not open the plain picture preview", previewImage())
    }

    @Test
    fun tappingAnExpandedLiveActivityWithCardSizeOpensItsViewInANotification() {
        center.handle(
            "Cottons 40°",
            "Washer",
            """{"live_update":true,"tag":"washer","url":"/panel-cards/washer","size":"card","progress":50,"progress_max":100}""",
        )
        settle()
        val badge = views(overlay).first { it.isShown && it.contentDescription?.toString()?.startsWith("Washer") == true }
        badge.performClick()
        settle()
        val expanded = views(overlay).first { it.isShown && it.javaClass.simpleName == "ExpandedCard" }
        assertTrue(views(expanded).filterIsInstance<TextView>().any { it.text.toString() == "Cottons 40°" })

        expanded.performClick()
        settle()
        assertNull("expanded live card collapsed", views(overlay).firstOrNull { it.isShown && it.javaClass.simpleName == "ExpandedCard" })
        assertNull("opens in a notification card, not as a full-screen page", hub.state.page)
        assertEquals(1, hub.state.cards.size)
        assertEquals(ViewSize.CARD, hub.state.cards.single().notification.size)
        val ask = asks.single()
        assertEquals("panel-cards", ask.block.dashboard)
        assertEquals("washer", ask.block.view)
        val dashboardCard = TextView(overlay.context).apply { text = "Washer controls" }
        ask.answer(dashboardCard, null)
        settle()
        assertTrue(dashboardCard.isShown)
    }
}
