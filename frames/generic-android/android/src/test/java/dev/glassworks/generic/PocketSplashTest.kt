/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.generic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.HaAuth
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.generic_android.R
import dev.glassworks.glassworksRuntime
import dev.glassworks.pocket.PocketActivity
import dev.glassworks.pocket.PocketMode
import java.io.File
import java.time.Duration
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/**
 * Android's launch splash shows drawable/pocket_splash, 288 dp in the middle of the window, and Pocket's loading screen
 * goes on from it (#1878): its first picture is the same one, so nothing jumps as the splash goes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    qualifiers = "w360dp-h767dp-xhdpi",
    application = GenericApp::class,
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
    ],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PocketSplashTest {
    private val app = RuntimeEnvironment.getApplication() as GenericApp
    private val handler = Thread.getDefaultUncaughtExceptionHandler()

    @Before fun setUp() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        GeckoShadows.reset()
        HaAuth.init(app)
        HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(HaAuth, KioskPrefs(app))
    }

    @After fun tearDown() {
        ShadowChoreographer.setPaused(false)
        Thread.setDefaultUncaughtExceptionHandler(handler)
    }

    private fun pass(ms: Long) = repeat((ms / 16).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

    @Test fun theFirstPictureIsTheSplashs() {
        KioskPrefs(app).urlSetting = "http://192.0.2.10:8123/"
        assertTrue(PocketMode.choose(app, app.glassworksRuntime, pocket = true))
        KioskPrefs(app).vitroEnabled = false
        val c = Robolectric.buildActivity(PocketActivity::class.java).setup()
        pass(80)
        val window = c.get().window.decorView
        val loading = views(window).single { it.javaClass.simpleName == "PocketLoading" }
        fun picture() = Bitmap.createBitmap(loading.width, loading.height, Bitmap.Config.ARGB_8888).also { loading.draw(Canvas(it)) }

        val first = picture()
        val place = IntArray(2).also(loading::getLocationInWindow)
        val splash = Bitmap.createBitmap(loading.width, loading.height, Bitmap.Config.ARGB_8888)
        Canvas(splash).run {
            drawColor(Color.parseColor("#0A0B0F"))
            translate(window.width / 2f - place[0], window.height / 2f - place[1])
            val half = (144 * app.resources.displayMetrics.density).toInt()
            app.getDrawable(R.drawable.pocket_splash)!!.apply { setBounds(-half, -half, half, half) }.draw(this)
        }
        System.getProperty("s1.mockupDir")?.let { dir ->
            File(dir).mkdirs()
            for ((name, b) in listOf("splash" to splash, "first" to first)) File(dir, "pocket-$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        var sum = 0L
        var most = 0
        for (y in 0 until first.height) for (x in 0 until first.width) {
            val a = first.getPixel(x, y)
            val b = splash.getPixel(x, y)
            val d = maxOf(abs(Color.red(a) - Color.red(b)), abs(Color.green(a) - Color.green(b)), abs(Color.blue(a) - Color.blue(b)))
            sum += d
            most = maxOf(most, d)
        }
        assertEquals("on average, of 255", 0.0, sum.toDouble() / (first.width * first.height), 0.05)
        assertTrue("$most of 255 at an edge", most < 40)

        pass(1_200)
        assertTrue("with no splash to go, it starts by itself", !picture().sameAs(first))
        c.pause().stop().destroy()
    }

    private fun views(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } } ?: emptyList())
}
