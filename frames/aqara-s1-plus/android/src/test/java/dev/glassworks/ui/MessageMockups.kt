package dev.glassworks.ui

import android.app.Application
import android.provider.Settings
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.KioskPrefs
import dev.glassworks.TimerBoard
import dev.glassworks.TimerOverlay
import dev.glassworks.edge.EdgeLights
import dev.glassworks.halo.HaloMockups
import dev.glassworks.i18n.Catalog
import dev.glassworks.i18n.Language
import dev.glassworks.settings.CoreSettings
import dev.glassworks.speaker.MusicHub
import dev.glassworks.speaker.MusicNow
import dev.glassworks.speaker.MusicOverlay
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.junit.Rule

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = Mockup.LANDSCAPE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MessageMockups {
    @get:Rule val light = LightInPlace()
    private fun scale(value: Float) {
        Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, value)
    }

    @Before fun setup() {
        assumeTrue(Mockup.dir != null)
        Mockup.interFromSources()
        scale(0f)
    }

    @After fun reset() {
        TimerBoard.reset()
        scale(1f)
        Language.reset()
    }

    @Test fun dark() = shots("dark", "glassworks/dark", 1440, 720)

    @Test @Config(qualifiers = "de-rDE-w480dp-h480dp-mdpi")
    fun light() {
        Language.setProfile("de")
        shots("light", "glassworks/light", 480, 480)
    }

    @Test @Config(qualifiers = Mockup.PORTRAIT)
    fun colorful() = shots("color", "aurora/dark", 720, 1440)

    private fun shots(name: String, theme: String, w: Int, h: Int) {
        val a = Mockup.activity()
        val prefs = KioskPrefs(a).apply { overlayTheme = theme }
        val root = FrameLayout(a)
        a.setContentView(root)
        val lights = EdgeLights(a)
        root.addView(HaloMockups.Dashboard(a, name != "light", name == "color"))
        root.addView(lights)
        TimerBoard.update(listOf(TimerBoard.Entry("p", "Pasta", 600, 492, true)))
        val timers = TimerOverlay(a).apply { edgeLights = lights }
        root.addView(timers)
        val hub = MusicHub()
        hub.attach { MusicNow(MusicNow.Source.AIRPLAY, true, title = "Low Tide", artist = "Juniper Avenue") }
        val music = MusicOverlay(a, hub)
        music.lights = lights
        music.theme = { prefs.overlayPick }
        music.enabled = { true }
        root.addView(music)
        Mockup.layout(root, w, h)
        timers.refresh()
        music.refresh()
        Mockup.idle()
        Mockup.layout(root, w, h)
        val panel = Catalog("panel")
        val messages = listOf(
            "muted" to panel("assist.muted"),
            "device" to Catalog("settings")("settings.device.unavailable"),
            "wifi" to panel("panel.no_wifi_settings"),
            "forget" to panel("panel.wifi_settings_forget"),
            "vitro" to CoreSettings.VITRO_OFF_NOTICE,
        )
        for ((key, words) in messages) {
            a.panelMessage(words)
            Mockup.layout(root, w, h)
            root.viewTreeObserver.dispatchOnPreDraw()
            val message = root.getChildAt(root.childCount - 1) as TextView
            Mockup.assertFullText(message)
            if (key == "muted") check(message.height == (46 * a.resources.displayMetrics.density).toInt())
            Mockup.save("$name-$key", root, w, h)
            root.removeView(message)
        }
        // The prompt is internal to the Assist module. Exercise it here alongside the real timer and music panes.
        val prompt = Class.forName("dev.glassworks.assist.AssistPrompt").getDeclaredConstructor().newInstance()
        prompt.javaClass.methods.single { it.name == "open" }.invoke(prompt, a, false, { true }, {}, { true })
        val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        Mockup.layout(root, w, h)
        val decor = dialog.findViewById<FrameLayout>(android.R.id.content)!!
        Mockup.layout(decor, w, h)
        for (id in listOf(android.R.id.button1, android.R.id.button2, android.R.id.button3)) {
            val button = dialog.findViewById<TextView>(id)!!
            Mockup.assertFullText(button)
            check(button.height >= (44 * a.resources.displayMetrics.density).toInt())
        }
        val b = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(b)
        root.draw(c)
        decor.draw(c)
        java.io.File(Mockup.dir!!, "$name-assist.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        dialog.dismiss()
    }
}
