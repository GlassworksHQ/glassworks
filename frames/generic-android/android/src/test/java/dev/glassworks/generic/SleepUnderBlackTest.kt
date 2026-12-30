/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.generic

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import dev.glassworks.MainActivity
import dev.glassworks.engine.Engine
import dev.glassworks.engine.Page
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.engine.gecko.KeyDevices
import dev.glassworks.glassworksRuntime
import dev.glassworks.screen.ScreenReason
import java.lang.invoke.MethodHandles
import java.lang.reflect.Proxy
import org.junit.After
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
import org.robolectric.shadows.ShadowSystemProperties

/** The lululemon Mirror sleeps under black: what its activity tells the page, and where the waking touch or key goes (#3981). */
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
class SleepUnderBlackTest {
    private val told = ArrayList<String>()

    /** What it's told of being covered, each with whether the black still hides the page. */
    private val covers = ArrayList<Pair<Boolean, Boolean>>()

    @Before fun mirror() {
        ShadowSystemProperties.override("ro.board.platform", "msm8916")
        ShadowSystemProperties.override("ro.bootimage.build.fingerprint", "mirror/mirror/msm8916_64:6.0.1/IFC-6309-2.0-MIR.S22Q401/2:user/test-keys")
    }

    /** Keep the page in front. After 30 s without a network, setup's Wi-Fi step covers it. */
    @Before fun online() {
        val cm = RuntimeEnvironment.getApplication().getSystemService(ConnectivityManager::class.java)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
    }

    @After fun reset() = ShadowSystemProperties.reset()

    /** The activity's page, noting what it's told of the dark. */
    private fun listen(h: GeckoPinHarness) {
        val field = MainActivity::class.java.getDeclaredField("page").apply { isAccessible = true }
        field.set(h.activity, listening(h, field.get(h.activity) as Page))
    }

