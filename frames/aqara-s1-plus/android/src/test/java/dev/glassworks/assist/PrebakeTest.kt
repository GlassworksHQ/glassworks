package dev.glassworks.assist

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.KioskPrefs
import dev.glassworks.TimerOverlay
import dev.glassworks.VoiceOverlay
import dev.glassworks.notifications.NotificationOverlay
import dev.glassworks.notifications.NotificationsHub
import dev.glassworks.notifications.NotificationsPrefs
import dev.glassworks.timers.TimerDoneView
import dev.glassworks.ui.Bakery
import dev.glassworks.ui.Mockup
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** #4655: what a pane shows is prepared ahead only while the pane, and the look that shows it, are on, and at once when they're turned on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class PrebakeTest {
    private val app = RuntimeEnvironment.getApplication()
    private val kiosk = KioskPrefs(app)
    private val file: SharedPreferences = app.getSharedPreferences("pane", Context.MODE_PRIVATE)
    private val assist = AssistDefinition(file).switch
    private val root = Mockup.show(FrameLayout(Mockup.activity()))

    @After fun tearDown() = Bakery.forget()

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun <T : View> shown(view: T): T = view.also { root.addView(it, FrameLayout.LayoutParams(-1, -1)) }

    private fun baked(v: View): Boolean = v.javaClass.getDeclaredField("baked").apply { isAccessible = true }.getBoolean(v)

    private fun set(key: String, on: Boolean) = file.edit().putBoolean(key, on).apply().also { idle(1) }

    private fun voice(on: Boolean = true, overlay: Boolean = true, look: String = KioskPrefs.ASSIST_ORB): VoiceOverlay {
        file.edit().clear().putBoolean(VoicePrefs.KEY_ENABLED, on).putBoolean("voice_overlay", overlay).apply()
        kiosk.assistLook = look
        return shown(VoiceOverlay(root.context)).apply { prepareWith(assist) }.also { idle(5_000) }
    }

    @Test fun theVoiceOrbOnlyWhereARunWouldShowIt() {
        assertTrue("voice on, with the orb", baked(voice()))
        assertFalse("voice off", baked(voice(on = false)))
        assertFalse("its overlay off", baked(voice(overlay = false)))
        assertFalse("the edge glow, the look a new panel has", baked(voice(look = KioskPrefs.ASSIST_GLOW)))
    }

    @Test fun turningItOnPreparesTheVoiceOrbAtOnce() {
        val off = voice(on = false)
        set(VoicePrefs.KEY_ENABLED, true)
        assertTrue("voice on", baked(off))
        root.removeAllViews()
        val hidden = voice(overlay = false)
        set("voice_overlay", true)
        assertTrue("its overlay on", baked(hidden))
        root.removeAllViews()
        val glow = voice(look = KioskPrefs.ASSIST_GLOW)
        kiosk.assistLook = KioskPrefs.ASSIST_ORB
        idle(1)
        assertTrue("the orb picked", baked(glow))
    }

    /** Unprepared or not, a run draws its orb: as before, on demand. */
    @Test fun aRunStillBakesWhatWasntPrepared() {
        val v = voice(on = false)
        v.update(VoiceUi("idle").on(dev.glassworks.voice.VoiceEvent.WakeDetected), enabled = true)
        assertTrue(baked(v))
    }

    @Test fun aSwitchDuringTheStartWaitsForItsTurn() {
        file.edit().clear().putBoolean(VoicePrefs.KEY_ENABLED, false).apply()
        kiosk.assistLook = KioskPrefs.ASSIST_ORB
        val v = shown(VoiceOverlay(root.context)).apply { prepareWith(assist) }
        idle(500)
        set(VoicePrefs.KEY_ENABLED, true)
        assertFalse("the backdrop goes first", baked(v))
        idle(1_500)
        assertTrue(baked(v))
        val gone = shown(VoiceOverlay(root.context)).apply { prepareWith(assist) }
        root.removeView(gone)
        idle(5_000)
        assertFalse("none for one that's gone", baked(gone))
    }

    @Test fun theTimersOrbOnlyWithVoiceAndTheOrbLook() {
        fun timers(on: Boolean, look: String): TimerDoneView {
            root.removeAllViews()
            file.edit().clear().putBoolean(VoicePrefs.KEY_ENABLED, on).apply()
            kiosk.assistLook = look
            val o = shown(TimerOverlay(root.context)).apply { prepareWith(assist) }
            idle(5_000)
            return (0 until o.childCount).map(o::getChildAt).filterIsInstance<TimerDoneView>().single()
        }
        assertTrue(baked(timers(true, KioskPrefs.ASSIST_ORB)))
        assertFalse("the edge glow", baked(timers(true, KioskPrefs.ASSIST_GLOW)))
        val off = timers(false, KioskPrefs.ASSIST_ORB)
        assertFalse("Assist sets every timer: none without voice", baked(off))
        set(VoicePrefs.KEY_ENABLED, true)
        assertTrue("voice on", baked(off))
        val glow = timers(true, KioskPrefs.ASSIST_GLOW)
        kiosk.assistLook = KioskPrefs.ASSIST_ORB
        idle(1)
        assertTrue("the orb picked", baked(glow))
    }

    @Test fun aThemeChangeDoesNotPrepareOrbsForVoiceOnceOff() {
        kiosk.overlayTheme = "aurora/dark"
        val v = voice()
        val o = shown(TimerOverlay(root.context)).apply { prepareWith(assist) }
        val done = (0 until o.childCount).map(o::getChildAt).filterIsInstance<TimerDoneView>().single()
        idle(5_000)
        assertTrue(baked(v) && baked(done))
        set(VoicePrefs.KEY_ENABLED, false)
        kiosk.overlayTheme = "dusk/light"
        idle(1)
        assertEquals(listOf(false, false), listOf(baked(v), baked(done)))
        set(VoicePrefs.KEY_ENABLED, true)
        assertTrue(baked(v) && baked(done))
    }

    @Test fun aThemeChangeAfterPickingGlowLeavesTheVoiceOrbForLater() {
        kiosk.overlayTheme = "aurora/dark"
        val v = voice()
        assertTrue(baked(v))
        kiosk.assistLook = KioskPrefs.ASSIST_GLOW
        kiosk.overlayTheme = "dusk/light"
        idle(1)
        assertFalse(baked(v))
        kiosk.assistLook = KioskPrefs.ASSIST_ORB
        idle(1)
        assertTrue(baked(v))
    }

    @Test fun aThemeChangeAfterTurningOffNotificationsLeavesTheOrbForAnAlert() {
        kiosk.overlayTheme = "aurora/dark"
        val notes = shown(NotificationOverlay(root.context, NotificationsHub(), null)).apply { prepareWith(file) }
        idle(5_000)
        val orb = notes.criticalOrb
        assertTrue(baked(orb))
        set(NotificationsPrefs.KEY_ENABLED, false)
        orb.theme(light = true)
        assertFalse(baked(orb))
        orb.start()
        assertTrue(baked(orb))
    }

    @Test fun theCriticalAlertsOrbOnlyWhileNotificationsAreOn() {
        fun notes(on: Boolean?): NotificationOverlay {
            root.removeAllViews()
            file.edit().clear().apply { if (on != null) putBoolean(NotificationsPrefs.KEY_ENABLED, on) }.apply()
            return shown(NotificationOverlay(root.context, NotificationsHub(), null)).apply { prepareWith(file) }.also { idle(5_000) }
        }
        assertTrue("on by default", baked(notes(null).criticalOrb))
        val off = notes(false)
        assertFalse(baked(off.criticalOrb))
        set(NotificationsPrefs.KEY_ENABLED, true)
        assertTrue("turned on", baked(off.criticalOrb))
        val alert = notes(false)
        alert.criticalOrb.start()
        assertTrue("an alert bakes at once, as before", baked(alert.criticalOrb))
        assertEquals(1, root.childCount)
    }
}
