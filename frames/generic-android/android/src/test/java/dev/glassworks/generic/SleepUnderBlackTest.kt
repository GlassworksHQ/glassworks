/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.generic

import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import dev.glassworks.MainActivity
import dev.glassworks.engine.Page
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.glassworksRuntime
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
import org.robolectric.annotation.Config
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

    @Before fun mirror() {
        ShadowSystemProperties.override("ro.board.platform", "msm8916")
        ShadowSystemProperties.override("ro.bootimage.build.fingerprint", "mirror/mirror/msm8916_64:6.0.1/IFC-6309-2.0-MIR.S22Q401/2:user/test-keys")
    }

    @After fun reset() = ShadowSystemProperties.reset()

    /** The activity's page, noting what it's told of the dark. */
    private fun listen(h: GeckoPinHarness) {
        val field = MainActivity::class.java.getDeclaredField("page").apply { isAccessible = true }
        val real = field.get(h.activity) as Page
        field.set(h.activity, Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Page::class.java)) { _, m, args ->
            if (m.name == "setDark") { told += if (args[0] == true) "dark" else "light"; null } else MethodHandles.publicLookup().unreflect(m).bindTo(real).invokeWithArguments(args.orEmpty().toList())
        })
    }

    private fun asleep(run: (GeckoPinHarness) -> Unit) = GeckoPinHarness(prefs = { it.idleOffSec = 20; it.screenMode = "presence"; it.urlSetting = "https://192.0.2.10:8123/lovelace/0"; it.haSeen = true }).use { h ->
        h.progress.onPageStart(h.session, "https://192.0.2.10:8123/lovelace/0")
        h.progress.onPageStop(h.session, true)
        h.send(h.connect("https://192.0.2.10:8123/lovelace/0"), org.json.JSONObject("""{"type":"ready","why":"frontend"}"""), replies = 0)
        listen(h)
        h.advance(25_000)
        assertTrue("asleep under black", h.app.glassworksRuntime.screen.blackout)
        assertEquals(listOf("dark"), told)
        run(h)
    }

    private fun GeckoPinHarness.touch(action: Int) = MotionEvent.obtain(0, 0, action, 200f, 200f, 0).let { activity.dispatchTouchEvent(it); it.recycle(); advance(10) }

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
