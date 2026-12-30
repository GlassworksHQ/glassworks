package dev.glassworks.notifications

import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import dev.glassworks.MainActivity
import dev.glassworks.KioskPrefs
import dev.glassworks.PanelExtensions
import dev.glassworks.TimerBoard
import dev.glassworks.TimerOverlay
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.engine.gecko.KeyDevices
import dev.glassworks.glassworks
import dev.glassworks.s1.KioskApp
import dev.glassworks.screen.ScreenPolicy
import dev.glassworks.timers.EdgePillView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The real MainActivity with a screensaver up: a touch on a live badge or a timer is theirs, and any other wakes the dashboard. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    application = KioskApp::class,
    qualifiers = "w960dp-h480dp-land-hdpi",
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
        GeckoShadows.ShadowStorageController::class,
    ],
)
class BadgeOverScreensaverTest {
    /** The shards' layer as MainActivity sees it, with a screensaver that a touch or activity dismisses. */
    private class Saver : PanelExtensions.Layer {
        override var screensaverShowing = true
        private var consuming = false
        override fun consume(action: Int): Boolean {
            if (action == MotionEvent.ACTION_DOWN) consuming = screensaverShowing.also { screensaverShowing = false }
            return consuming
        }
        override fun dismiss() { screensaverShowing = false }
        override fun bindIdle(prefs: KioskPrefs) {}
        override fun pause() {}
        override fun back() = false
        override fun languageChanged() {}
        override fun detach() {}
    }

