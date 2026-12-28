/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.i18n.Language
import dev.glassworks.shard.OverlayOptions
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShardOverlaysTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val layer = FrameLayout(app)
    private var quiet = false
    private var wakes = 0
    private val manager = ShardOverlays().apply { attach(layer, { quiet }, { wakes++ }) }
    private val host = manager.Host("hello", "Hello") { it() }
    private val loop get() = shadowOf(Looper.getMainLooper())
    private val urgent = OverlayOptions(urgent = true, wakeScreen = true)

    @After fun stop() {
        manager.detach(layer)
        loop.idle()
        Language.reset()
    }

    @Test fun aCardIsWhereItShowsAndNowhereElse() {
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val window = FrameLayout(activity)
        activity.setContentView(window)
        val cards = ShardOverlays().apply { attach(window, { quiet }, {}) }
        loop.idle()
        val at = IntArray(2).also(window::getLocationInWindow)
        val middle = at[0] + window.width / 2f to at[1] + window.height / 2f
        assertFalse(cards.cardAt(middle.first, middle.second))
        val card = cards.Host("hello", "Hello") { it() }.showText("Title", "Message", OverlayOptions(5_000))
        loop.idle()
        assertTrue(cards.cardAt(middle.first, middle.second))
        assertFalse("the dashboard beside it", cards.cardAt(at[0] + 2f, at[1] + 2f))
        card.dismiss()
        assertFalse(cards.cardAt(middle.first, middle.second))
    }

    @Test fun quietHoldsOrdinaryOverlaysWithoutWakingAndUrgentOnesStillShow() {
        quiet = true
        val other = manager.Host("call", "Call") { it() }
        val greeting = host.showText("Title", "Message", OverlayOptions(5_000, wakeScreen = true))
        assertFalse(greeting.isShowing)
        assertEquals(0, wakes)
        val call = other.show(FrameLayout(app), urgent)
        assertTrue(call.isShowing)
        assertEquals(1, wakes)
        quiet = false
        loop.idleFor(1, TimeUnit.SECONDS)
        assertTrue(greeting.isShowing)
        assertEquals(2, wakes)
        quiet = true
        loop.idleFor(4, TimeUnit.SECONDS)
        quiet = false
        loop.idleFor(1, TimeUnit.SECONDS)
        assertFalse(greeting.isShowing)
        assertTrue(call.isShowing)
        assertEquals(1, layer.childCount)
    }

    @Test fun eachShardHasItsOwnRollingLimitIncludingUrgentRequests() {
        repeat(6) { assertTrue(host.show(View(app), if (it % 2 == 0) urgent else OverlayOptions(500)).isShowing) }
        assertEquals(1, layer.childCount)
        var refused = 0
        assertFalse(host.show(View(app), OverlayOptions(urgent = true) { refused++ }).isShowing)
        loop.idle()
        assertEquals(1, refused)
        assertTrue(manager.Host("call", "Call") { it() }.show(View(app), urgent).isShowing)
        loop.idleFor(60, TimeUnit.SECONDS)
        assertTrue(host.show(View(app), urgent).isShowing)
    }

    @Test fun ordinaryOverlaysHaveABoundedDeadlineEvenAcrossUpdates() {
        assertThrows(IllegalArgumentException::class.java) { OverlayOptions() }
        assertThrows(IllegalArgumentException::class.java) { OverlayOptions(0) }
        val first = FrameLayout(app)
        val overlay = host.show(first, OverlayOptions(Long.MAX_VALUE))
        loop.idleFor(299, TimeUnit.SECONDS)
        assertTrue(overlay.isShowing)
        overlay.update(View(app), urgent)
        assertNull(first.parent)
        loop.idleFor(1, TimeUnit.SECONDS)
        assertFalse(overlay.isShowing)
    }

    @Test fun thePanelOwnsTheNameAndCloseEvenForCustomContent() {
        Language.setProfile("de")
        var closed = 0
        val first = host.show(View(app), OverlayOptions(1_000) { closed++ })
        val second = host.show(FrameLayout(app), OverlayOptions(urgent = true) { closed++ })
        first.dismiss()
        assertFalse(first.isShowing)
        val labels = texts(layer)
        assertTrue(labels.any { it.text.toString() == "Hello" })
        labels.single { it.text.toString() == "Schließen" }.performClick()
        second.dismiss()
        loop.idle()
        assertEquals(2, closed)
        assertEquals(0, layer.childCount)
        host.stop()
        assertFalse(host.show(View(app), urgent).isShowing)
    }

    @Test fun customButtonAndBackEachDismissAnUrgentCardExactlyOnce() {
        Language.setProfile("en")
        var closed = 0
        val options = OverlayOptions(urgent = true, ownDismiss = true) { closed++ }
        val decline = TextView(app).apply { text = "Decline" }
        val call = host.show(decline, options)
        decline.setOnClickListener { call.dismiss() }
        assertEquals(listOf("Hello", "Decline"), visibleLabels())
        decline.performClick()
        assertFalse(manager.back())
        loop.idle()
        assertEquals(1, closed)
        val next = host.show(View(app), options)
        assertTrue(manager.back())
        next.dismiss()
        loop.idle()
        assertEquals(2, closed)
    }

    @Test fun textAlwaysHasCloseAndAnUpdatedCustomActionKeepsTheOriginalCap() {
        Language.setProfile("en")
        val own = OverlayOptions(Long.MAX_VALUE, ownDismiss = true)
        val overlay = host.showText("Title", "Body", own)
        assertTrue("Close" in visibleLabels())
        overlay.update(View(app), own)
        assertFalse("Close" in visibleLabels())
        loop.idleFor(299, TimeUnit.SECONDS)
        overlay.update(View(app), urgent)
        assertTrue("Close" in visibleLabels())
        overlay.update(View(app), own)
        loop.idleFor(1, TimeUnit.SECONDS)
        assertFalse(overlay.isShowing)
    }

    @Test fun backOnlyDismissesTheTopVisibleCardEvenWhenQuietReordersThem() {
        quiet = true
        val waiting = host.show(View(app), OverlayOptions(5_000, ownDismiss = true))
        assertFalse(manager.back())
        val call = manager.Host("call", "Call") { it() }.show(View(app), urgent)
        quiet = false
        loop.idleFor(1, TimeUnit.SECONDS)
        assertTrue(waiting.isShowing)
        assertTrue(manager.back())
        assertFalse(waiting.isShowing)
        assertTrue(call.isShowing)
        assertTrue(manager.back())
        assertFalse(manager.back())
    }

    private fun visibleLabels() = texts(layer).filter { it.visibility == View.VISIBLE }.map { it.text.toString() }

    private fun texts(v: View): List<TextView> = when (v) {
        is TextView -> listOf(v)
        is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    /** The activity's layers (MainActivity): the shard layer at 8 dp, the settings menu over it at 24 dp. */
    private inner class Screen {
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        private val dp = activity.resources.displayMetrics.density
        val shards = FrameLayout(activity).apply { elevation = 8f * dp }
        var menuTouches = 0
        val menu = View(activity).apply {
            elevation = 24f * dp
            isClickable = true
            setOnTouchListener { _, _ -> menuTouches++; true }
        }
        val root = FrameLayout(activity).apply {
            addView(shards, FrameLayout.LayoutParams(-1, -1))
            addView(menu, FrameLayout.LayoutParams(-1, -1))
        }
        val overlays = ShardOverlays().apply {
            // What MainActivity does: the menu closes for an urgent card.
            attach(shards, { false }, {}, { menu.visibility = View.GONE })
        }

        init {
            activity.setContentView(root)
            layout()
        }

        fun layout() {
            root.measure(View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 1440, 720)
        }

        /** A tap at the middle of [v], as the screen would deliver it: to the root, which picks the topmost child. */
        fun tap(v: View) {
            layout()
            val at = IntArray(2).also(v::getLocationInWindow)
            val rootAt = IntArray(2).also(root::getLocationInWindow)
            val x = (at[0] - rootAt[0] + v.width / 2).toFloat()
            val y = (at[1] - rootAt[1] + v.height / 2).toFloat()
            val t = android.os.SystemClock.uptimeMillis()
            for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                val e = android.view.MotionEvent.obtain(t, t, action, x, y, 0)
                root.dispatchTouchEvent(e)
                e.recycle()
            }
            // A view's click runs posted after the touch's up.
            loop.idle()
        }
    }

    @Test fun anUrgentCardClosesTheSettingsMenuAndTakesTheTap() {
        val screen = Screen()
        val call = screen.overlays.Host("intercom", "Intercom") { it() }
        var answered = 0
        val answer = TextView(screen.activity).apply { text = "Answer"; setOnClickListener { answered++ } }
        val card = call.show(FrameLayout(screen.activity).apply { addView(answer, 400, 120) }, urgent)
        loop.idle()
        assertTrue(card.isShowing)
        assertEquals("the menu closed for it", View.GONE, screen.menu.visibility)
        screen.tap(answer)
        assertEquals(1, answered)
        assertEquals(0, screen.menuTouches)

        // The person opens the menu again mid-call: an update to the call's card leaves it open.
        screen.menu.visibility = View.VISIBLE
        card.update(FrameLayout(screen.activity), urgent)
        assertEquals(View.VISIBLE, screen.menu.visibility)
        screen.overlays.detach(screen.shards)
    }

    @Test fun anOrdinaryCardWaitsUnderTheSettingsMenu() {
        val screen = Screen()
        val pairing = screen.overlays.Host("intercom", "Intercom") { it() }
        var confirmed = 0
        val confirm = TextView(screen.activity).apply { text = "Confirm"; setOnClickListener { confirmed++ } }
        val card = pairing.show(FrameLayout(screen.activity).apply { addView(confirm, 400, 120) }, OverlayOptions(5_000))
        loop.idle()
        assertTrue(card.isShowing)
        assertEquals(View.VISIBLE, screen.menu.visibility)
        screen.tap(confirm)
        assertEquals("the menu is on top and takes the tap", 0, confirmed)
        assertTrue(screen.menuTouches > 0)
        screen.overlays.detach(screen.shards)
    }

    @Test fun aShowingCardUpdatesLiveWhenHomeAssistantColorsArrive() {
        val prefs = dev.glassworks.KioskPrefs(app)
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        val overlay = host.showText("Guest Wi-Fi", "Scan to join", OverlayOptions(5_000))
        assertTrue(overlay.isShowing)
        val title = texts(layer).single { it.text.toString() == "Guest Wi-Fi" }
        assertEquals("starts neutral dark before HA sends colors", dev.glassworks.theme.Themes.INK_LIGHT, title.currentTextColor)
        prefs.haColors = dev.glassworks.theme.Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), 0xfffafafa.toInt())
        loop.idle()
        assertEquals("switches live to light HA ink", dev.glassworks.theme.Themes.INK_DARK, title.currentTextColor)
        prefs.haColors = dev.glassworks.theme.Themes.Palette(0xfff5ae5c.toInt(), 0xfff5ae5c.toInt(), 0xff08161e.toInt())
        loop.idle()
        assertEquals("switches live back to dark HA ink", dev.glassworks.theme.Themes.INK_LIGHT, title.currentTextColor)
        overlay.dismiss()
    }

    @Test fun aCardWithTheShardsOwnViewKeepsItsColorsUntilItGetsANewOne() {
        val prefs = dev.glassworks.KioskPrefs(app)
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        val theme = PanelShardTheme(app)
        val overlay = host.show(theme.body(app, "Point the panel at a code"), OverlayOptions(5_000))
        val close = texts(layer).single { it.text.toString() == "Close" }
        val before = close.currentTextColor
        prefs.haColors = dev.glassworks.theme.Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), 0xfffafafa.toInt())
        loop.idle()
        assertEquals("its card stays with its words", before, close.currentTextColor)
        overlay.update(theme.body(app, "Got it"), OverlayOptions(5_000))
        assertEquals("a new view brings the new colors", dev.glassworks.ui.OverlayLook(prefs.overlayPick.palette).colors.tx, close.currentTextColor)
        assertTrue(before != close.currentTextColor)
        overlay.dismiss()
    }
}
