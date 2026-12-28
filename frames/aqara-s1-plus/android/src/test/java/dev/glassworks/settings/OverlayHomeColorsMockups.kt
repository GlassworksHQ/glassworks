/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.app.Application
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.KioskPrefs
import dev.glassworks.TimerBoard
import dev.glassworks.TimerOverlay
import dev.glassworks.i18n.Language
import dev.glassworks.manage.ManageFixture
import dev.glassworks.manage.text
import dev.glassworks.pane.LocalRelay
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsPlace
import dev.glassworks.radio.FixedReadout
import dev.glassworks.radio.radioDefinition
import dev.glassworks.relays.OfflineClock
import dev.glassworks.relays.OfflineRelayScreen
import dev.glassworks.relays.OfflineStatus
import dev.glassworks.setup.ShardsNote
import dev.glassworks.testing.FreshFrames
import dev.glassworks.theme.Themes
import dev.glassworks.ui.LampLight
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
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
import java.io.File

/**
 * Before/after mockups for Overlays part A (home colors by default over a dashboard, Glassworks kept on own screens):
 * plain HA dark & light, colorful, and gray homes at 1440x720, 480x480, and 800x1280 upright, separate shards note,
 * Appearance on the panel (1440x720 and 480x480) and Manage with Home Assistant picked vs Dusk picked, German, and
 * own screens (offline, settings, Manage) before and after with nothing saved.
 *
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*OverlayHomeColorsMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OverlayHomeColorsMockups {
    @get:Rule val frames = FreshFrames()
    @get:Rule val lightInPlace = LightInPlace()

    private val app get() = RuntimeEnvironment.getApplication()
    private val sp get() = app.getSharedPreferences("kiosk", 0)

    private val haDark = Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), 0xff111111.toInt())
    private val haLight = Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), 0xfffafafa.toInt())
    private val lake = Themes.Palette(0xfff5ae5c.toInt(), 0xfff5ae5c.toInt(), 0xff08161e.toInt())
    private val grayHome = Themes.Palette(0xffe4e4e7.toInt(), 0xffa1a1aa.toInt(), 0xff101012.toInt())

    @Before fun setUp() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        Mockup.interFromSources()
        sp.edit().clear().commit()
        TimerBoard.reset()
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
    }

    @After fun tearDown() {
        TimerBoard.reset()
        Language.reset()
        sp.edit().clear().commit()
    }

    /** A stand-in dashboard painted in the home's own ground, card tone and primary accent. */
    private fun dashboard(a: android.app.Activity, p: Themes.Palette, cols: Int): View {
        val dp = a.resources.displayMetrics.density
        val card = if (p.darkGround) Themes.mix(p.ground, Color.WHITE, 0.08f) else Color.WHITE
        val border = if (p.darkGround) Themes.mix(p.ground, Color.WHITE, 0.16f) else Themes.mix(p.ground, Color.BLACK, 0.12f)
        return LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(p.ground)
            setPadding((18 * dp).toInt(), (18 * dp).toInt(), (18 * dp).toInt(), 0)
            repeat(6) { row ->
                addView(LinearLayout(a).apply {
                    repeat(cols) { c ->
                        addView(View(a).apply {
                            background = GradientDrawable().apply {
                                cornerRadius = 14 * dp
                                setColor(if (row == 0 && c == 0) Themes.mix(card, p.a, 0.22f) else card)
                                setStroke(dp.toInt().coerceAtLeast(1), border)
                            }
                        }, LinearLayout.LayoutParams(0, (86 * dp).toInt(), 1f).apply { if (c > 0) leftMargin = (12 * dp).toInt() })
                    }
                }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (12 * dp).toInt() })
            }
        }
    }

    /** Renders running timers cleanly over [dash] (no shards note stacked on top). */
    private fun renderTimersScene(name: String, dash: Themes.Palette, before: Boolean, w: Int, h: Int, cols: Int, lang: String = "en") {
        Language.setProfile(lang)
        sp.edit().clear().commit()
        val prefs = KioskPrefs(app)
        prefs.haColors = dash
        if (before) prefs.overlayTheme = "glassworks/dark" // what origin/main did when nothing was saved

        val a = Mockup.activity()
        val root = FrameLayout(a)
        root.addView(dashboard(a, dash, cols), FrameLayout.LayoutParams(-1, -1))

        val timers = TimerOverlay(a)
        root.addView(timers, timers.layoutParams())

        a.setContentView(root, FrameLayout.LayoutParams(-1, -1))
        TimerBoard.update(listOf(
            TimerBoard.Entry("p", if (lang == "de") "Nudeln" else "Pasta", 600, 491, true),
            TimerBoard.Entry("e", if (lang == "de") "Eier" else "Eggs", 420, 220, true),
        ))
        timers.refresh()
        Mockup.idle()
        Mockup.save(name, root, w, h)
        TimerBoard.reset()
        Language.reset()
    }

    /** Renders ShardsNote by itself over [dash] so neither overlay obscures the other. */
    private fun renderShardsNoteScene(name: String, dash: Themes.Palette, w: Int, h: Int, cols: Int, lang: String = "en") {
        Language.setProfile(lang)
        sp.edit().clear().commit()
        val prefs = KioskPrefs(app)
        prefs.haColors = dash

        val a = Mockup.activity()
        val root = FrameLayout(a)
        root.addView(dashboard(a, dash, cols), FrameLayout.LayoutParams(-1, -1))

        val note = ShardsNote(a)
        root.addView(note, FrameLayout.LayoutParams(-1, -1))

        a.setContentView(root, FrameLayout.LayoutParams(-1, -1))
        note.show(ShardsNote.Says(
            if (lang == "de") "Intercom ist bereit" else "Intercom is ready",
            if (lang == "de") "Startet nach dem nächsten Neustart." else "Starts the next time the app restarts.",
            emptyList(), restart = true,
        ))
        Mockup.idle()
        Mockup.save(name, root, w, h)
        Language.reset()
    }

    /** Renders Appearance on the panel and optionally writes Manage Appearance HTML. */
    private fun renderAppearance(
        name: String,
        dash: Themes.Palette,
        pick: String? = null,
        w: Int = Mockup.W,
        h: Int = Mockup.H,
        lang: String = "en",
        writeManage: Boolean = true,
    ) {
        Language.setProfile(lang)
        sp.edit().clear().commit()
        val prefs = KioskPrefs(app)
        prefs.haColors = dash
        if (pick != null) prefs.overlayTheme = pick

        val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
        val radio = radioDefinition(app, FixedReadout(null, running = false))
        o.theme = { prefs.ownTheme }
        o.show(MenuFixture.model(app, radio, panes = listOf(radio)))
        o.previewSection(CoreSettings.APPEARANCE)
        Mockup.idle()
        Mockup.save("appearance-$name", o, w, h)

        if (writeManage) {
            val section = CoreSettings(
                prefs, "1.0.0", status = { "" }, deviceSettings = null,
                licences = SettingsItem.Link(CoreSettings.LICENCES_TITLE, "") {}, hardware = MenuFixture.S1_HARDWARE,
            ).sections().getValue(SettingsPlace.APPEARANCE)
            val f = ManageFixture()
            f.statusFn = { f.status.copy(sections = listOf(section), theme = prefs.ownTheme) }
            val b = f.Browser().also { it.signInWithHa() }
            val html = b.get("/${CoreSettings.APPEARANCE}").text()
            File(File(Mockup.dir!!, "manage").apply { mkdirs() }, "appearance-$name.html").writeText(html)
        }
        Language.reset()
    }

    @Test fun wide1440x720() {
        // Plain HA dark & light, colorful (Lake House), and gray homes: timers cleanly visible without stacked notes.
        renderTimersScene("1440-ha-dark-before", haDark, before = true, w = Mockup.W, h = Mockup.H, cols = 4)
        renderTimersScene("1440-ha-dark-after", haDark, before = false, w = Mockup.W, h = Mockup.H, cols = 4)
        renderTimersScene("1440-ha-light-before", haLight, before = true, w = Mockup.W, h = Mockup.H, cols = 4)
        renderTimersScene("1440-ha-light-after", haLight, before = false, w = Mockup.W, h = Mockup.H, cols = 4)
        renderTimersScene("1440-colorful-before", lake, before = true, w = Mockup.W, h = Mockup.H, cols = 4)
        renderTimersScene("1440-colorful-after", lake, before = false, w = Mockup.W, h = Mockup.H, cols = 4)
        renderTimersScene("1440-gray-after", grayHome, before = false, w = Mockup.W, h = Mockup.H, cols = 4)
        renderTimersScene("1440-ha-light-de-after", haLight, before = false, w = Mockup.W, h = Mockup.H, cols = 4, lang = "de")

        // Separate ShardsNote picture on a light home.
        renderShardsNoteScene("1440-shards-note-light-after", haLight, w = Mockup.W, h = Mockup.H, cols = 4)

        // Appearance on panel (1440x720) and Manage: Home Assistant picked vs Dusk picked, plus German.
        renderAppearance("1440-ha", haDark, pick = null)
        renderAppearance("1440-dusk", haDark, pick = "dusk/dark")
        renderAppearance("1440-ha-de", haDark, pick = null, lang = "de")

        // Own screens (offline, settings, Manage overview) with nothing saved + colorful home: before (Glassworks) vs after (ownTheme).
        sp.edit().clear().commit()
        val prefs = KioskPrefs(app)
        prefs.haColors = lake
        for ((tag, theme) in listOf("before" to Themes.GLASSWORKS, "after" to prefs.ownTheme)) {
            val a = Mockup.activity()
            val offline = OfflineRelayScreen(
                a, { 0L }, { OfflineStatus() },
                OfflineClock({ 1_700_000_000_000L }, { 1_700_000_000_000L - 60_000L }),
                { LampLight.of(theme) },
            ) { _, _, done -> done(true) }
            a.setContentView(offline, FrameLayout.LayoutParams(-1, -1))
            offline.show(true, listOf(
                LocalRelay(1, { true }, {}, { "Kitchen" }),
                LocalRelay(2, { false }, {}, { "Hallway" }),
                LocalRelay(3, { false }, {}, { "Porch" }),
            ))
            Mockup.idle()
            Mockup.save("own-offline-$tag", offline)

            val settings = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
            val radio = radioDefinition(app, FixedReadout(null, running = false))
            settings.theme = { theme }
            settings.show(MenuFixture.model(app, radio, panes = listOf(radio)))
            settings.previewSection(CoreSettings.SCREEN)
            Mockup.idle()
            Mockup.save("own-settings-screen-$tag", settings)

            val f = ManageFixture()
            f.statusFn = { f.status.copy(theme = theme) }
            val b = f.Browser().also { it.signInWithHa() }
            File(File(Mockup.dir!!, "manage").apply { mkdirs() }, "own-overview-$tag.html").writeText(b.get("/").text())
        }
    }

    @Config(qualifiers = "w480dp-h480dp-mdpi")
    @Test fun square480x480() {
        renderTimersScene("480-ha-light-before", haLight, before = true, w = 480, h = 480, cols = 2)
        renderTimersScene("480-ha-light-after", haLight, before = false, w = 480, h = 480, cols = 2)
        renderTimersScene("480-colorful-after", lake, before = false, w = 480, h = 480, cols = 2)
        renderAppearance("480-ha", haDark, pick = null, w = 480, h = 480, writeManage = false)
        renderAppearance("480-dusk", haDark, pick = "dusk/dark", w = 480, h = 480, writeManage = false)
    }

    @Config(qualifiers = "w800dp-h1280dp-port-mdpi")
    @Test fun upright800x1280() {
        renderTimersScene("upright-colorful-before", lake, before = true, w = 800, h = 1280, cols = 2)
        renderTimersScene("upright-colorful-after", lake, before = false, w = 800, h = 1280, cols = 2)
        renderTimersScene("upright-ha-light-after", haLight, before = false, w = 800, h = 1280, cols = 2)
    }
}
