package dev.glassworks.setup

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.frame.Frame
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import dev.glassworks.welcome.WelcomeScene
import java.time.Duration
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/**
 * "Welcome to Glassworks" (#1878), stopped every 40 ms of its way in, in each shape. Skipped unless asked:
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*WelcomeMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WelcomeMockups {
    @get:Rule val lightInPlace = LightInPlace()

    @Before fun ready() { assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null); Mockup.interFromSources() }
    @After fun reset() {
        RuntimeEnvironment.setFontScale(1f)
        ShadowChoreographer.setPaused(false)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(1))
    }

    private fun play(w: Int, h: Int, name: String, every: Int = 40, frame: (Context) -> Frame) {
        val a = Mockup.activity()
        val s = SetupOverlay(a, frame(a))
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        s.welcome()
        s.render(SetupOverlay.Model(step = SetupFlow.WIFI, done = emptySet(), wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.NOT_CONNECTED), haUrl = null, haSource = "", panelIp = null, signedIn = false, preview = true))
        Mockup.idle()
        Mockup.layout(s, w, h)
        val scene = SetupEyes.views(s).filterIsInstance<WelcomeScene>().single()
        for (ms in 0..WelcomeScene.IN_MS.toInt() step every) {
            scene.previewAt(ms.toFloat())
            Mockup.save("welcome-$name-${ms.toString().padStart(4, '0')}", s, w, h)
        }
    }

    /** Real-time frames of the plain welcome after a prior step had aimed the lamp, with the boot screen's stack. */
    private fun plainFrames(w: Int, h: Int, name: String, withBoot: Boolean = true, frame: (Context) -> Frame) {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val a = Mockup.activity()
        val host = FrameLayout(a)
        val loading = LoadingOverlay(a).apply { show(LoadingOverlay.State.Connecting("Starting up", "")); hold() }
        val s = SetupOverlay(a, frame(a))
        if (withBoot) s.boot = { loading.bootLook() }
        host.addView(loading, FrameLayout.LayoutParams(w, h))
        host.addView(s, FrameLayout.LayoutParams(w, h))
        a.setContentView(host, ViewGroup.LayoutParams(w, h))
        val m = SetupOverlay.Model(step = SetupFlow.WIFI, done = emptySet(), wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.NOT_CONNECTED), haUrl = null, haSource = "", panelIp = null, signedIn = false, preview = true)
        // First settle on a step (leaving the overlay opaque and the lamp aimed for that step), then start welcome.
        s.render(m)
        Mockup.layout(host, w, h)
        repeat(25) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
        Mockup.layout(host, w, h)
        if (withBoot) loading.draw(Canvas(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)))
        s.welcome()
        s.render(m)
        Mockup.layout(host, w, h)
        val stops = listOf("00-first" to 0L, "01-200ms" to 200L, "02-middle" to 1_100L, "03-end" to 3_600L)
        var elapsed = 0L
        for ((tag, target) in stops) {
            while (elapsed < target) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                elapsed += 16L
            }
            Mockup.save("plain-$name-$tag", s, w, h)
        }
    }

    @Test @Config(qualifiers = "w1024dp-h600dp-land-mdpi") fun plain1024() = plainFrames(1024, 600, "1024x600") { TestFrames.tablet(it) }
    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi") fun plainS1() = plainFrames(1440, 720, "1440x720") { TestFrames.s1() }
    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi") fun plainSquare480() = plainFrames(480, 480, "480x480") { TestFrames.tablet(it) }
    @Test @Config(qualifiers = "w800dp-h1280dp-port-mdpi") fun plainUpright() = plainFrames(800, 1280, "800x1280") { TestFrames.tablet(it) }
    @Test @Config(qualifiers = "w360dp-h800dp-port-xhdpi") fun plainPhone() = plainFrames(720, 1600, "phone", withBoot = false) { TestFrames.phone(it) }

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi") fun s1() = play(1440, 720, "s1") { TestFrames.s1() }
    @Test @Config(qualifiers = "w480dp-h480dp-land-hdpi") fun square() = play(720, 720, "square") { TestFrames.tablet(it) }
    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi") fun square480() = play(480, 480, "square480") { TestFrames.tablet(it) }
    @Test @Config(qualifiers = "w360dp-h800dp-port-xhdpi") fun phone() = play(720, 1600, "phone") { TestFrames.phone(it) }
    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") fun tablet() = play(1280, 800, "tablet", every = 400) { TestFrames.tablet(it) }
    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi") fun square480Large() { RuntimeEnvironment.setFontScale(2f); play(480, 480, "square480-200", every = 750) { TestFrames.tablet(it) } }
    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi") fun s1Large() { RuntimeEnvironment.setFontScale(2f); play(1440, 720, "s1-200", every = 750) { TestFrames.s1() } }
    @Test @Config(qualifiers = "w360dp-h800dp-port-xhdpi") fun phoneLarge() { RuntimeEnvironment.setFontScale(2f); play(720, 1600, "phone-200", every = 750) { TestFrames.phone(it) } }
}