    private fun touch(h: GeckoPinHarness, x: Float, y: Float) = listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).forEach { action ->
        val e = MotionEvent.obtain(0, 0, action, x, y, 0)
        h.activity.dispatchTouchEvent(e)
        e.recycle()
    }

    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()

    @Test
    fun aCriticalAlertInterruptsIdleAndOnlyItsButtonAnswersIt() =
        GeckoPinHarness(prefs = { it.urlSetting = "http://192.0.2.10:8123/lovelace/0" }).use { h ->
            val saver = Saver()
            MainActivity::class.java.getDeclaredField("extensionLayer").apply { isAccessible = true }.set(h.activity, saver)
            val overlay = h.rootChildren().filterIsInstance<NotificationOverlay>().single()
            val alert = NotificationStore({ 0L }).post(Notification("Water leak", "Kitchen", priority = Priority.CRITICAL), true).entry
            val state = NotificationsHub.State(cards = listOf(alert), list = listOf(alert), doNotDisturb = true)
            overlay.update(state)
            h.idle()
            assertTrue(overlay.interruptsIdle)
            assertTrue(views(overlay).any { it.isShown && (it as? android.widget.TextView)?.text == "Water leak" })
            touch(h, 10f, 10f)
            h.idle()
            assertTrue(overlay.interruptsIdle)
            assertTrue(views(overlay).any { it.isShown && (it as? android.widget.TextView)?.text == "Dismiss" })
        }

    @Test
    fun aTouchOnABadgeKeepsTheScreensaverAndOneElsewhereDismissesIt() = GeckoPinHarness(prefs = { it.urlSetting = "http://192.0.2.10:8123/lovelace/0" }).use { h ->
        val saver = Saver()
        MainActivity::class.java.getDeclaredField("extensionLayer").apply { isAccessible = true }.set(h.activity, saver)
        // What the shards' layer installs: activity resets the idle count, and that dismisses the screensaver.
        ScreenPolicy::class.java.getDeclaredField("onIdle").apply { isAccessible = true }
            .set(h.activity.glassworks.screen, { ms: Long -> if (ms == 0L) saver.dismiss() })
        saver.screensaverShowing = true
        val overlay = h.rootChildren().filterIsInstance<NotificationOverlay>().single()
        val washer = NotificationStore({ 0L }).post(Notification("Washer", "Rinsing", tag = "washer", live = Live()), false).entry
        val hub = NotificationOverlay::class.java.getDeclaredField("hub").apply { isAccessible = true }.get(overlay) as NotificationsHub
        hub.publish(NotificationsHub.State(list = listOf(washer)))
        h.idle()
        val at = IntArray(2)
        val badge = views(overlay).single { it.contentDescription == "Washer" }.also { it.getLocationInWindow(at) }
        assertTrue("laid out", badge.width > 0)

        touch(h, at[0] + badge.width / 2f, at[1] + badge.height / 2f)
        assertTrue("the badge took it", saver.screensaverShowing)
        assertTrue("and expanded", views(overlay).any { (it as? android.widget.TextView)?.text?.toString() == "Rinsing" })
        touch(h, 700f, 500f)
        assertFalse("anywhere else wakes the dashboard", saver.screensaverShowing)
    }

    /** #4119: a dialog is a window of its own, so its touches don't pass through the activity by themselves. */
    @Test
    fun aTouchInADialogDoesWhatOneOnThePageDoes() = GeckoPinHarness(prefs = { it.urlSetting = "http://192.0.2.10:8123/lovelace/0" }).use { h ->
        val saver = Saver()
        MainActivity::class.java.getDeclaredField("extensionLayer").apply { isAccessible = true }.set(h.activity, saver)
        val counted = ArrayList<Long>()
        ScreenPolicy::class.java.getDeclaredField("onIdle").apply { isAccessible = true }
            .set(h.activity.glassworks.screen, { ms: Long -> counted += ms; Unit })
        val gesture = listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP)
        fun inDialog() = gesture.map { action ->
            MotionEvent.obtain(0, 0, action, 700f, 500f, 0).let { e -> h.activity.takesDialogTouch(e).also { e.recycle() } }
        }
        saver.screensaverShowing = true
        assertEquals("the screensaver takes all of it", listOf(true, true, true), inDialog())
        assertFalse(saver.screensaverShowing)
        val asleep = counted.size
        assertTrue("and it's activity", asleep > 0)
        assertEquals("the dialog gets the next", listOf(false, false, false), inDialog())
        val dialog = counted.size - asleep
        touch(h, 700f, 500f)
        assertEquals("as much activity as on the page", counted.size - asleep - dialog, dialog)
    }

    /** #4190: a keyboard's key wakes the dashboard as a touch does, and presses nothing there. */
    @Test
    fun aKeyboardsKeyOverTheScreensaverOnlyDismissesIt() = underTheScreensaver { h, saver, keys ->
        fun key(action: Int) = h.activity.takesDialogKey(keys.keyboard(action, KeyEvent.KEYCODE_ENTER))
        assertEquals("the waking press", listOf(true, true), listOf(key(KeyEvent.ACTION_DOWN), key(KeyEvent.ACTION_UP)))
        assertFalse(saver.screensaverShowing)
        assertEquals("the next one", listOf(false, false), listOf(key(KeyEvent.ACTION_DOWN), key(KeyEvent.ACTION_UP)))
    }

    /** A second key while the waking one is still held: the first one's repeats and its release are swallowed all the same. */
    @Test
    fun eachKeyThatWokeThePanelStaysSwallowedUntilItsOwnRelease() = underTheScreensaver { h, saver, keys ->
        val down = KeyEvent.ACTION_DOWN; val up = KeyEvent.ACTION_UP
        fun key(action: Int, code: Int, repeat: Int = 0) = h.activity.takesDialogKey(keys.keyboard(action, code, repeat))
        assertTrue("the waking press", key(down, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertFalse(saver.screensaverShowing)
        assertFalse("another key, in sight", key(down, KeyEvent.KEYCODE_A))
        assertTrue("the first one's repeat", key(down, KeyEvent.KEYCODE_DPAD_RIGHT, repeat = 1))
        assertFalse("the other's release", key(up, KeyEvent.KEYCODE_A))
        assertTrue("the first one's release", key(up, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertFalse("pressed again it's a key", key(down, KeyEvent.KEYCODE_DPAD_RIGHT))
        // The same key on another device is another key.
        saver.screensaverShowing = true
        assertTrue(key(down, KeyEvent.KEYCODE_ENTER))
        assertFalse("a remote's OK, in sight", h.activity.takesDialogKey(keys.parts(down, KeyEvent.KEYCODE_ENTER)))
        assertTrue("the keyboard's release", key(up, KeyEvent.KEYCODE_ENTER))
    }

    /** #4190: a wall button works on the first press, and nobody pressed the radar's F5 or F6: the photos stay for both. */
    @Test
    fun theShellyXlsRadarF5AndF6AndButtonsPassTheScreensaverAsTheyDid() = underTheScreensaver { h, saver, keys ->
        val down = KeyEvent.ACTION_DOWN
        val passing = mapOf(
            "the XL's side button" to keys.parts(down, KeyEvent.KEYCODE_F1), "its radar sees someone" to keys.parts(down, KeyEvent.KEYCODE_F5),
            "its radar, once they've left" to keys.parts(down, KeyEvent.KEYCODE_F6), "its wall switch" to keys.parts(down, KeyEvent.KEYCODE_F11),
            "the volume" to keys.keyboard(down, KeyEvent.KEYCODE_VOLUME_UP),
            "an injected key" to keys.injected(down, KeyEvent.KEYCODE_A), "a key without a device" to keys.withoutDevice(down, KeyEvent.KEYCODE_A),
        )
        for ((what, key) in passing) {
            assertFalse(what, h.activity.takesDialogKey(key))
            assertTrue("$what: the photos stay", saver.screensaverShowing)
        }
    }

    /** #3985: nobody sees what a remote's OK would press. In sight they work as they did, and don't count as use. */
    @Test
    fun aKeyThatMovesOrPressesOnlyBringsTheDashboardBackFromAnyDevice() = underTheScreensaver { h, saver, keys ->
        val codes = listOf(
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_SPACE,
        )
        for (code in codes) for ((device, key) in listOf<Pair<String, (Int, Int) -> KeyEvent>>("a remote" to keys::parts, "none known" to keys::withoutDevice)) {
            val what = "${KeyEvent.keyCodeToString(code)}, $device"
            fun press() = listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).map { h.activity.takesDialogKey(key(it, code)) }
            saver.screensaverShowing = true
            assertEquals("$what: the waking press", listOf(true, true), press())
            assertFalse("$what: the photos went", saver.screensaverShowing)
            assertEquals("$what: the next one", listOf(false, false), press())
        }
    }

    private fun underTheScreensaver(run: (GeckoPinHarness, Saver, KeyDevices) -> Unit) = GeckoPinHarness(prefs = { it.urlSetting = "http://192.0.2.10:8123/lovelace/0" }).use { h ->
        val saver = Saver()
        MainActivity::class.java.getDeclaredField("extensionLayer").apply { isAccessible = true }.set(h.activity, saver)
        ScreenPolicy::class.java.getDeclaredField("onIdle").apply { isAccessible = true }
            .set(h.activity.glassworks.screen, { ms: Long -> if (ms == 0L) saver.dismiss() })
        saver.screensaverShowing = true
        run(h, saver, KeyDevices(h.activity))
    }

    /** #4119: with the backlight off the panel is dark, and nobody sees what they press. */
    @Test
    fun aTouchThatWakesADarkPanelDoesNothingInADialogEither() = GeckoPinHarness(prefs = { it.urlSetting = "http://192.0.2.10:8123/lovelace/0" }).use { h ->
        val screen = h.activity.glassworks.screen
        fun sleep() {
            ScreenPolicy::class.java.getDeclaredMethod("startBlackout").apply { isAccessible = true }.invoke(screen)
            h.idle()
            assertTrue(screen.blackout)
        }
        fun inDialog(vararg actions: Int) = actions.map { action ->
            MotionEvent.obtain(0, 0, action, 700f, 500f, 0).let { e -> h.activity.takesDialogTouch(e).also { e.recycle() } }
        }
        sleep()
        assertEquals(listOf(true, true, true), inDialog(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP))
        assertFalse("awake", screen.blackout)
        assertEquals(listOf(false, false), inDialog(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP))
        sleep()
        fun key(action: Int) = h.activity.takesDialogKey(KeyEvent(action, KeyEvent.KEYCODE_ENTER))
        assertEquals("a key wakes it and presses nothing", listOf(true, true), listOf(key(KeyEvent.ACTION_DOWN), key(KeyEvent.ACTION_UP)))
        assertFalse(screen.blackout)
        assertFalse(key(KeyEvent.ACTION_DOWN))
        // As on the page.
        sleep()
        touch(h, 700f, 500f)
        assertFalse(screen.blackout)
    }

    /** #5399: the first touch or key on a dimmed panel only brings the light back, as on one that's off. The next is the dashboard's. */
    @Test
    fun theFirstTouchOnADimmedPanelPressesNothing() = GeckoPinHarness(prefs = { it.urlSetting = "http://192.0.2.10:8123/lovelace/0" }).use { h ->
        val screen = h.activity.glassworks.screen
        val reached = ArrayList<Int>()
        val root = h.activity.findViewById<ViewGroup>(android.R.id.content)
        val button = object : View(h.activity) {
            override fun onTouchEvent(e: MotionEvent): Boolean { reached += e.actionMasked; return true }
        }.apply { elevation = 1000f }
        root.addView(button, ViewGroup.LayoutParams(-1, -1))
        h.idle()
        fun dim() {
            ScreenPolicy::class.java.getDeclaredField("dimmed").apply { isAccessible = true }.set(screen, true)
        }
        dim()
        touch(h, 700f, 500f)
        assertFalse(screen.dimmed)
        assertEquals(emptyList<Int>(), reached)
        touch(h, 700f, 500f)
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), reached)
        fun inDialog() = listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).map { action ->
            MotionEvent.obtain(0, 0, action, 700f, 500f, 0).let { e -> h.activity.takesDialogTouch(e).also { e.recycle() } }
        }
        dim()
        assertEquals("in a dialog too", listOf(true, true), inDialog())
        assertEquals(listOf(false, false), inDialog())
        dim()
        assertTrue(h.activity.takesDialogKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)))
        assertFalse(screen.dimmed)
    }

    @Test
    fun aTouchOnARunningTimerKeepsTheScreensaverToo() = GeckoPinHarness(prefs = { it.urlSetting = "http://192.0.2.10:8123/lovelace/0" }).use { h ->
        val saver = Saver()
        MainActivity::class.java.getDeclaredField("extensionLayer").apply { isAccessible = true }.set(h.activity, saver)
        ScreenPolicy::class.java.getDeclaredField("onIdle").apply { isAccessible = true }
            .set(h.activity.glassworks.screen, { ms: Long -> if (ms == 0L) saver.dismiss() })
        val timers = h.rootChildren().filterIsInstance<TimerOverlay>().single()
        try {
            TimerBoard.update(listOf(TimerBoard.Entry("tea", "Tea", 600, 500, true)))
            timers.refresh()
            h.idle()
            saver.screensaverShowing = true
            val at = IntArray(2)
            val pill = views(timers).filterIsInstance<EdgePillView>().single().also { it.getLocationInWindow(at) }
            assertTrue("laid out", pill.width > 0)

            touch(h, at[0] + pill.width / 2f, at[1] + pill.height / 2f)
            assertTrue("the timer took it", saver.screensaverShowing)
            assertTrue("and offers to hide", pill.highlighted)
            touch(h, 700f, 500f)
            assertFalse("anywhere else wakes the dashboard", saver.screensaverShowing)
        } finally { TimerBoard.reset() }
    }

    @Test
    fun aPageOpenedFromABadgeIsActivityAndOneThatComesLaterIsNot() = GeckoPinHarness(prefs = { it.urlSetting = "http://192.0.2.10:8123/lovelace/0" }).use { h ->
        val hub = NotificationsHub()
        val center = NotificationCenter(
            NotificationStore({ 0L }), object : NotificationOutputs {
                override fun render(cards: List<NotificationStore.Entry>, page: NotificationStore.Entry?, list: List<NotificationStore.Entry>) =
                    hub.publish(NotificationsHub.State(cards, page, list))
                override fun wake(overNight: Boolean) {}
                override fun play(sound: Sound, critical: Boolean) {}
            }, {}, { false }, { "http://192.0.2.10:8123" }, { 0L }, { _, _ -> java.util.concurrent.CompletableFuture<Unit>() },
        )
        hub.attach(center)
        // The app's own overlay, on a hub of this test.
        val overlay = h.rootChildren().filterIsInstance<NotificationOverlay>().single()
        NotificationOverlay::class.java.getDeclaredField("hub").apply { isAccessible = true }.set(overlay, hub)
        hub.addListener { overlay.update(it) }
        val saver = Saver()
        MainActivity::class.java.getDeclaredField("extensionLayer").apply { isAccessible = true }.set(h.activity, saver)
        ScreenPolicy::class.java.getDeclaredField("onIdle").apply { isAccessible = true }
            .set(h.activity.glassworks.screen, { ms: Long -> if (ms == 0L) saver.dismiss() })
        fun tap(what: String) {
            h.idle()
            val at = IntArray(2)
            val v = views(overlay).first { it.isShown && (it.contentDescription == what || (it as? android.widget.TextView)?.text?.toString() == what) }
            v.getLocationInWindow(at)
            touch(h, at[0] + v.width / 2f, at[1] + v.height / 2f)
            h.idle()
        }

        center.handle("Rinsing", "Washer", """{"live_update":true,"tag":"w","url":"/lovelace/laundry"}""")
        tap("Washer")
        assertTrue("expanding it is no activity", saver.screensaverShowing)
        center.handle("m", "Door", """{"tag":"door","url":"/lovelace/door"}""")
        h.idle()
        assertTrue("nor is a view Home Assistant sends after it", saver.screensaverShowing)
        center.handle("clear_notification", "", """{"tag":"door"}""")
        tap("Rinsing") // the card is still open
        assertFalse("its page is", saver.screensaverShowing)
    }
}
