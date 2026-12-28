package dev.glassworks.settings

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.KioskPrefs
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.s1.KioskApp
import dev.glassworks.setup.SetupOverlay
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The hint that teaches the settings gesture on the S1 (a touchscreen): once setup has finished, it shows over the
 * drawn dashboard until Got it or five taps in the corner, and the corner still counts taps while it is up.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    application = KioskApp::class,
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
    ],
)
class CornerHintTest {
    private fun GeckoPinHarness.hint(): CornerHint? = rootChildren().filterIsInstance<CornerHint>().singleOrNull()
    private fun GeckoPinHarness.menu(): KioskSettingsOverlay? = rootChildren().filterIsInstance<KioskSettingsOverlay>().singleOrNull()
    private fun GeckoPinHarness.setup(): SetupOverlay = rootChildren().filterIsInstance<SetupOverlay>().single()

    /** The dashboard, drawn: the page says so as content.js does. */
    private fun GeckoPinHarness.dashboardDrawn() {
        val port = connect(DASH)
        send(port, JSONObject().put("type", "ready").put("why", "test"), replies = 0)
        advance(2_500)
    }

    private fun harness(armed: Boolean) = GeckoPinHarness(prefs = {
        it.urlSetting = DASH
        it.haSeen = true
        it.checkCornerHint(setUpBefore = false) // the install's first start, before setup: a fresh panel
        if (armed) it.armCornerHint()
    })

    private fun GeckoPinHarness.state() = "setup ${setup().isShowing}, loading ${loading.isShowing}, menu ${menu()?.isShowing == true}"

    private fun tap(v: View, x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0).also { v.dispatchTouchEvent(it); it.recycle() }
        MotionEvent.obtain(t, t + 20, MotionEvent.ACTION_UP, x, y, 0).also { v.dispatchTouchEvent(it); it.recycle() }
    }

    @Test fun showsOverTheDrawnDashboardUntilGotIt() = harness(armed = true).use { h ->
        h.signIn(HA)
        h.dashboardDrawn()
        val hint = h.hint()
        assertTrue("the hint shows over the dashboard (${h.state()})", hint?.isShowing == true)
        val texts = texts(hint!!)
        assertTrue(texts.toString(), CornerHint.TITLE in texts && CornerHint.DETAIL in texts)

        val gotIt = views(hint).filterIsInstance<TextView>().single { it.text == "Got it" }
        assertTrue("room for a finger: ${gotIt.height}", gotIt.height >= 48 * gotIt.resources.displayMetrics.density - 1)
        gotIt.performClick()
        h.advance(2_500)
        assertFalse("Got it hides it", hint.isShowing)
        assertFalse("for good", KioskPrefs(h.app).cornerHintArmed)
    }

    @Test fun theGestureStillWorksThroughItAndEndsIt() = harness(armed = true).use { h ->
        h.signIn(HA)
        h.dashboardDrawn()
        assertTrue("shown (${h.state()})", h.hint()?.isShowing == true)
        val d = h.activity.resources.displayMetrics.density
        repeat(SettingsMenu.CORNER_TAPS - 1) { tap(h.activity.window.decorView, 20 * d, 20 * d); assertEquals("a dot for each", it + 1, h.hint()!!.filled) }
        h.advance(SettingsMenu.CORNER_WINDOW_MS + 100)
        assertEquals("too slow: from the start again", 0, h.hint()!!.filled)
        assertEquals("not built before the gesture", null, h.menu())
        repeat(SettingsMenu.CORNER_TAPS) { tap(h.activity.window.decorView, 20 * d, 20 * d) }
        h.idle()
        assertTrue("five taps in the corner open the menu", h.menu()?.isShowing == true)
        assertFalse("and the hint goes", h.hint()!!.isShowing)
        assertFalse(KioskPrefs(h.app).cornerHintArmed)
    }

    @Test fun nothingWhenSetupHasNotArmedIt() = harness(armed = false).use { h ->
        h.signIn(HA)
        h.dashboardDrawn()
        assertEquals("never added to the window", null, h.hint())
    }

    private fun views(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
    }

    private fun texts(v: View) = views(v).filterIsInstance<TextView>().map { it.text.toString() }.toList()

    private companion object {
        const val HA = "http://192.0.2.10:8123"
        const val DASH = "http://192.0.2.10:8123/lovelace/0"
    }
}
