/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.generic

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import dev.glassworks.KioskPrefs
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.glassworksRuntime
import dev.glassworks.manage.ManageRemote
import dev.glassworks.screen.ScreenHistory.Did
import dev.glassworks.screen.ScreenReason.Why
import dev.glassworks.setup.SetupOverlay
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

/**
 * Sleep mode's Dim (#5399) on a tablet, whose display Android turns off, through the real activity and the real idle timeout:
 * the first touch or key only brings the light back, and all of it is over before the dashboard gets one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    application = GenericApp::class,
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
    ],
)
class DimmedScreenTest {
    /** What reached the page: touches, and keys. */
    private val touches = ArrayList<Int>()
    private val keys = ArrayList<Int>()

    /** Keep the page in front. After 30 s without a network, setup's Wi-Fi step covers it. */
    @Before fun online() {
        val cm = RuntimeEnvironment.getApplication().getSystemService(ConnectivityManager::class.java)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
    }

    private val GeckoPinHarness.screen get() = app.glassworksRuntime.screen

    /** The dashboard, dimmed to [level] after 20 s of nobody. */
    private fun dimmed(level: Float = 0.05f, run: (GeckoPinHarness) -> Unit) = GeckoPinHarness(prefs = {
        it.screenMode = "dim"; it.idleOffSec = 20; it.dimBrightness = level
        it.urlSetting = "https://192.0.2.10:8123/lovelace/0"; it.haSeen = true
    }).use { h ->
        h.progress.onPageStart(h.session, "https://192.0.2.10:8123/lovelace/0")
        h.progress.onPageStop(h.session, true)
        h.send(h.connect("https://192.0.2.10:8123/lovelace/0"), JSONObject("""{"type":"ready","why":"frontend"}"""), replies = 0)
        page(h)
        h.idles()
        run(h)
    }

    /** Something over the whole page that notes every touch and key it gets. */
    private fun page(h: GeckoPinHarness) {
        val v = object : View(h.activity) {
            override fun onTouchEvent(e: MotionEvent): Boolean { touches += e.actionMasked; return true }
        }.apply { elevation = 35f * resources.displayMetrics.density; isFocusable = true; isFocusableInTouchMode = true }
        v.setOnKeyListener { _, _, e -> keys += e.action; true }
        (h.rootChildren().first().parent as ViewGroup).addView(v, ViewGroup.LayoutParams(-1, -1))
        h.advance(100)
        v.requestFocus()
    }

    private fun GeckoPinHarness.idles() {
        advance(25_000)
        val black = KioskPrefs(app).dimBrightness == 0f
        assertEquals("dimmed", !black, screen.dimmed)
        assertEquals("black", black, screen.blackout)
    }

    private fun GeckoPinHarness.touch(action: Int, fingers: Int = 1) {
        val at = Array(fingers) { i -> MotionEvent.PointerCoords().apply { x = 200f + 50f * i; y = 200f; pressure = 1f; size = 1f } }
        val ids = Array(fingers) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val index = if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP) 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT else 0
        MotionEvent.obtain(0, 0, action or index, fingers, ids, at, 0, 0, 1f, 1f, 0, 0, 0, 0).let { activity.dispatchTouchEvent(it); it.recycle() }
        advance(10)
    }

    private fun GeckoPinHarness.tap() { touch(MotionEvent.ACTION_DOWN); touch(MotionEvent.ACTION_UP) }

    private fun GeckoPinHarness.key(action: Int, repeat: Int = 0) = activity.dispatchKeyEvent(KeyEvent(0, 0, action, KeyEvent.KEYCODE_SPACE, repeat))

    private val tapped = listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)

    @Test fun theFirstTouchPressesNothingAndNeitherDoesASecondFingerInIt() = dimmed { h ->
        h.touch(MotionEvent.ACTION_DOWN)
        assertFalse("at once, not as it lifts", h.screen.dimmed)
        h.touch(MotionEvent.ACTION_POINTER_DOWN, fingers = 2)
        h.touch(MotionEvent.ACTION_MOVE, fingers = 2)
        h.touch(MotionEvent.ACTION_POINTER_UP, fingers = 2)
        h.touch(MotionEvent.ACTION_UP)
        assertEquals(emptyList<Int>(), touches)
        h.tap()
        assertEquals("the next is the dashboard's", tapped, touches)
    }

    @Test fun theFirstKeyItsRepeatsAndItsReleasePressNothing() = dimmed { h ->
        h.key(KeyEvent.ACTION_DOWN)
        assertFalse(h.screen.dimmed)
        for (n in 1..3) h.key(KeyEvent.ACTION_DOWN, repeat = n)
        h.key(KeyEvent.ACTION_UP)
        assertEquals(emptyList<Int>(), keys)
        h.key(KeyEvent.ACTION_DOWN)
        h.key(KeyEvent.ACTION_UP)
        assertEquals("the next is the dashboard's", listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP), keys)
    }

    @Test fun inADialogTheFirstTouchAndKeyOnlyWakeToo() = dimmed { h ->
        fun touch() = tapped.map { a -> MotionEvent.obtain(0, 0, a, 200f, 200f, 0).let { e -> h.activity.takesDialogTouch(e).also { e.recycle() } } }
        assertEquals(listOf(true, true), touch())
        assertFalse(h.screen.dimmed)
        assertEquals("the next is the dialog's", listOf(false, false), touch())
        h.idles()
        fun key() = listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).map { h.activity.takesDialogKey(KeyEvent(it, KeyEvent.KEYCODE_SPACE)) }
        assertEquals(listOf(true, true), key())
        assertFalse(h.screen.dimmed)
        assertEquals(listOf(false, false), key())
    }

    /** From Manage's Remote, as the activity gets it. A browser in control keeps the screen on, so this one came just before. */
    @Test fun aBrowsersTouchOnADimmedScreenOnlyWakesToo() = dimmed { h ->
        val answers = ArrayList<String?>()
        h.app.glassworksRuntime.panelScreen.hands!!.touch(ManageRemote.Gesture.read("0.5,0.5,0;0.5,0.5,50")!!) { answers += it }
        h.advance(500)
        assertFalse(h.screen.dimmed)
        assertEquals("taken, and nothing pressed", listOf<String?>(null) to emptyList<Int>(), answers to touches)
        assertEquals("not somebody at the panel", Did.BRIGHT to Why.MANAGE, h.screen.history.latest().first().let { it.did to it.why })
    }

    /** Android starts the activity over (a language, a rotation): it's still dimmed, and the first touch still only wakes. */
    @Test fun anActivityStartedOverStaysDimmedAndWakesTheSame() = dimmed { h ->
        h.controller.recreate()
        h.idle()
        page(h)
        assertTrue(h.screen.dimmed)
        assertEquals("the new window too", 0.05f, h.activity.window.attributes.screenBrightness, 0.001f)
        h.tap()
        assertFalse(h.screen.dimmed)
        assertTrue("the window has its light back", h.activity.window.attributes.screenBrightness.let { it < 0f || it > 0.05f })
        assertEquals(emptyList<Int>(), touches)
        h.tap()
        assertEquals(tapped, touches)
    }

    /** Dim's lowest step, with the display on under black: this frame never had the black before. */
    @Test fun theTouchThatEndsTheBlackPressesNothingEither() = dimmed(level = 0f) { h ->
        h.touch(MotionEvent.ACTION_DOWN)
        assertFalse(h.screen.blackout)
        assertTrue(h.screen.screenOn)
        h.touch(MotionEvent.ACTION_POINTER_DOWN, fingers = 2)
        h.touch(MotionEvent.ACTION_POINTER_UP, fingers = 2)
        h.touch(MotionEvent.ACTION_UP)
        assertEquals(emptyList<Int>(), touches)
        h.tap()
        assertEquals(tapped, touches)
        h.idles()
        h.key(KeyEvent.ACTION_DOWN)
        h.key(KeyEvent.ACTION_UP)
        assertFalse(h.screen.blackout)
        assertEquals(emptyList<Int>(), keys)
    }

    /** Nothing on a panel without a presence sensor would light up setup for whoever has to go on with it. */
    @Test fun setupThatComesUpBringsTheLightBack() = dimmed { h ->
        KioskPrefs(h.app).apply { haSeen = false; urlSetting = "" }
        h.advance(5_000)
        assertTrue("setup is up", h.rootChildren().filterIsInstance<SetupOverlay>().any { it.isShowing && it.needsHomeAssistant })
        assertFalse(h.screen.dimmed)
    }
}
