/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.s1

import android.app.Activity
import android.app.Application
import android.graphics.RectF
import android.os.Bundle
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.KioskPrefs
import dev.glassworks.TimerBoard
import dev.glassworks.TimerOverlay
import dev.glassworks.VoiceOverlay
import dev.glassworks.assist.VoiceUi
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.glassworksRuntime
import dev.glassworks.i18n.Language
import dev.glassworks.notifications.Notification
import dev.glassworks.notifications.NotificationCenter
import dev.glassworks.notifications.NotificationOutputs
import dev.glassworks.notifications.NotificationOverlay
import dev.glassworks.notifications.NotificationStore
import dev.glassworks.notifications.NotificationsHub
import dev.glassworks.notifications.Priority
import dev.glassworks.notifications.Sound
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.PanelEvent
import dev.glassworks.pane.PanelTimer
import dev.glassworks.setup.LoadingOverlay
import dev.glassworks.timers.EdgePillView
import dev.glassworks.timers.TimerDoneView
import dev.glassworks.timers.TimersPane
import dev.glassworks.ui.OverlayStage
import dev.glassworks.voice.VoiceEvent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration
import java.util.concurrent.CompletableFuture

/**
 * The layers over the dashboard are made when they first have something to show. Here that's the very first thing after a
 * start of the real MainActivity: a finished timer, the assistant or a critical alert is there by the next frame, takes its tap, and is in the order TalkBack and focus always had.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29, 34],
    application = KioskApp::class,
    qualifiers = "w960dp-h480dp-land-hdpi",
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
        GeckoShadows.ShadowStorageController::class,
    ],
)
class FirstAfterStartTest {
    @After fun tearDown() {
        TimerBoard.reset()
        ShadowChoreographer.setPaused(false)
    }

    private fun started(test: (GeckoPinHarness) -> Unit) {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        TimerBoard.reset()
        GeckoPinHarness(prefs = { it.urlSetting = "http://192.0.2.10:8123/lovelace/0" }).use { h ->
            h.onScreen()
            test(h)
        }
    }

    /** Robolectric's window is GONE from its first frame on; a resumed activity's on the panel is VISIBLE. */
    private fun GeckoPinHarness.onScreen() {
        frames(2)
        activity.window.decorView.dispatchWindowVisibilityChanged(View.VISIBLE)
    }

    private inline fun <reified T : View> GeckoPinHarness.layer() = rootChildren().filterIsInstance<T>().single()

    private val GeckoPinHarness.parts get() = app.glassworksRuntime.app as S1Panes

    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()

    private fun View.says(text: String) = views(this).any { it is TextView && it.isShown && it.text.toString() == text }

    private fun View.children() = (this as ViewGroup).let { g -> (0 until g.childCount).map { g.getChildAt(it).javaClass.simpleName } }

    /** What focus moves through, in order, by its words. */
    private fun View.focusOrder() = getFocusables(View.FOCUS_FORWARD).filter { it is TextView && it.isShown }.map { (it as TextView).text.toString() }

    /** One frame at a time: a jump would run what's due in it all at its end. */
    private fun GeckoPinHarness.frames(n: Int) = repeat(n) { advance(16) }

    private fun GeckoPinHarness.tap(x: Float, y: Float) = listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).forEach { action ->
        val e = MotionEvent.obtain(0, 0, action, x, y, 0)
        activity.dispatchTouchEvent(e)
        e.recycle()
        frames(1)
    }

    /** Nothing eases in: whatever isn't shown by the end of the call wasn't shown at once. */
    private fun GeckoPinHarness.still() = Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)

    private fun GeckoPinHarness.timersPane(played: MutableList<String>): TimersPane {
        val runtime = app.glassworksRuntime
        val identity = DeviceIdentity("panel", "Panel", "", "test", "test", "Example", "Panel", 0)
        val context = PaneContext(app, PanePrefs(app)::paneFile, identity, runtime.build, {}, {}, {}, { _, _ -> })
        return TimersPane(context, runtime.screen, { _, _ -> CompletableFuture<Unit>() }, { played += "chime"; 0 }, { played += "silence" })
    }

    private fun GeckoPinHarness.publish(vararg entries: NotificationStore.Entry) =
        parts.notifications.publish(NotificationsHub.State(cards = entries.toList(), list = entries.toList()))

    private fun leak() = NotificationStore({ 0L }).post(Notification("Water leak", "Under the sink", priority = Priority.CRITICAL), true).entry

    @Test fun aStartWithNothingToShowMakesNoneOfIt() = started { h ->
        h.app.glassworksRuntime.screen.onStateChanged?.invoke()
        h.publish()
        h.advance(5_000)
        for (layer in listOf(h.layer<TimerOverlay>(), h.layer<NotificationOverlay>(), h.layer<VoiceOverlay>())) {
            assertEquals("${layer.javaClass.simpleName} is empty", 0, layer.childCount)
        }
        assertTrue("no offline buttons", views(h.loading).none { it.hasOnClickListeners() })
    }

    @Test fun aTimerThatEndsFirstRingsBeforeItsScreenIsMadeAndShowsAtOnce() = started { h ->
        h.still()
        val played = mutableListOf<String>()
        val pane = h.timersPane(played)
        pane.start()
        try {
            val layer = h.layer<TimerOverlay>()
            pane.onEvent(PanelEvent.TimerFinished("Tea", "t1"))
            assertEquals("the chime waits for no view", listOf("chime"), played)
            assertEquals(0, layer.childCount)
            h.frames(1)
            assertTrue("the done screen is up", layer.interruptsIdle)
            assertTrue(layer.says(TimerDoneView.STOP_LABEL))
            assertTrue("TalkBack hears it", views(layer).any { it.accessibilityLiveRegion == View.ACCESSIBILITY_LIVE_REGION_POLITE && it.contentDescription?.contains("Tea") == true })
            assertEquals(listOf("Guide", "Dock", "HideChip", "Peek", "TimerDoneView"), layer.children())
            assertEquals(listOf(TimerDoneView.STOP_LABEL), layer.focusOrder())
            h.frames(5)
            h.tap(700f, 300f)
            assertTrue("a tap ends it", TimerBoard.done.isEmpty())
            assertEquals("and its sound", "silence", played.last())
        } finally { pane.stop() }
    }

    /** The done screen as a person sees it: there, all the way in, and with the timer's name on it. */
    private fun assertDone(layer: TimerOverlay, name: String) {
        val done = views(layer).single { it is TimerDoneView }
        assertTrue("the done screen is there", done.isShown && done.width == layer.width && done.width > 0)
        assertEquals("and not see-through", 1f, (done as TimerDoneView).stage.content.alpha, 0f)
        assertTrue("it names the timer", views(done).any { it is TextView && it.isShown && it.text.contains(name) })
        assertTrue(layer.says(TimerDoneView.STOP_LABEL))
        assertTrue(layer.interruptsIdle)
    }

    private fun pills(layer: View) = views(layer).filter { it is EdgePillView && it.isShown && it.width > 0 }.map { it as EdgePillView }

    /** Android makes the activity again (a new language, a font size) while the service and its timers go on. */
    private fun GeckoPinHarness.recreated(meanwhile: () -> Unit = {}): TimerOverlay {
        frames(5) // what's under way is drawn
        val old = layer<TimerOverlay>()
        // The service hears of a timer after the old activity is gone and before the new one is there, and what it then
        // tells the screen reaches nobody.
        val app = activity.application
        val gone = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityDestroyed(a: Activity) { meanwhile(); idle() }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
        }
        app.registerActivityLifecycleCallbacks(gone)
        ShadowChoreographer.setPaused(false) // Robolectric makes no window for the new one without frames
        try { controller.recreate() } finally {
            app.unregisterActivityLifecycleCallbacks(gone)
            ShadowChoreographer.setPaused(true)
        }
        onScreen()
        frames(5)
        return layer<TimerOverlay>().also { assertTrue("another activity's layer", it !== old) }
    }

    @Test fun aTimerThatEndedBeforeTheFirstActivityIsOnItsFirstScreen() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        TimerBoard.reset()
        TimerBoard.finished("Tea")
        GeckoPinHarness(prefs = { it.urlSetting = "http://192.0.2.10:8123/lovelace/0" }).use { h ->
            h.onScreen()
            h.frames(60) // it fades in
            assertDone(h.layer(), "Tea")
        }
    }

    @Test fun aRunningTimerIsTheFirstThing() = started { h ->
        h.still()
        val pane = h.timersPane(mutableListOf())
        val layer = h.layer<TimerOverlay>()
        assertEquals(0, layer.childCount)
        pane.onEvent(PanelEvent.TimersChanged(listOf(PanelTimer("tea", "Tea", 60, 60, true))))
        h.frames(5)
        assertEquals(listOf("Tea"), pills(layer).map { it.timer?.name })
        assertFalse(layer.interruptsIdle)
    }

    @Test fun aRunningTimerIsThereAgainWhenTheActivityIsMadeAgain() = started { h ->
        h.still()
        val pane = h.timersPane(mutableListOf())
        pane.onEvent(PanelEvent.TimersChanged(listOf(PanelTimer("tea", "Tea", 60, 60, true))))
        h.frames(5)
        val layer = h.recreated()
        val pill = pills(layer).single()
        assertEquals("Tea", pill.timer?.name)
        assertTrue("the cards keep clear of it", h.layer<NotificationOverlay>().keepClear?.isEmpty == false)
        // It ticks by itself: the end is seen within a second, with nobody telling the screen.
        TimerBoard.finished("Tea")
        TimerBoard.update(emptyList())
        repeat(3) { h.advance(484); h.frames(1) }
        assertDone(layer, "Tea")
    }

    @Test fun aTimerThatEndsBetweenTwoActivitiesRingsAndIsOnTheNewOne() = started { h ->
        h.still()
        val played = mutableListOf<String>()
        val pane = h.timersPane(played)
        pane.start()
        try {
            pane.onEvent(PanelEvent.TimersChanged(listOf(PanelTimer("tea", "Tea", 60, 1, true))))
            h.frames(5)
            val layer = h.recreated {
                pane.onEvent(PanelEvent.TimerFinished("Tea", "tea"))
                pane.onEvent(PanelEvent.TimersChanged(emptyList()))
            }
            assertEquals(listOf("chime"), played)
            assertDone(layer, "Tea")
            h.tap(700f, 300f)
            assertTrue("a tap ends it", TimerBoard.done.isEmpty())
            assertEquals("and its sound", "silence", played.last())
        } finally { pane.stop() }
    }

    /** A run on screen isn't carried over to a new activity: its next step shows it there. */
    @Test fun aVoiceRunGoesOnInANewActivityWithItsNextStep() = started { h ->
        h.still()
        h.parts.voiceUi = VoiceUi("idle")
        h.parts.onVoiceEvent(h.app.glassworksRuntime, VoiceEvent.WakeDetected)
        assertEquals(View.VISIBLE, h.layer<VoiceOverlay>().visibility)
        h.recreated()
        val layer = h.layer<VoiceOverlay>()
        assertEquals(View.GONE, layer.visibility)
        h.parts.onVoiceEvent(h.app.glassworksRuntime, VoiceEvent.Reply("Dinner is ready.", announcement = false))
        h.parts.onVoiceEvent(h.app.glassworksRuntime, VoiceEvent.Speaking)
        h.frames(2)
        assertEquals(View.VISIBLE, layer.visibility)
        assertTrue(layer.says("Dinner is ready."))
    }

    @Test fun aCriticalAlertIsThereAgainWhenTheActivityIsMadeAgain() = started { h ->
        h.still()
        val none = object : NotificationOutputs {
            override fun render(cards: List<NotificationStore.Entry>, page: NotificationStore.Entry?, list: List<NotificationStore.Entry>) {}
            override fun wake(overNight: Boolean) {}
            override fun play(sound: Sound, critical: Boolean) {}
        }
        val center = NotificationCenter(NotificationStore({ 0L }), none, {}, { false }, { "http://192.0.2.10:8123" }, { 0L }, { _, _ -> CompletableFuture<Unit>() })
        h.parts.notifications.attach(center) // the pane runs
        h.publish(leak())
        h.recreated()
        assertTrue(h.layer<NotificationOverlay>().says("Water leak"))
    }

    @Test fun theWakeWordIsTheFirstThing() = started { h ->
        h.still()
        val layer = h.layer<VoiceOverlay>()
        h.parts.voiceUi = VoiceUi("idle")
        h.parts.onVoiceEvent(h.app.glassworksRuntime, VoiceEvent.WakeDetected)
        assertEquals("in the same call", View.VISIBLE, layer.visibility)
        assertTrue(views(layer).any { it is TextView && it.isShown && it.text.isNotEmpty() })
        assertEquals(listOf("OverlayStage"), layer.children())
        h.frames(5)
        var cancelled = false
        h.app.glassworksRuntime.voiceCancel = { cancelled = true }
        h.tap(700f, 300f)
        assertTrue("a tap cancels it", cancelled)
    }

    @Test fun aReplyIsTheFirstThingAndIsRead() = started { h ->
        h.still()
        val layer = h.layer<VoiceOverlay>()
        h.parts.voiceUi = VoiceUi("idle")
        h.parts.onVoiceEvent(h.app.glassworksRuntime, VoiceEvent.Reply("Dinner is ready.", announcement = true))
        h.parts.onVoiceEvent(h.app.glassworksRuntime, VoiceEvent.Speaking)
        assertTrue(layer.says("Dinner is ready."))
        assertTrue("TalkBack hears it", views(layer).any { it is TextView && it.text.toString() == "Dinner is ready." && it.accessibilityLiveRegion == View.ACCESSIBILITY_LIVE_REGION_POLITE })
    }

    @Test fun aCriticalAlertIsTheFirstThing() = started { h ->
        h.still()
        val layer = h.layer<NotificationOverlay>()
        h.publish(leak())
        h.frames(1)
        assertTrue(layer.interruptsIdle)
        assertTrue(layer.says("Water leak"))
        assertEquals("over the menus", 28f * h.activity.resources.displayMetrics.density, layer.elevation, 0.01f)
        assertTrue("TalkBack hears it", views(layer).any {
            it.accessibilityLiveRegion == View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE && it.contentDescription == "Critical. Water leak. Under the sink"
        })
        val at = (0 until layer.childCount).indexOfFirst { layer.getChildAt(it).javaClass.simpleName == "CriticalAlert" }
        assertTrue("and none of the cards under it", (0 until at).all { layer.getChildAt(it).importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS })
        assertEquals(
            listOf("HalfDialog", "FrameLayout", "LinearLayout", "LiveActivities", "FrameLayout", "FrameLayout", "CriticalAlert", "FrameLayout"), layer.children(),
        )
        assertEquals(listOf("Dismiss"), layer.focusOrder())
    }

    /** With animations on, as most panels have them: the alert is on its way in from the first frame, not there at once. */
    @Test fun aCriticalAlertComesInWithTheFirstFrames() = started { h ->
        val layer = h.layer<NotificationOverlay>()
        h.publish(leak())
        fun shown() = views(layer).filterIsInstance<OverlayStage>().single { it.isShown }.content.alpha
        h.frames(2)
        val first = shown()
        assertTrue("on its way in: $first", first > 0f && first < 1f)
        assertTrue("read once it can be seen", views(layer).none { it.contentDescription == "Critical. Water leak. Under the sink" })
        h.frames(3)
        assertTrue("further in", shown() > first && shown() < 1f)
        h.frames(25)
        assertEquals("all the way in", 1f, shown(), 0f)
        assertTrue(layer.says("Water leak"))
        assertTrue("and read", views(layer).any { it.contentDescription == "Critical. Water leak. Under the sink" })
    }

    @Test fun theListOpensBeforeAnythingElseWasShown() = started { h ->
        val layer = h.layer<NotificationOverlay>()
        assertFalse("Back has nothing to close", layer.back())
        layer.openList()
        assertTrue(layer.listOpen)
        assertTrue(layer.back())
        assertFalse(layer.listOpen)
    }

    /** Out of the window and back in, with everything that may reach a layer meanwhile, before it ever had anything to show. */
    @Test fun aLayerThatShowedNothingLeavesTheWindowAndComesBack() = started { h ->
        h.still()
        val notes = h.layer<NotificationOverlay>()
        val layers = listOf(h.layer<TimerOverlay>(), notes, h.layer<VoiceOverlay>())
        val prefs = KioskPrefs(h.app)
        val theme = prefs.overlayTheme
        fun nudge() {
            layers.forEach { it.dispatchWindowVisibilityChanged(View.GONE); it.dispatchWindowVisibilityChanged(View.VISIBLE) }
            notes.keepClear = RectF(0f, 0f, 100f, 50f)
            notes.keepClear = null
            notes.update(NotificationsHub.State())
            notes.closeList()
            notes.back()
            h.refreshTimers(layers)
            Language.setProfile("de")
            Language.setProfile(null)
            prefs.overlayTheme = if (prefs.overlayTheme == "dune/light") "dune/dark" else "dune/light"
            h.advance(5_000) // past every delay a layer has
        }
        try {
            nudge()
            val root = notes.parent as ViewGroup
            val places = layers.map { root.indexOfChild(it) to it.layoutParams }
            layers.forEach(root::removeView)
            nudge()
            layers.forEachIndexed { i, v -> root.addView(v, places[i].first, places[i].second) }
            h.frames(2)
            nudge()
            assertEquals("nothing was made on the way", listOf(0, 0, 0), layers.map { it.childCount })

            val parcel = NotificationStore({ 0L }).post(Notification("Parcel", "On the porch"), true).entry
            h.publish(parcel)
            h.frames(5)
            assertTrue("the first card", notes.says("Parcel"))
            TimerBoard.finished("Tea")
            h.refreshTimers(layers)
            assertTrue("the first ring", layers[0].says(TimerDoneView.STOP_LABEL))
            h.parts.voiceUi = VoiceUi("idle")
            h.parts.onVoiceEvent(h.app.glassworksRuntime, VoiceEvent.WakeDetected)
            assertEquals("the first wake word", View.VISIBLE, layers[2].visibility)
        } finally {
            prefs.overlayTheme = theme
            Language.reset()
        }
    }

    private fun GeckoPinHarness.refreshTimers(layers: List<View>) {
        layers.filterIsInstance<TimerOverlay>().single().refresh()
        frames(1)
    }

    @Test fun anOfflineScreensButtonsComeInTheirOrder() = started { h ->
        val loading = h.loading
        val pressed = mutableListOf<String>()
        loading.onAction = { pressed += "first" }
        loading.onSecondaryAction = { pressed += "second" }
        loading.show(LoadingOverlay.State.Offline("Signed out", "This account can't open the dashboard.", "Try again", "Use another account"))
        h.frames(200)
        assertTrue(loading.says("Try again") && loading.says("Use another account"))
        assertEquals("the words, then the buttons, then the boot's picture",
            listOf("StackView", "TextView", "TextView", "TextView", "TextView", "ImageView"), loading.children())
        assertEquals(listOf("Try again", "Use another account"), loading.focusOrder())
        views(loading).filter { it.hasOnClickListeners() }.forEach { it.performClick() }
        assertEquals(listOf("first", "second"), pressed)
    }
}