    private fun listening(h: GeckoPinHarness, real: Page): Page =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Page::class.java)) { _, m, args ->
            if (m.name == "setCovered") covers += (args[0] == true) to h.black()
            if (m.name == "setDark") { told += if (args[0] == true) "dark" else "light"; null } else MethodHandles.publicLookup().unreflect(m).bindTo(real).invokeWithArguments(args.orEmpty().toList())
        } as Page

    private fun GeckoPinHarness.black() = rootView().let { r ->
        (0 until r.childCount).map(r::getChildAt).any { v -> v.isShown && v.elevation == 40f * v.resources.displayMetrics.density && (v.background as? android.graphics.drawable.ColorDrawable)?.color == android.graphics.Color.BLACK }
    }
    private fun GeckoPinHarness.rootView() = MainActivity::class.java.getDeclaredField("root").apply { isAccessible = true }.get(activity) as android.widget.FrameLayout

    private fun GeckoPinHarness.shardPage() = MainActivity::class.java.declaredFields.single { dev.glassworks.PanelExtensions.Page::class.java.isAssignableFrom(it.type) }
        .apply { isAccessible = true }.get(activity) as dev.glassworks.PanelExtensions.Page

    private fun asleep(run: (GeckoPinHarness) -> Unit) = awake(20) { h ->
        listen(h)
        h.advance(25_000)
        assertTrue("asleep under black", h.app.glassworksRuntime.screen.blackout)
        assertEquals(listOf("dark"), told)
        run(h)
    }

    private fun awake(idleSec: Int, run: (GeckoPinHarness) -> Unit) = GeckoPinHarness(prefs = { it.idleOffSec = idleSec; it.screenMode = "presence"; it.urlSetting = "https://192.0.2.10:8123/lovelace/0"; it.haSeen = true }).use { h ->
        h.progress.onPageStart(h.session, "https://192.0.2.10:8123/lovelace/0")
        h.progress.onPageStop(h.session, true)
        h.send(h.connect("https://192.0.2.10:8123/lovelace/0"), org.json.JSONObject("""{"type":"ready","why":"frontend"}"""), replies = 0)
        run(h)
    }

    /** Somebody at a code or a to-do touches it now and then (#4119): the panel's minute starts again each time, and runs out once they're gone. */
    @Test fun aFingerInADialogNowAndThenKeepsThePanelAwake() = awake(60) { h ->
        val screen = h.app.glassworksRuntime.screen
        repeat(4) {
            for (a in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(0, 0, a, 200f, 200f, 0).let { e ->
                assertFalse("the dialog's", h.activity.takesDialogTouch(e))
                e.recycle()
            }
            h.advance(45_000)
            assertFalse("awake after ${(it + 1) * 45} s", screen.blackout)
        }
        h.advance(25_000)
        assertTrue("nobody there", screen.blackout)
    }

    private fun GeckoPinHarness.keyboard(): android.view.inputmethod.InputConnection =
        rootChildren().first().onCreateInputConnection(android.view.inputmethod.EditorInfo())

    /** #4190: what somebody types in Home Assistant's own page reaches it past the panel's window, on Gecko's thread. */
    @Test fun typingInThePageKeepsThePanelAwake() = awake(60) { h ->
        val screen = h.app.glassworksRuntime.screen
        repeat(4) {
            Thread { h.keyboard().commitText("a", 1) }.apply { start(); join() }
            h.advance(45_000)
            assertFalse("awake after ${(it + 1) * 45} s", screen.blackout)
        }
        h.advance(25_000)
        assertTrue("nobody there", screen.blackout)
    }

    /** All a keyboard does by itself while it's open, every second. */
    @Test fun anOpenKeyboardThatNobodyTypesOnLetsThePanelSleep() = awake(60) { h ->
        repeat(65) {
            h.keyboard().run { beginBatchEdit(); getTextBeforeCursor(10, 0); setSelection(0, 0); finishComposingText(); endBatchEdit() }
            h.advance(1_000)
        }
        assertTrue(h.app.glassworksRuntime.screen.blackout)
    }

    @Test fun aFieldOfOursAndARealKeyboardCountTheSame() = awake(60) { h ->
        val screen = h.app.glassworksRuntime.screen
        val keys = KeyDevices(h.activity)
        val field = dev.glassworks.engine.TypingField(h.activity).also { h.activity.addContentView(it, android.view.ViewGroup.LayoutParams(200, 60)) }
        val ways = listOf<Pair<String, () -> Unit>>(
            "our own field" to { field.onCreateInputConnection(android.view.inputmethod.EditorInfo())!!.commitText("a", 1) },
            "a key" to { for (a in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) h.activity.dispatchKeyEvent(keys.keyboard(a, KeyEvent.KEYCODE_A)) },
            "a key in a dialog" to { h.activity.takesDialogKey(keys.keyboard(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A)) },
        )
        for ((what, type) in ways) {
            h.advance(45_000)
            type()
            h.advance(45_000)
            assertFalse(what, screen.blackout)
            type()
        }
        h.advance(45_000)
        repeat(40) { h.activity.dispatchKeyEvent(keys.keyboard(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, repeat = it + 1)) }
        h.activity.dispatchKeyEvent(keys.keyboard(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP))
        h.advance(25_000)
        assertTrue("a key something lies on, and the system's own", screen.blackout)
    }

    /** The Shelly XL's radar sends F5 and F6, its buttons F1 to F4, its wall switch F11 and F12; a remote sends arrows. */
    @Test fun theShellyXlsRadarF5AndF6AndOtherKeysOfAPanelsOwnDontKeepItAwake() = awake(60) { h ->
        val keys = KeyDevices(h.activity)
        repeat(55) {
            for (code in listOf(KeyEvent.KEYCODE_F1, KeyEvent.KEYCODE_F5, KeyEvent.KEYCODE_F6, KeyEvent.KEYCODE_F11, KeyEvent.KEYCODE_DPAD_DOWN))
                for (a in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) h.activity.dispatchKeyEvent(keys.parts(a, code))
            h.activity.dispatchKeyEvent(keys.injected(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A))
            h.activity.dispatchKeyEvent(keys.withoutDevice(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A))
            h.advance(1_000)
        }
        // Any key wakes a black screen, so none comes any more.
        h.advance(10_000)
        assertTrue(h.app.glassworksRuntime.screen.blackout)
    }

    /** #4190: the keyboard lies over everything of the panel's. It goes as the black or the photos come, and isn't back after. */
    @Test fun theKeyboardGoesWithTheBlackAndThePhotos() = awake(20) { h ->
        val field = dev.glassworks.engine.TypingField(h.activity).also { h.activity.addContentView(it, android.view.ViewGroup.LayoutParams(200, 60)) }
        val input = h.activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
        fun open() { field.requestFocus(); input.showSoftInput(field, 0); h.advance(100); assertTrue("open", shadowOf(input).isSoftInputVisible) }
        open()
        h.advance(25_000)
        assertTrue(h.app.glassworksRuntime.screen.blackout)
        assertFalse("the black", shadowOf(input).isSoftInputVisible)
        h.app.glassworksRuntime.screen.wake(ScreenReason.shard("test"))
        h.advance(100)
        assertFalse("awake again", shadowOf(input).isSoftInputVisible)

        val page = MainActivity::class.java.declaredFields.single { dev.glassworks.PanelExtensions.Page::class.java.isAssignableFrom(it.type) }
            .apply { isAccessible = true }.get(h.activity) as dev.glassworks.PanelExtensions.Page
        open()
        page.setCovered(false)
        assertTrue("the photos go: one opened meanwhile stays", shadowOf(input).isSoftInputVisible)
        page.setCovered(true)
        assertFalse("the photos come", shadowOf(input).isSoftInputVisible)
    }

    private fun GeckoPinHarness.touch(action: Int) = MotionEvent.obtain(0, 0, action, 200f, 200f, 0).let { activity.dispatchTouchEvent(it); it.recycle(); advance(10) }

    /** #3986: it stops drawing under the black, and is up to date before the black clears, whatever wakes the panel. */
    @Test fun thePageIsCoveredUnderTheBlackAndHearsBeforeItClears() = asleep { h ->
        val screen = h.app.glassworksRuntime.screen
        val wakes = listOf<Pair<String, () -> Unit>>(
            "a finger, still down" to { h.touch(MotionEvent.ACTION_DOWN) },
            "Home Assistant" to { screen.wake(ScreenReason.HOME_ASSISTANT) },
            "somebody near" to { screen.wake(ScreenReason.shard("presence")) },
            "an alert or a doorbell" to { screen.hold(ScreenReason.NOTIFICATION) },
        )
        for ((what, wake) in wakes) {
            assertEquals("$what: asleep", listOf(true to true), covers)
            wake()
            assertTrue(what, screen.screenOn)
            assertEquals(what, listOf(true to true, false to true), covers)
            assertFalse(what, h.black())
            covers.clear()
            h.touch(MotionEvent.ACTION_UP)
            screen.release(ScreenReason.NOTIFICATION)
            h.advance(25_000)
        }
    }

    /** An activity started over in the dark opens a page of its own, which draws for nobody either. */
    @Test fun aPageOpenedInTheDarkHearsOfItToo() = asleep { h ->
        val field = h.app.glassworksRuntime.javaClass.declaredFields.single { it.type == Engine::class.java }.apply { isAccessible = true }
        val real = field.get(h.app.glassworksRuntime) as Engine
        field.set(h.app.glassworksRuntime, Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Engine::class.java)) { _, m, args ->
            val got = MethodHandles.publicLookup().unreflect(m).bindTo(real).invokeWithArguments(args.orEmpty().toList())
            if (m.name == "open") listening(h, got as Page) else got
        })
        told.clear(); covers.clear()
        h.controller.recreate(); h.idle()
        assertTrue(h.app.glassworksRuntime.screen.blackout)
        assertEquals(listOf("dark"), told)
        assertEquals(listOf(true), covers.map { it.first })
        h.app.glassworksRuntime.screen.wake(ScreenReason.shard("test"))
        assertEquals(listOf("dark", "light"), told)
        assertEquals(listOf(true, false), covers.map { it.first })
    }

    @Test fun thePhotosAndTheBlackDontUndoEachOther() = asleep { h ->
        val screen = h.app.glassworksRuntime.screen
        h.shardPage().setCovered(true)
        screen.wake(ScreenReason.shard("test"))
        assertEquals("the photos are still there", listOf(true to true), covers)
        h.shardPage().setCovered(false)
        assertEquals(listOf(true to true, false to false), covers)
        covers.clear()
        h.shardPage().setCovered(true)
        h.advance(25_000)
        assertTrue(screen.blackout)
        h.shardPage().setCovered(false)
        assertEquals("the black is still there", listOf(true to false), covers)
        screen.wake(ScreenReason.shard("test"))
        assertEquals(listOf(true to false, false to true), covers)
    }

    @Test fun thePageHearsOfTheLightOnceTheWakingFingerIsUp() = asleep { h ->
        h.touch(MotionEvent.ACTION_DOWN)
        assertTrue("awake", h.app.glassworksRuntime.screen.screenOn)
        assertEquals("the finger is still down", listOf("dark"), told)
        h.touch(MotionEvent.ACTION_UP)
        assertEquals(listOf("dark", "light"), told)
    }

    /** What comes back with the light can take the focus, and the key's release with it: its next press is one all the same. */
    @Test fun aKeyThatWokeItWorksAgainThoughItsReleaseWentElsewhere() = asleep { h ->
        val keys = ArrayList<Int>()
        val field = View(h.activity).apply { isFocusable = true; isFocusableInTouchMode = true; setOnKeyListener { _, _, ev -> keys += ev.action; true } }
        h.activity.addContentView(field, android.view.ViewGroup.LayoutParams(10, 10))
        h.advance(100)
        field.requestFocus()
        h.activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SPACE))
        assertTrue("awake", h.app.glassworksRuntime.screen.screenOn)
        assertEquals("the waking key does nothing else", emptyList<Int>(), keys)
        assertEquals(listOf("dark", "light"), told)
        for (a in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) h.activity.dispatchKeyEvent(KeyEvent(a, KeyEvent.KEYCODE_SPACE))
        assertEquals("its next press", listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP), keys)
    }

    /** A dialog that's back with the light has the focus, and asks the activity about its keys (#4119): the waking key's release is no press there. */
    @Test fun theWakingKeysReleaseIsNoPressInADialogThatsBack() = asleep { h ->
        h.activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
        assertEquals("the dialog is back", listOf("dark", "light"), told)
        assertTrue("its release", h.activity.takesDialogKey(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)))
        for (a in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) assertFalse("its next press", h.activity.takesDialogKey(KeyEvent(a, KeyEvent.KEYCODE_BACK)))
    }

    /** The page hears of the dark first, so no dialog is left to touch. One that got the touch all the same wakes the panel and does nothing else. */
    @Test fun aTouchInADialogUnderTheBlackOnlyWakesThePanel() = asleep { h ->
        fun inDialog(a: Int) = MotionEvent.obtain(0, 0, a, 200f, 200f, 0).let { e -> h.activity.takesDialogTouch(e).also { e.recycle(); h.advance(10) } }
        assertEquals(listOf(true, true), listOf(inDialog(MotionEvent.ACTION_DOWN), inDialog(MotionEvent.ACTION_UP)))
        assertTrue("awake", h.app.glassworksRuntime.screen.screenOn)
        assertEquals(listOf("dark", "light"), told)
        assertEquals("the next one is the dialog's", listOf(false, false), listOf(inDialog(MotionEvent.ACTION_DOWN), inDialog(MotionEvent.ACTION_UP)))
    }

    /** The release that does arrive, and the repeats before it, still do nothing. */
    @Test fun theWakingKeysOwnRepeatsAndReleaseDoNothing() = asleep { h ->
        val keys = ArrayList<Int>()
        val field = View(h.activity).apply { isFocusable = true; isFocusableInTouchMode = true; setOnKeyListener { _, _, ev -> keys += ev.action; true } }
        h.activity.addContentView(field, android.view.ViewGroup.LayoutParams(10, 10))
        h.advance(100)
        field.requestFocus()
        h.activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SPACE))
        h.activity.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SPACE, 1))
        h.activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SPACE))
        assertEquals(emptyList<Int>(), keys)
        assertFalse(h.app.glassworksRuntime.screen.blackout)
    }
}
