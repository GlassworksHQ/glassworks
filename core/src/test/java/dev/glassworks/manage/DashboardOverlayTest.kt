/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Looper
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager.LayoutParams
import android.view.inspector.WindowInspector
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.KioskPrefs
import dev.glassworks.pocket.HomesMove
import dev.glassworks.setup.LanSetup
import dev.glassworks.setup.LoadingBar
import dev.glassworks.testing.FreshFrames
import dev.glassworks.theme.Themes
import dev.glassworks.ui.OverlayLook
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowSettings

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h480dp-mdpi")
class DashboardOverlayTest {
    @get:Rule val frames = FreshFrames()
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val shown = PanelCode.Shown("482913", "signin", "Sign in", 0)

    private fun View.words(): List<TextView> = when (this) {
        is TextView -> listOf(this)
        is ViewGroup -> (0 until childCount).flatMap { getChildAt(it).words() }
        else -> emptyList()
    }

    private fun tap(view: View) {
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(0, 0, action, 1f, 1f, 0)
            try { assertTrue(view.dispatchTouchEvent(event)) } finally { event.recycle() }
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test @Config(sdk = [23, 34]) fun outsideTheCodeSwallowsTheTapEvenWithoutClose() {
        var closed = 0
        val dashboard = FrameLayout(activity).apply { setOnClickListener { error("dashboard tap") } }
        activity.setContentView(dashboard)
        for (touch in listOf(true, false)) {
            val start = closed
            val code = CodeOverlay.build(activity, shown, { closed++ }, touch)
            dashboard.addView(code)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(code.getChildAt(1).left > 1)
            assertTrue(Color.alpha((code.getChildAt(0).background as ColorDrawable).color) in 1..254)
            tap(dashboard)
            assertEquals(start, closed)
            val close = code.words().singleOrNull { it.isClickable }
            assertEquals(touch, close != null)
            close?.performClick()
            dashboard.removeView(code)
        }
        assertEquals(1, closed)
        assertFalse(RemoteBanner.build(activity, "Alex", null, watches = true).words().any { it.isClickable })
        assertFalse(AdbRequestBanner.build(activity, "alex@laptop", null).words().any { it.isClickable })
        assertTrue(AdbRequestBanner.build(activity, "alex@laptop", {}).words().any { it.isClickable })
        val identify = IdentifyOverlay.build(activity, "Kitchen", "") { closed++ }
        dashboard.addView(identify)
        shadowOf(Looper.getMainLooper()).idle()
        tap(dashboard)
        assertEquals(2, closed)
    }

    @Test fun theServiceOwnsAModalWindowAndAnOldCloseCannotCancelANewCode() {
        ShadowSettings.setCanDrawOverlays(true)
        var closed = 0
        val overlay = CodeOverlay(activity.applicationContext, true) { closed++ }
        fun window() = WindowInspector.getGlobalWindowViews().single { root -> root.words().any { it.text.toString() == "482  913" } }
        try {
            overlay.show(shown)
            shadowOf(Looper.getMainLooper()).idle()
            val first = window()
            val lp = first.layoutParams as LayoutParams
            assertEquals(PixelFormat.TRANSLUCENT, lp.format)
            assertTrue(lp.flags and LayoutParams.FLAG_KEEP_SCREEN_ON != 0)
            assertEquals(0, lp.flags and (LayoutParams.FLAG_NOT_TOUCHABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL))
            val close = first.words().single { it.isClickable }
            overlay.show(shown.copy(purpose = "reboot"))
            close.performClick()
            assertEquals(0, closed)
            shadowOf(Looper.getMainLooper()).idle()
            val last = window()
            overlay.show(null)
            assertTrue(last.isAttachedToWindow)
            tap(last)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
            assertFalse(last.isAttachedToWindow)
            assertEquals(0, closed)
        } finally {
            overlay.show(null)
            ShadowSettings.setCanDrawOverlays(false)
        }
    }

    @Test fun onlyTheTintFadesOutAndReducedMotionSkipsBothFades() {
        ShadowSettings.setCanDrawOverlays(true)
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val overlay = CodeOverlay(activity.applicationContext, true) {}
        fun advance(frames: Int) = repeat(frames) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
        try {
            for (motion in listOf(true, false)) {
                Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, if (motion) 1f else 0f)
                overlay.show(shown)
                advance(7)
                val root = WindowInspector.getGlobalWindowViews().last() as FrameLayout
                val tint = root.getChildAt(0)
                val card = root.getChildAt(1)
                if (motion) assertTrue("entering tint: ${tint.alpha}", tint.alpha > 0f && tint.alpha < 1f)
                else assertEquals(1f, tint.alpha, 0f)
                advance(14)
                assertEquals(1f, tint.alpha, 0f)
                overlay.show(null)
                assertFalse(card.isShown)
                advance(6)
                if (motion) assertTrue("leaving tint: ${tint.alpha}", tint.alpha > 0f && tint.alpha < 1f)
                else assertFalse(tint.isShown)
                tap(root)
                advance(10)
                assertFalse(root.isAttachedToWindow)
            }
        } finally {
            overlay.show(null)
            ShadowSettings.setCanDrawOverlays(false)
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(1))
        }
    }

    @Test fun instructionsBreakBetweenSentencesOnlyWhenTheyFit() {
        val paint = TextView(activity).paint
        for ((words, lines) in listOf("One. Two." to "One.\nTwo.", "一。二。" to "一。\n二。")) {
            assertEquals(lines, CodeOverlay.instructions(words, paint, 400))
            assertEquals(words, CodeOverlay.instructions(words, paint, 1))
        }
    }

    @Test fun adbRequestBannerShowsDismissesAndAutoHides() {
        val named = AdbKey.parse(TestAdbKeys.line(1, "alex@laptop"))!!
        val unnamed = AdbKey.parse(TestAdbKeys.line(2, ""))!!
        assertTrue(AdbRequestBanner.message(named.name).contains("alex@laptop"))
        assertTrue(AdbRequestBanner.message(named.name).contains("Manage → Security"))
        assertFalse(AdbRequestBanner.message(unnamed.name).contains("from"))
        assertTrue(AdbRequestBanner.message(unnamed.name).contains("Manage → Security"))

        fun banners() = WindowInspector.getGlobalWindowViews().filter { root ->
            root.words().any { it.text.toString().contains("Manage → Security") }
        }

        // Without overlay permission it is a safe no-op.
        ShadowSettings.setCanDrawOverlays(false)
        val banner = AdbRequestBanner(activity.applicationContext, touch = true, autoHideMs = 5_000L)
        banner.show(named)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(banners().isEmpty())

        ShadowSettings.setCanDrawOverlays(true)
        try {
            banner.show(named)
            shadowOf(Looper.getMainLooper()).idle()
            val shownView = banners().single()
            val lp = shownView.layoutParams as LayoutParams
            assertTrue(lp.flags and LayoutParams.FLAG_NOT_FOCUSABLE != 0)
            assertTrue(lp.flags and LayoutParams.FLAG_NOT_TOUCH_MODAL != 0)
            assertEquals(0, lp.flags and LayoutParams.FLAG_KEEP_SCREEN_ON)
            // Dismiss button removes the banner softly.
            shownView.words().single { it.isClickable }.performClick()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
            assertTrue(banners().isEmpty())

            // Auto-hide removes an unapproved banner after autoHideMs.
            banner.show(unnamed)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, banners().size)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5_300))
            assertTrue(banners().isEmpty())

            // Explicit clear (e.g. approved in Manage → Security) hides it immediately.
            banner.show(named)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, banners().size)
            banner.show(null)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
            assertTrue(banners().isEmpty())
        } finally {
            banner.show(null)
            ShadowSettings.setCanDrawOverlays(false)
        }
    }

    @Test fun everyWordAndButtonReadsOnItsActualGlass() {
        val prefs = KioskPrefs(activity)
        val custom = Themes.Palette(0xff888888.toInt(), 0xff666666.toInt(), 0xff777777.toInt())
        prefs.customTheme = Themes.custom(custom, custom)
        for (id in listOf("glassworks/dark", "glassworks/light", "custom/dark")) {
            prefs.overlayTheme = id
            val look = OverlayLook.now(activity)
            val code = CodeOverlay.build(activity, shown, {})
            val identify = IdentifyOverlay.build(activity, "Kitchen", "192.0.2.41") {}
            val banner = RemoteBanner.build(activity, "Alex", {})
            val adbBanner = AdbRequestBanner.build(activity, "alex@laptop", {})
            for (root in listOf(code, identify, banner, adbBanner)) {
                val glass = (root.getChildAt(root.childCount - 1).background as GradientDrawable).color!!.defaultColor
                assertEquals(look.glass, glass)
                assertEquals(255, Color.alpha(glass))
                for (word in root.words()) {
                    val fill = (word.background as? GradientDrawable)?.color?.defaultColor ?: Color.TRANSPARENT
                    val bg = Themes.mix(glass, fill, Color.alpha(fill) / 255f)
                    assertTrue(id, Themes.contrast(word.currentTextColor, bg) >= 4.5)
                }
            }
            val setup = CodeOverlay.build(activity, shown.copy(purpose = LanSetup.PURPOSE), {}, false)
            assertEquals(OverlayLook(Themes.DEFAULT.palette).glass, (setup.getChildAt(1).background as GradientDrawable).color!!.defaultColor)
        }
    }

    @Test fun pocketReadsTheCurrentHomesColorsOnTheNextLoad() {
        val prefs = KioskPrefs(activity)
        prefs.urlSetting = "http://homeassistant.local:8123"
        prefs.overlayTheme = Themes.HA_PICK
        assertTrue(HomesMove.toPocket(prefs))
        prefs.haColors = Themes.GLASSWORKS.dark
        val bar = LoadingBar(activity)
        activity.setContentView(bar)
        fun accent() = ((bar.getChildAt(0).background as LayerDrawable).getDrawable(1) as GradientDrawable).colors!![2]
        bar.show()
        val before = accent()
        bar.hide()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        prefs.haColors = Themes.GLASSWORKS.light
        bar.show()
        assertTrue(before != accent())
        assertEquals(OverlayLook.now(activity).glassAccent, accent())
        bar.hide()
    }

    @Test fun accentFollowsTheHomeDuringTheSameSweepAndStopsWhenHidden() {
        val prefs = KioskPrefs(activity)
        val bar = LoadingBar(activity)
        activity.setContentView(bar)
        bar.show()
        val light = bar.getChildAt(0)
        fun color(layer: Int) = ((light.background as LayerDrawable).getDrawable(layer) as GradientDrawable).colors!![2]
        val before = color(1)
        prefs.overlayTheme = "glassworks/light"
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(before != color(1))
        assertEquals(OverlayLook.now(activity).glassAccent, color(1))
        assertTrue(Themes.contrast(color(0), color(1)) >= 3)
        assertTrue(bar.sweeping)
        bar.hide()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        assertFalse(bar.sweeping)
        assertEquals(View.GONE, bar.visibility)
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        bar.show()
        assertFalse(bar.sweeping)
        assertEquals(1f, bar.alpha, 0f)
        bar.hide()
        assertEquals(View.GONE, bar.visibility)
    }
}
