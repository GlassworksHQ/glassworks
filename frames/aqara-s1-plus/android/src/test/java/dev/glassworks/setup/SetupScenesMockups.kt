package dev.glassworks.setup

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.ViewGroup
import dev.glassworks.frame.Frame
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import dev.glassworks.ui.SetupLight
import java.io.File
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Every scene of the panel's setup (#1878), from "Let's get you online" to the dashboard, in each shape it has a layout
 * for. Made-up home and names. Skipped unless asked:
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*SetupScenesMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetupScenesMockups {
    @get:Rule val lightInPlace = LightInPlace()

    private val light = SetupLight.of("#fbbf6b", "#2dd4bf")

    @Before fun ready() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        Mockup.interFromSources()
    }

    @After fun reset() { RuntimeEnvironment.setFontScale(1f); SetupLight.now = SetupLight.BRAND }

    private fun shape(w: Int, h: Int, prefix: String, frame: (Context) -> Frame) = SetupScenes(w, h, frame) { name, s -> Mockup.save("$prefix-$name", s, w, h) }

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi") fun addS1() = shape(1440, 720, "s1") { TestFrames.s1() }.approval()
    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi") fun addSquare() = shape(480, 480, "480x480") { TestFrames.tablet(it) }.approval()
    @Test @Config(qualifiers = "w800dp-h1280dp-port-mdpi") fun addUpright() = shape(800, 1280, "800x1280") { TestFrames.tablet(it) }.approval()

    /** Finding Home Assistant alone, with every reason a typed address can fail for: English, then the longest. */
    private fun find(w: Int, h: Int, prefix: String, frame: (Context) -> Frame) {
        shape(w, h, prefix, frame).run { find(); found() }
        dev.glassworks.i18n.Language.setProfile("de")
        try { shape(w, h, "$prefix-de", frame).find() } finally { dev.glassworks.i18n.Language.setProfile(null) }
    }
    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi") fun findS1() = find(1440, 720, "s1") { TestFrames.s1() }
    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi") fun findSquare() = find(480, 480, "480x480") { TestFrames.tablet(it) }
    @Test @Config(qualifiers = "w360dp-h800dp-port-xhdpi") fun findPhone() = find(720, 1600, "phone") { TestFrames.phone(it) }
    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") fun findTablet() = find(1280, 800, "1280x800") { TestFrames.tablet(it) }

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi") fun s1() = shape(1440, 720, "s1") { TestFrames.s1() }.all()
    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") fun tablet() = shape(1280, 800, "1280x800") { TestFrames.tablet(it) }.all()
    @Test @Config(qualifiers = "w1024dp-h600dp-land-mdpi") fun small() = shape(1024, 600, "1024x600") { TestFrames.tablet(it) }.all()
    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi") fun square480() = shape(480, 480, "480x480") { TestFrames.tablet(it) }.all()
    @Test @Config(qualifiers = "w480dp-h408dp-land-mdpi") fun shellyX1i() = shape(480, 408, "480x408") { TestFrames.tablet(it) }.all()
    @Test @Config(qualifiers = "w480dp-h480dp-land-hdpi") fun square720() = shape(720, 720, "720x720") { TestFrames.tablet(it) }.all()
    @Test @Config(qualifiers = Mockup.PORTRAIT) fun nspanel() = shape(750, 1334, "750x1334") { TestFrames.tablet(it) }.all()
    @Test @Config(qualifiers = "w360dp-h800dp-port-xhdpi") fun phone() = shape(720, 1600, "phone") { TestFrames.phone(it) }.all()
    @Test @Config(qualifiers = "w800dp-h1280dp-port-mdpi") fun tabletUpright() = shape(800, 1280, "800x1280") { TestFrames.tablet(it) }.all()

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi") fun s1Large() { RuntimeEnvironment.setFontScale(2f); shape(1440, 720, "s1-200") { TestFrames.s1() }.all() }
    @Test @Config(qualifiers = "w360dp-h800dp-port-xhdpi") fun phoneLarge() { RuntimeEnvironment.setFontScale(2f); shape(720, 1600, "phone-200") { TestFrames.phone(it) }.all() }

    /** With the keyboard up, [over] px of it, and with letters twice as large: the back arrow keeps its corner. */
    private fun arrow(w: Int, h: Int, over: Int, prefix: String, frame: (Context) -> Frame) {
        SetupScenes(w, h, frame) { name, s ->
            if (name.substringBefore('-') !in listOf("02h", "02j", "03d", "03e")) return@SetupScenes
            s.covered = over
            Mockup.layout(s, w, h); Mockup.idle()
            Mockup.save("$prefix-typing-$name", s, w, h)
            s.covered = 0
            Mockup.layout(s, w, h); Mockup.idle()
        }.all()
        RuntimeEnvironment.setFontScale(2f)
        SetupScenes(w, h, frame) { name, s ->
            if (name.substringBefore('-') !in listOf("05", "07", "08", "10b", "12", "13")) return@SetupScenes
            // The test's window has other proportions than this screen, and what it held up in there is on its way out.
            SetupEyes.stage(s).previewAfter(1_500f)
            Mockup.save("$prefix-large-$name", s, w, h)
        }.all()
    }
    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi") fun arrow480() = arrow(480, 480, 240, "480x480") { TestFrames.tablet(it) }
    @Test @Config(qualifiers = "w480dp-h408dp-land-mdpi") fun arrow408() = arrow(480, 408, 200, "480x408") { TestFrames.tablet(it) }

    /** The palest home a theme makes: every word still has to be easy to read. */
    private fun pale(w: Int, h: Int, prefix: String, frame: (Context) -> Frame) = SetupScenes(w, h, frame, SetupContrastTest.PALE) { name, s ->
        if (name.take(2) in listOf("06", "07", "08", "09", "10", "11", "12", "13", "14")) Mockup.save("$prefix-pale-$name", s, w, h)
    }.all()
    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi") fun paleS1() = pale(1440, 720, "s1") { TestFrames.s1() }
    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi") fun pale480() = pale(480, 480, "480x480") { TestFrames.tablet(it) }
    @Test @Config(qualifiers = "w800dp-h1280dp-port-mdpi") fun paleUpright() = pale(800, 1280, "800x1280") { TestFrames.tablet(it) }

    /** The stack in three homes: the film's own three colors, the same with the middle the app works out, and Home Assistant's blue. */
    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun homes() {
        val film = SetupLight(0xFFFBBF6B.toInt(), 0xFFF08A5D.toInt(), 0xFF2DD4BF.toInt())
        for ((name, home) in listOf("film" to film, "app" to light!!, "blue" to SetupLight.of("#03a9f4", "#ff9800")!!)) {
            val a = Mockup.activity()
            val stage = SetupStage(a)
            val lamp = SetupLamp(a)
            val all = android.widget.FrameLayout(a).apply { lamp.into(this); addView(stage, ViewGroup.LayoutParams(-1, -1)) }
            a.setContentView(all)
            lamp.glass(1440f, 720f, stage.shape)
            stage.lamp = lamp
            stage.turnTo(home); lamp.lamp(home)
            fun save(what: String, scene: SetupStage.Scene) {
                stage.preview(scene); stage.previewAfter(3_500f)
                Mockup.idle(); Mockup.layout(all)
                val b = Bitmap.createBitmap(1440, 720, Bitmap.Config.ARGB_8888).also { all.draw(Canvas(it)) }
                File(Mockup.dir!!, "home-$name-$what.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            save("1-you", SetupStage.Scene(plates = 2, camera = SetupStage.Camera.BIG))
            save("2-dashboard", SetupStage.Scene(plates = 2, held = SetupStage.Held.Dashboard(DashboardSketch(a).of("Home", MadeUp.TABLET), "Home")))
            save("3-all", SetupStage.Scene(plates = 3, camera = SetupStage.Camera.END))
        }
    }

    /** German is the longest of the languages setup speaks, nearly everywhere. */
    private fun german(w: Int, h: Int, prefix: String, frame: (Context) -> Frame) {
        dev.glassworks.i18n.Language.setProfile("de")
        try { shape(w, h, prefix, frame).all() } finally { dev.glassworks.i18n.Language.setProfile(null) }
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi") fun s1German() = german(1440, 720, "s1-de") { TestFrames.s1() }
    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi") fun square480German() = german(480, 480, "480x480-de") { TestFrames.tablet(it) }

    /** What moves, stopped at each moment: the code comes up, you're in, and the last plate opens into the dashboard. */
    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun moving() {
        val shot = Mockup.dir!!.let { File(it, "page.png") }.takeIf { it.exists() }?.let { android.graphics.BitmapFactory.decodeFile(it.path) }
        val a = Mockup.activity()
        val stage = SetupStage(a)
        val lamp = SetupLamp(a)
        val all = android.widget.FrameLayout(a).apply { lamp.into(this); addView(stage, ViewGroup.LayoutParams(-1, -1)) }
        a.setContentView(all)
        lamp.glass(1440f, 720f, stage.shape)
        stage.lamp = lamp
        Mockup.idle()
        fun save(name: String, ms: Int) {
            Mockup.idle()
            Mockup.layout(all)
            val b = Bitmap.createBitmap(1440, 720, Bitmap.Config.ARGB_8888)
            all.draw(Canvas(b))
            File(Mockup.dir!!, "$name-${ms.toString().padStart(4, '0')}.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        fun play(name: String, scene: SetupStage.Scene, vararg at: Int) {
            stage.preview(scene)
            var was = 0
            for (ms in at) { stage.previewAfter((ms - was).toFloat()); was = ms; save(name, ms) }
        }
        val names = listOf("Harbour House", "Alex")
        stage.preview(SetupStage.Scene())
        play("move-1-looking", SetupStage.Scene(seeks = true), 400, 900, 1_600, 2_400)
        play("move-2-found", SetupStage.Scene(plates = 1, names = names, camera = SetupStage.Camera.BIG), 200, 450, 620, 900, 2_000)
        val code = SetupStage.Held.Code(dev.glassworks.ui.QrCode.plate("http://192.0.2.10:8099/signin", 342))
        play("move-3-code", SetupStage.Scene(plates = 1, names = names, held = code), 200, 400, 600, 800, 1_100, 1_800)
        light?.let { stage.previewTurn(it); lamp.lamp(it) }
        play("move-4-you", SetupStage.Scene(plates = 2, names = names, camera = SetupStage.Camera.BIG), 200, 400, 600, 800, 1_000, 2_400)
        stage.tiles(listOf(dev.glassworks.ui.LineIcon.MIC, dev.glassworks.ui.LineIcon.PLAY, dev.glassworks.ui.LineIcon.BLUETOOTH))
        stage.turnOn(booleanArrayOf(true, true, false))
        play("move-5-tiles", SetupStage.Scene(plates = 2, names = names), 900)
        val home = SetupStage.Held.Dashboard(DashboardSketch(a).of("Home", MadeUp.TABLET), "Home")
        play("move-6-dashboard", SetupStage.Scene(plates = 2, names = names, held = home), 600, 1_800)
        play("move-7-another", SetupStage.Scene(plates = 2, names = names, held = SetupStage.Held.Dashboard(DashboardSketch(a).of("Kitchen", MadeUp.TABLET), "Kitchen")), 150, 300, 450, 700)
        play("move-8-all", SetupStage.Scene(plates = 3, names = names, camera = SetupStage.Camera.END), 300, 600, 900, 1_200, 2_600)
        stage.previewUnfold(shot)
        var was = 0
        for (ms in listOf(200, 400, 550, 700, 850, 1_060)) { stage.previewAfter((ms - was).toFloat()); was = ms; save("move-9-opens", ms) }
    }
}
