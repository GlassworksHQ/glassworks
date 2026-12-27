package dev.glassworks.s1

import android.content.Intent
import android.os.Looper
import android.view.View
import dev.glassworks.KioskPrefs
import dev.glassworks.notifications.NotificationCenter
import dev.glassworks.notifications.NotificationOutputs
import dev.glassworks.notifications.NotificationStore
import dev.glassworks.notifications.NotificationsHub
import dev.glassworks.notifications.Sound
import java.time.Duration
import java.util.concurrent.CompletableFuture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild
import dev.glassworks.s1.frame.AqaraS1Plus
import dev.glassworks.camera.CameraDot
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.notifications.NotificationOverlay
import dev.glassworks.settings.KioskSettingsOverlay
import dev.glassworks.settings.SettingsMenu
import dev.glassworks.setup.ThreadJoinOverlay
import dev.glassworks.TimerOverlay
import dev.glassworks.VoiceOverlay
import dev.glassworks.glassworks

/** The activity adds the layers the app builds for it ([AppParts.overlays]) in their order, over the page. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [30],
    application = KioskApp::class,
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
    ],
)
class PaneOverlaysTest {
    @Test fun theS1sLayersSitUnderTheMenusAndTheCameraDotAboveThem() = GeckoPinHarness().use { h ->
        assertTrue("settings is not built before first use", h.rootChildren().filterIsInstance<KioskSettingsOverlay>().isEmpty())
        h.newIntent(Intent().putExtra(SettingsMenu.EXTRA, true))
        h.idle()
        val kids = h.rootChildren()
        fun at(c: Class<*>) = kids.indexOfFirst { c.isInstance(it) }.also { assertTrue("${c.simpleName} is in the activity", it >= 0) }
        val order = listOf(TimerOverlay::class.java, NotificationOverlay::class.java, VoiceOverlay::class.java, KioskSettingsOverlay::class.java).map(::at)
        assertEquals("timers, notifications, voice, then the settings menu", order.sorted(), order)
        assertTrue("the camera's privacy dot comes after the menus, so they never cover it", at(CameraDot::class.java) > at(ThreadJoinOverlay::class.java))
        val menu = kids.filterIsInstance<KioskSettingsOverlay>().single()
        val threadJoin = kids.filterIsInstance<ThreadJoinOverlay>().single()
        val cameraDot = kids.filterIsInstance<CameraDot>().single()
        assertTrue("settings sits below Thread join by elevation", menu.elevation < threadJoin.elevation)
        assertTrue("Thread join sits below the camera dot by elevation", threadJoin.elevation < cameraDot.elevation)
    }

    /** #4655: a new panel has voice on with the edge glow. Its start prepares no orb for voice or timers, only the critical alert's. */
    @Test fun theStartPreparesOnlyWhatThisPanelCanShow() {
        ShadowBuild.setHardware(AqaraS1Plus.HARDWARE) // Robolectric's generic frame has no microphone.
        fun baked(v: View) = v.javaClass.getDeclaredField("baked").apply { isAccessible = true }.getBoolean(v)
        for (look in listOf(KioskPrefs.ASSIST_GLOW, KioskPrefs.ASSIST_ORB)) GeckoPinHarness(prefs = { it.assistLook = look }).use { h ->
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
            val kids = h.rootChildren()
            val timers = kids.filterIsInstance<TimerOverlay>().single()
            val stage = (0 until timers.childCount).map(timers::getChildAt).single { it is dev.glassworks.timers.TimerDoneView }
            val orb = look == KioskPrefs.ASSIST_ORB
            assertEquals("$look: voice", orb, baked(kids.filterIsInstance<VoiceOverlay>().single()))
            assertEquals("$look: timers", orb, baked(stage))
            assertTrue("$look: the critical alert", baked(kids.filterIsInstance<NotificationOverlay>().single().criticalOrb))
        }
    }

    private val dash = "http://homeassistant.local:8123/lovelace/0"

    /** A notifications center on the S1 app's hub, attached as the running pane attaches its own. */
    private fun center(h: GeckoPinHarness): Pair<NotificationsHub, NotificationCenter> {
        val hub = ((h.app as KioskApp).glassworks.app as S1Panes).notifications
        val c = NotificationCenter(
            NotificationStore({ 0L }),
            object : NotificationOutputs {
                override fun render(cards: List<NotificationStore.Entry>, page: NotificationStore.Entry?, list: List<NotificationStore.Entry>) =
                    hub.update { it.copy(cards = cards, page = page, list = list) }
                override fun wake(overNight: Boolean) {}
                override fun play(sound: Sound, critical: Boolean) {}
            },
            report = {}, doNotDisturb = { false }, haBase = { "http://homeassistant.local:8123" }, now = { 0L },
            schedule = { _, _ -> CompletableFuture<Unit>() },
        )
        hub.attach(c)
        return hub to c
    }

    @Suppress("DEPRECATION")
    @Test fun backClosesAnOpenNotificationViewBeforeThePageGoesBack() = GeckoPinHarness(prefs = { it.urlSetting = dash }).use { h ->
        h.navigation.onLocationChange(h.session, dash, mutableListOf(), false)
        val (hub, c) = center(h)
        try {
            c.handle("Someone is at the door", "Doorbell", """{"url":"/dashboard-door/0"}""")
            h.idle()
            assertNotNull("the view is open", hub.state.page)
            h.navigation.onCanGoBack(h.session, true)
            assertEquals("the page doesn't go back", emptyList<String>(), h.eventsDuring { h.activity.onBackPressed() })
            assertNull("the view closed", hub.state.page)
        } finally {
            hub.detach(c)
        }
    }

    /** A view opened before the new activity's first page is up (#3551): closing it must not leave the panel on that view. */
    @Suppress("DEPRECATION")
    @Test fun backFromAViewOpenedBeforeAnyPageLoadedGoesToTheDashboard() = GeckoPinHarness(prefs = { it.urlSetting = dash }).use { h ->
        val (hub, c) = center(h)
        try {
            c.handle("Someone is at the door", "Doorbell", """{"url":"/dashboard-door/0"}""")
            h.idle()
            assertNotNull("the view is open", hub.state.page)
            h.navigation.onCanGoBack(h.session, true)
            assertEquals("the dashboard loads", listOf("s1.load $dash"), h.eventsDuring { h.activity.onBackPressed() })
            assertNull("the view closed", hub.state.page)
        } finally {
            hub.detach(c)
        }
    }

    /** The page checks that it is that Home Assistant before it opens More Info (content.js). */
    @Test fun moreInfoNamesThePanelsHomeAssistant() = GeckoPinHarness(prefs = { it.urlSetting = dash }).use { h ->
        val port = h.connect(dash)
        h.rootChildren().filterIsInstance<NotificationOverlay>().single().onMoreInfo!!("sensor.washer")
        h.idle()
        val asked = port.posted.single { it.optString("type") == "moreInfo" }
        assertEquals("sensor.washer", asked.getString("entityId"))
        assertEquals("http://homeassistant.local:8123", asked.getString("base"))
    }

    @Suppress("DEPRECATION")
    @Test fun backWithNothingToGoBackToKeepsTheKioskOpen() = GeckoPinHarness(prefs = { it.urlSetting = dash }).use { h ->
        // The kiosk never leaves on Back (#1001): with no history, layer or menu to close, Back does nothing at all.
        h.navigation.onCanGoBack(h.session, false)
        h.activity.onBackPressed()
        h.idle()
        assertFalse("the kiosk is still open", h.activity.isFinishing)
    }

    @Suppress("DEPRECATION")
    @Test fun theSettingsMenuOverAnOpenViewGetsBackFirst() = GeckoPinHarness(prefs = { it.urlSetting = dash }).use { h ->
        val (hub, c) = center(h)
        try {
            c.handle("Someone is at the door", "Doorbell", """{"url":"/dashboard-door/0"}""")
            h.idle()
            h.newIntent(Intent().putExtra(SettingsMenu.EXTRA, true))
            val menu = h.rootChildren().filterIsInstance<KioskSettingsOverlay>().single()
            assertTrue("the menu is open", menu.isShowing)
            h.activity.onBackPressed()
            h.idle()
            assertFalse("Back closed the menu", menu.isShowing)
            assertNotNull("and left the view open", hub.state.page)
        } finally {
            hub.detach(c)
        }
    }
}

