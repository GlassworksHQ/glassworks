package dev.glassworks.setup

import dev.glassworks.s1.frame.TestFrames
import android.app.Application
import android.os.Looper
import android.provider.Settings
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import dev.glassworks.ui.LightInPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import dev.glassworks.ui.Mockup
import java.time.Duration
import org.junit.Rule

/** Done: the real end of setup fades out; a preview (`--es setup_step done`) holds it until it is closed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class SetupDoneTest {
    @get:Rule val lightInPlace = LightInPlace()


    private fun overlay(preview: Boolean): SetupOverlay {
        val a = Mockup.activity()
        val s = SetupOverlay(a, TestFrames.s1())
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        s.finish(SetupOverlay.Model(
            step = SetupFlow.SIGNIN, done = emptySet(), wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Example-WiFi"),
            haUrl = null, haSource = "", panelIp = null, signedIn = false, preview = preview,
        )) {}
        return s
    }

    /** The "Preview · Close" buttons on screen (the rail has one too, hidden while Done shows). */
    private fun closeShown(root: android.view.View): List<android.widget.TextView> = buildList {
        fun walk(v: android.view.View) {
            if (v is android.widget.TextView && v.text.toString() == "Preview · Close" && v.isShown) add(v)
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
    }

    private fun after(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))

    @Test
    fun theRealDoneFadesOut() {
        val s = overlay(preview = false)
        after(1)
        assertTrue(Mockup.label(s, "You're all set").isShown)
        assertEquals(0, closeShown(s).size)
        after(3)
        assertFalse(s.isShowing)
    }

    @Test
    fun aPreviewHoldsDoneUntilItIsClosed() {
        val s = overlay(preview = true)
        var closed = 0
        s.onClosePreview = { closed++ }
        after(10)
        assertTrue(s.isShowing)
        assertTrue(Mockup.label(s, "You're all set").isShown)
        val chip = closeShown(s).single() // the way out is on the screen
        chip.performClick()
        assertEquals(1, closed)
    }

    /** Its Continue plays the last plate becoming the dashboard, and closes the preview with it. */
    @Test
    fun aPreviewsContinueOpensTheDashboardAndCloses() {
        val s = overlay(preview = true)
        var closed = 0
        s.onClosePreview = { closed++; s.hide() }
        after(2)
        SetupEyes.button(s, "Continue").performClick()
        after(3)
        assertEquals(1, closed)
        assertFalse(s.isShowing)
    }

    /** The app starts again first where setup changed something only a start applies: once the last plate lies there. */
    @Test
    fun aRestartItNeedsComesOnceInsteadOfTheDashboard() {
        val a = Mockup.activity()
        val s = SetupOverlay(a, TestFrames.s1())
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        var restarts = 0
        s.finish(SetupOverlay.Model(
            step = SetupFlow.SIGNIN, done = emptySet(), wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Example-WiFi"),
            haUrl = null, haSource = "", panelIp = null, signedIn = false,
        ), restart = { restarts++ }) {}
        assertEquals("not before the plate has landed", 0, restarts)
        after(5)
        assertEquals(1, restarts)
        assertTrue("the picture stays until the process goes", s.isShowing)
    }

    /** With animations off there's no landing to wait for, unless TalkBack is still reading the last words. */
    @Test
    fun aRestartComesSoonerWithAnimationsOff() {
        fun restartsAfter(scale: Float, talkBack: Boolean): List<Int> {
            val a = Mockup.activity()
            Settings.Global.putFloat(a.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, scale)
            shadowOf(a.getSystemService(AccessibilityManager::class.java)).apply { setEnabled(talkBack); setTouchExplorationEnabled(talkBack) }
            val s = SetupOverlay(a, TestFrames.s1())
            a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
            var restarts = 0
            s.finish(SetupOverlay.Model(
                step = SetupFlow.SIGNIN, done = emptySet(), wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Example-WiFi"),
                haUrl = null, haSource = "", panelIp = null, signedIn = false,
            ), restart = { restarts++ }) {}
            return listOf(500L, 400L, 900L, 400L).map { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(it)); restarts }
                .also { assertTrue("the words are there", Mockup.label(s, "You're all set").isShown) }
        }
        // Looked at after 0.5, 0.9, 1.8 and 2.2 seconds.
        assertEquals("animations off", listOf(0, 1, 1, 1), restartsAfter(0f, talkBack = false))
        assertEquals("animations off, TalkBack on", listOf(0, 0, 0, 1), restartsAfter(0f, talkBack = true))
        assertEquals("animations on", listOf(0, 0, 0, 1), restartsAfter(1f, talkBack = false))
    }

    /** Done waits for the dashboard behind it, and gives way where that has something of its own to say. */
    @Test
    fun doneWaitsForTheDashboard() {
        val a = Mockup.activity()
        val s = SetupOverlay(a, TestFrames.s1())
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        var state = SetupOverlay.PageState.LOADING
        s.page = { state }
        val m = SetupOverlay.Model(
            step = SetupFlow.SIGNIN, done = emptySet(), wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Example-WiFi"),
            haUrl = null, haSource = "", panelIp = null, signedIn = false,
        )
        s.finish(m) {}
        after(10)
        assertTrue("still loading", s.isShowing)
        state = SetupOverlay.PageState.READY
        after(3)
        assertFalse(s.isShowing)
        state = SetupOverlay.PageState.STUCK
        s.finish(m) {}
        after(4)
        assertFalse("no network: the screen behind says so", s.isShowing)
        state = SetupOverlay.PageState.LOADING
        s.finish(m) {}
        after(40)
        assertFalse("not forever", s.isShowing)
    }

    /** The relays (#3524) stay away while the panel is being set up, not when a set-up panel only lost its Wi-Fi. */
    @Test
    fun aLostWifiOnASetUpPanelIsNotSettingUp() {
        val a = Mockup.activity()
        val s = SetupOverlay(a, TestFrames.s1())
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        fun at(step: String, vararg done: String): Boolean {
            s.render(SetupOverlay.Model(
                step = step, done = done.toSet(), wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.NOT_CONNECTED),
                haUrl = "http://homeassistant.local:8123", haSource = "mdns", panelIp = null, signedIn = true,
            ))
            return s.settingUp
        }
        assertFalse("not on screen", s.settingUp)
        assertTrue("a new panel", at(SetupFlow.WIFI))
        assertFalse("set up, lost its Wi-Fi", at(SetupFlow.WIFI, SetupFlow.HA, SetupFlow.SIGNIN))
        assertTrue("a later step", at(SetupFlow.SIGNIN, SetupFlow.WIFI, SetupFlow.HA))
    }

    /** Wi-Fi goes while the last plate becomes the dashboard: setup is back, with all its words and buttons. */
    @Test
    fun setupThatComesBackWhileItUnfoldsHasItsWords() {
        // Frames 16 ms apart: by itself a test's animation runs to its end at once.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        fun frames(ms: Long) = repeat((ms / 50).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)) }
        for (touch in listOf(true, false)) for (ms in listOf(100L, 250L, 500L, 800L, 1_000L).map { SetupOverlay.DONE_MS + it }) {
            val a = Mockup.activity()
            val s = SetupOverlay(a, if (touch) TestFrames.s1() else TestFrames.mirror(a))
            a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
            val m = SetupOverlay.Model(
                step = SetupFlow.SIGNIN, done = setOf(SetupFlow.WIFI), wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Example-WiFi"),
                haUrl = null, haSource = "", panelIp = "192.0.2.10", signedIn = false,
            )
            s.render(m)
            Mockup.idle()
            s.finish(m) {}
            frames(ms)
            assertTrue("$ms ms: still there", s.isShowing)
            assertTrue("$ms ms: its words are on their way out", SetupEyes.up(Mockup.label(s, "You're all set")).fold(1f) { k, v -> k * v.alpha } < 1f)
            s.render(m.copy(step = SetupFlow.WIFI, done = emptySet(), wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.NOT_CONNECTED)))
            frames(3_000)
            assertTrue("$ms ms: up", s.isShowing)
            val words = SetupEyes.shown(s).filter { it.text.isNotBlank() }.toList()
            assertTrue("$ms ms: words", words.isNotEmpty())
            for (t in words) assertEquals("$ms ms, touch $touch: '${t.text}' in ${SetupEyes.up(t).map { "${it.javaClass.simpleName} ${it.alpha}" }.toList()}", 1f, SetupEyes.up(t).fold(1f) { k, v -> k * v.alpha }, 0f)
            frames(5_000)
            assertTrue("$ms ms: the end that was called off doesn't come", s.isShowing)
        }
    }

    /** An activity that Android has thrown away starts nothing any more, least of all the app. */
    @Test
    fun aScreenThatIsGoneStartsNothing() {
        val a = Mockup.activity()
        val s = SetupOverlay(a, TestFrames.s1())
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        s.page = { SetupOverlay.PageState.READY }
        val m = SetupOverlay.Model(
            step = SetupFlow.SIGNIN, done = emptySet(), wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Example-WiFi"),
            haUrl = null, haSource = "", panelIp = null, signedIn = false,
        )
        var restarted = 0
        s.render(m)
        s.finish(m, restart = { restarted++ }) {}
        (s.parent as ViewGroup).removeView(s)
        after(60)
        assertEquals(0, restarted)
        assertTrue("nor does it end", s.isShowing)
    }

    /** The screen lives as long as the app: what it drew for setup doesn't. */
    @Test
    fun setupsPicturesGoWithIt() {
        var s: SetupOverlay? = null
        SetupScenes(1440, 720, { TestFrames.s1() }) { _, o -> s = o }.all()
        fun field(on: Any, name: String) = on.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(on)
        assertTrue("it has drawn a code", field(s!!, "code") != null)
        s!!.hideNow()
        for (name in listOf("code", "phone", "held")) assertEquals(name, null, field(s!!, name))
        for (name in listOf("held", "shaft", "before", "real")) assertEquals(name, null, field(SetupEyes.stage(s!!), name))
    }
}
