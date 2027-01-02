/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.app.Application
import dev.glassworks.KioskPrefs
import dev.glassworks.manage.ManageFixture
import dev.glassworks.manage.text
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsPlace
import dev.glassworks.pane.SettingsSection
import dev.glassworks.theme.Themes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.junit.Rule
import dev.glassworks.ui.LightInPlace

/**
 * #691: the Appearance page, the same settings on the panel and on the Manage page. There, one card per theme with a light and a
 * dark orb; on the panel, a lamp per theme (#4449). A pick is saved as `<theme>/<variant>`, Glassworks dark by default, and a factory reset clears it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class AppearanceTest {
    @get:Rule val lightInPlace = LightInPlace()
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var prefs: KioskPrefs
    private var changed = 0

    @Before fun clean() {
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        prefs = KioskPrefs(app)
    }

    private fun section(): SettingsSection = CoreSettings(
        prefs, "1.0.0", status = { "" }, deviceSettings = null,
        licences = SettingsItem.Link(CoreSettings.LICENCES_TITLE, "") {}, hardware = MenuFixture.S1_HARDWARE,
        live = CoreSettings.Live(theme = { changed++ }),
    ).sections().getValue(SettingsPlace.APPEARANCE)

    private fun picker(s: SettingsSection): SettingsItem.Choice =
        SettingsChange.find(s, "${CoreSettings.THEME_TITLE}/${CoreSettings.THEME_TITLE}") as SettingsItem.Choice

    @Test fun thePageHasTheThemePickerWithFiveThemesHomeAssistantAndCustomLightAndDark() {
        val s = section()
        assertEquals(CoreSettings.APPEARANCE, s.id)
        assertEquals("Appearance", s.title)
        val c = picker(s)
        assertEquals(Themes.HA_PICK, c.value())
        val swatches = c.options().map { c.swatch!!(it.first) }
        // Custom and Home Assistant are always lamps: Glassworks' colors for Custom until picked, neutral gray for HA until colors arrive.
        assertEquals(listOf("Glassworks", "Aurora", "Dusk", "Dune", "Graphite", "Home Assistant", "Custom"), swatches.map { it.group }.distinct())
        assertEquals(7, swatches.count { it.dark })
        assertEquals(Themes.GLASSWORKS.dark.a, c.swatch!!("custom/dark").a)
        assertEquals(listOf(CoreSettings.HA_THEME_NOTE), swatches.map { it.note }.filter { it.isNotEmpty() }.distinct())
    }

    @Test fun aPickIsSavedAndTheOverlaysAreTold() {
        val c = picker(section())
        var why: String? = "not called"
        SettingsChange.change(c, "dusk/light") { why = it }
        assertEquals(null, why)
        assertEquals("dusk/light", prefs.overlayTheme)
        assertEquals("dusk/light", c.value())
        assertEquals(1, changed)
        assertEquals("Dusk, light", SettingsChange.shown(c))
        // An id no theme has never gets to the save.
        SettingsChange.change(c, "ember/dark") { why = it }
        assertTrue(why != null)
        assertEquals("dusk/light", prefs.overlayTheme)
    }

    @Test fun aSavedCustomThemeIsOneMoreCardAndShowsAsPicked() {
        val custom = dev.glassworks.theme.Themes.custom(
            dev.glassworks.theme.Themes.Palette(0xffff5722.toInt(), 0xff00bcd4.toInt(), 0xff101418.toInt()),
            dev.glassworks.theme.Themes.Palette(0xffbf360c.toInt(), 0xff006064.toInt(), 0xfff5f5f5.toInt()),
        )
        prefs.customTheme = custom
        prefs.overlayTheme = "custom/light"
        val c = picker(section())
        assertEquals("custom/light", c.value())
        assertEquals(13, c.options().size)
        val s = c.swatch!!("custom/light")
        assertEquals("Custom", s.group)
        assertEquals(0xffbf360c.toInt(), s.a)
        assertEquals(custom.light, prefs.overlayPick.palette)
    }

    @Test fun oldSavedAssistLookPreferenceIsIgnoredWithoutError() {
        app.getSharedPreferences("kiosk", 0).edit().putString("assist_look", "orb").commit()
        val s = section()
        assertEquals(null, SettingsChange.find(s, "Assist"))
        assertEquals(Themes.HA_PICK, KioskPrefs(app).overlayTheme)
    }

    @Test fun anUnknownSavedThemeReadsAsTheDefaultAndAResetClearsIt() {
        app.getSharedPreferences("kiosk", 0).edit().putString("overlay_theme", "neon/dark").commit()
        assertEquals("glassworks/dark", KioskPrefs(app).overlayTheme)
        prefs.overlayTheme = "aurora/light"
        assertFalse(KioskPrefs.keptByReset("overlay_theme"))
        assertTrue(prefs.resetSettings())
        assertEquals(Themes.HA_PICK, KioskPrefs(app).overlayTheme)
        assertFalse(app.getSharedPreferences("kiosk", 0).contains("overlay_theme"))
    }

    @Test fun theManagePageHasTheSameLampsAndAPickChangesIt() {
        val s = section()
        val f = ManageFixture()
        f.statusFn = { f.status.copy(sections = listOf(s)) }
        val b = f.Browser().also { it.signInWithHa() }
        val page = b.get("/${CoreSettings.APPEARANCE}").text()
        assertEquals("a lamp each", 7, Regex("""<button class="th[ "]""").findAll(page).count())
        assertEquals("only the picked one lit", 1, Regex("""<i class="lamp">""").findAll(page).count())
        assertTrue("Match Home Assistant is chosen by default", page.contains("""<button class="th on" type="submit" name="value" value="${Themes.HA_PICK}" aria-pressed="true" aria-label="Home Assistant, light or dark as Home Assistant is""""))
        assertTrue("Glassworks can be picked explicitly", page.contains("""value="glassworks/dark" aria-pressed="false""""))
        assertTrue("another keeps the dark that's picked", page.contains("""value="dune/dark" aria-pressed="false""""))
        assertTrue(page.contains(CoreSettings.THEME_NOTE))
        assertFalse("viewing Manage Appearance never writes overlay_theme", app.getSharedPreferences("kiosk", 0).contains("overlay_theme"))
        val r = b.post("/settings", mapOf("csrf" to b.csrf(), "section" to CoreSettings.APPEARANCE, "key" to "Theme/Theme", "value" to "dune/light"))
        assertEquals(303, r.status)
        assertEquals("dune/light", prefs.overlayTheme)
        val after = b.get("/${CoreSettings.APPEARANCE}").text()
        assertTrue(after.contains("""<button class="th on" type="submit" name="value" value="dune/light" aria-pressed="true""""))
        assertTrue("another keeps the light that's picked", after.contains("""value="aurora/light" aria-pressed="false""""))
        assertTrue(after.contains("""value="dune/light" aria-pressed="true">Light</button>"""))
        assertFalse("the Assist look row is gone", after.contains(">Edge glow</button>") || after.contains(">Orb</button>"))
    }

    // ---- #691's Custom themes: six colors, a light and a dark of each, on both surfaces

    private fun colour(s: SettingsSection, group: String, title: String) = SettingsChange.find(s, "$group/$title") as SettingsItem.Text

    @Test fun pickingCustomBeforeAnyColorStartsFromGlassworks() {
        var why: String? = "not called"
        SettingsChange.change(picker(section()), "custom/light") { why = it }
        assertEquals(null, why)
        assertEquals("the pick holds", "custom/light", prefs.overlayTheme)
        assertEquals(Themes.GLASSWORKS.light, prefs.customTheme!!.light)
        assertEquals(Themes.GLASSWORKS.dark, prefs.customTheme!!.dark)
    }

    @Test fun theCustomColorsAreSixRowsThatShowGlassworksUntilChanged() {
        val s = section()
        for (group in listOf(CoreSettings.CUSTOM_DARK_TITLE, CoreSettings.CUSTOM_LIGHT_TITLE)) {
            for (title in listOf(CoreSettings.CUSTOM_LIGHT_A, CoreSettings.CUSTOM_LIGHT_B, CoreSettings.CUSTOM_GROUND)) {
                assertEquals(SettingsItem.TextKind.COLOR, colour(s, group, title).kind)
            }
        }
        assertEquals("#38bdf8", colour(s, CoreSettings.CUSTOM_DARK_TITLE, CoreSettings.CUSTOM_LIGHT_A).value())
        assertEquals("#eceef2", colour(s, CoreSettings.CUSTOM_LIGHT_TITLE, CoreSettings.CUSTOM_GROUND).value())
        assertTrue("grounds offer grounds", "#0a0b0f" in colour(s, CoreSettings.CUSTOM_DARK_TITLE, CoreSettings.CUSTOM_GROUND).suggestions())
        assertTrue("lights offer lights", "#38bdf8" in colour(s, CoreSettings.CUSTOM_LIGHT_TITLE, CoreSettings.CUSTOM_LIGHT_B).suggestions())
        assertFalse("#0a0b0f" in colour(s, CoreSettings.CUSTOM_LIGHT_TITLE, CoreSettings.CUSTOM_LIGHT_B).suggestions())
    }

    @Test fun changingAColorSavesItPicksCustomAndKeepsTextReadable() {
        prefs.overlayTheme = "aurora/dark"
        val s = section()
        var why: String? = "not called"
        // Typed without its # and in capitals: saved one way.
        SettingsChange.change(colour(s, CoreSettings.CUSTOM_LIGHT_TITLE, CoreSettings.CUSTOM_GROUND), "FFF7ED") { why = it }
        assertEquals(null, why)
        assertEquals("custom/light", prefs.overlayTheme)
        assertEquals(0xfffff7ed.toInt(), prefs.customTheme!!.light.ground)
        assertEquals("the dark one is untouched", Themes.GLASSWORKS.dark, prefs.customTheme!!.dark)
        assertEquals("#fff7ed", colour(section(), CoreSettings.CUSTOM_LIGHT_TITLE, CoreSettings.CUSTOM_GROUND).value())
        assertEquals(1, changed)
        val p = prefs.overlayPick.palette
        assertTrue(Themes.contrast(p.ink, p.ground) >= 4.5)
        // A light ground for the dark variant: the text turns dark to stay readable.
        SettingsChange.change(colour(section(), CoreSettings.CUSTOM_DARK_TITLE, CoreSettings.CUSTOM_GROUND), "#f5f5f4") { why = it }
        assertEquals("custom/dark", prefs.overlayTheme)
        assertTrue(Themes.contrast(prefs.overlayPick.palette.ink, 0xfff5f5f4.toInt()) >= 4.5)
    }

    @Test fun aColorThatIsntOneIsRefused() {
        val c = colour(section(), CoreSettings.CUSTOM_DARK_TITLE, CoreSettings.CUSTOM_LIGHT_A)
        for (bad in listOf("blue", "#12345", "#1234567", "#12345g", "")) {
            var why: String? = null
            SettingsChange.change(c, bad) { why = it }
            assertEquals(bad, "Use a color like #38bdf8.", why)
        }
        assertEquals(null, prefs.customTheme)
        assertEquals(Themes.HA_PICK, prefs.overlayTheme)
    }

    @Test fun theManagePageShowsTheColorsAndChangesOneWithAColorPicker() {
        val s = section()
        val f = ManageFixture()
        f.statusFn = { f.status.copy(sections = listOf(s)) }
        val b = f.Browser().also { it.signInWithHa() }
        val page = b.get("/${CoreSettings.APPEARANCE}").text()
        assertTrue(page.contains(CoreSettings.CUSTOM_NOTE))
        assertTrue("each color row shows its color", page.contains("""<i class="ink" style="background:#38bdf8" aria-hidden="true"></i>#38bdf8"""))
        val key = "${CoreSettings.CUSTOM_DARK_TITLE}/${CoreSettings.CUSTOM_LIGHT_A}"
        val sheet = b.get("/${CoreSettings.APPEARANCE}?edit=${java.net.URLEncoder.encode(key, "UTF-8")}").text()
        assertTrue(sheet.contains("""<input type="color" name="value" value="#38bdf8" list="cpk-s""""))
        assertTrue("the panel's swatches, offered by the picker", sheet.contains("""<option value="#a78bfa"></option>"""))
        val r = b.post("/settings", mapOf("csrf" to b.csrf(), "section" to CoreSettings.APPEARANCE, "key" to key, "value" to "#22d3ee"))
        assertEquals(303, r.status)
        assertEquals(0xff22d3ee.toInt(), prefs.customTheme!!.dark.a)
        assertEquals("custom/dark", prefs.overlayTheme)
    }

    // ---- on the panel (#4449): a lamp per theme, and light or dark beside them

    private fun menu(): KioskSettingsOverlay {
        val o = dev.glassworks.ui.Mockup.show(KioskSettingsOverlay(dev.glassworks.ui.Mockup.activity()))
        val radio = dev.glassworks.radio.radioDefinition(app, dev.glassworks.radio.FixedReadout(null, running = false))
        fun model() = MenuFixture.model(app, radio, panes = listOf(radio))
        o.reload = ::model
        o.theme = { prefs.ownTheme } // as on the panel: own screens keep Glassworks until an explicit pick is saved
        o.show(model())
        o.previewSection(CoreSettings.APPEARANCE)
        dev.glassworks.ui.Mockup.layout(o)
        return o
    }

    private fun views(v: android.view.View): List<android.view.View> =
        listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> List(g.childCount) { g.getChildAt(it) }.flatMap(::views) }.orEmpty())
    private fun choices(o: KioskSettingsOverlay) = views(o).filter { it.isShown && it.accessibilityClassName == android.widget.RadioButton::class.java.name }
    private fun checked(v: android.view.View) = v.createAccessibilityNodeInfo().let { @Suppress("DEPRECATION") it.isChecked }
    private fun lamps(o: KioskSettingsOverlay) = choices(o).filter { it.contentDescription != null }
    private fun lamp(o: KioskSettingsOverlay, name: String) = lamps(o).single { it.contentDescription.startsWith(name) }
    private fun word(o: KioskSettingsOverlay, text: String) = choices(o).filterIsInstance<android.widget.TextView>().single { it.text.toString() == text }
    private fun tap(o: KioskSettingsOverlay, v: android.view.View) {
        v.performClick()
        dev.glassworks.ui.Mockup.idle()
        dev.glassworks.ui.Mockup.layout(o)
    }

    @Test fun onThePanelEachThemeIsALampAndAPickKeepsLightOrDark() {
        val o = menu()
        assertEquals(listOf("Glassworks", "Aurora", "Dusk", "Dune", "Graphite", "Home Assistant, light or dark as Home Assistant is", "Custom"), lamps(o).map { it.contentDescription.toString() })
        assertEquals(listOf("Home Assistant, light or dark as Home Assistant is"), lamps(o).filter(::checked).map { it.contentDescription.toString() })
        assertFalse("opening Appearance does not write overlay_theme", app.getSharedPreferences("kiosk", 0).contains("overlay_theme"))
        tap(o, lamp(o, "Glassworks"))
        assertEquals("glassworks/dark", prefs.overlayTheme)
        assertEquals("glassworks/dark", app.getSharedPreferences("kiosk", 0).getString("overlay_theme", null))
        assertEquals(listOf("Glassworks"), lamps(o).filter(::checked).map { it.contentDescription.toString() })
        tap(o, lamp(o, "Dune"))
        assertEquals("dune/dark", prefs.overlayTheme)
        assertEquals(listOf("Dune"), lamps(o).filter(::checked).map { it.contentDescription.toString() })
        assertTrue(checked(word(o, "Dark")))
        tap(o, word(o, "Light"))
        assertEquals("dune/light", prefs.overlayTheme)
        assertTrue(checked(word(o, "Light")) && !checked(word(o, "Dark")))
        tap(o, lamp(o, "Dusk"))
        assertEquals("light stays", "dusk/light", prefs.overlayTheme)
    }

    @Test fun lightOrDarkIsntAskedWhileHomeAssistantDecides() {
        prefs.overlayTheme = "dusk/light"
        prefs.followHaDark = true
        val o = menu()
        assertTrue("Home Assistant hasn't said yet", word(o, "Dark").isEnabled)
        prefs.haDark = true
        o.refresh()
        assertFalse(word(o, "Light").isEnabled)
        assertTrue("it shows what Home Assistant said", checked(word(o, "Dark")))
        prefs.followHaDark = false
        prefs.haColors = haDarkColors
        prefs.overlayTheme = Themes.HA_PICK
        o.refresh()
        assertTrue("Light or dark row is hidden while Home Assistant is picked", choices(o).filterIsInstance<android.widget.TextView>().none { it.text.toString() == "Light" })
        assertTrue("Follow HA dark mode row is hidden while Home Assistant is picked", views(o).filterIsInstance<android.widget.TextView>().none { it.isShown && it.text.toString() == CoreSettings.FOLLOW_HA_DARK })
        assertTrue(checked(lamp(o, "Home Assistant")))
        // Picking another theme brings both rows back at once.
        tap(o, lamp(o, "Dusk"))
        assertTrue(word(o, "Light").isShown)
        assertTrue(views(o).filterIsInstance<android.widget.TextView>().any { it.isShown && it.text.toString() == CoreSettings.FOLLOW_HA_DARK })
    }

    @Test fun aChangeElsewhereReachesTheLampsWithoutMovingThePage() {
        prefs.customTheme = Themes.CUSTOM_START
        prefs.overlayTheme = "custom/dark"
        val o = menu()
        val first = lamp(o, "Custom")
        var v: android.view.View? = first
        while (v != null && v !is android.widget.ScrollView) v = v.parent as? android.view.View
        val scroll = v as android.widget.ScrollView
        scroll.scrollTo(0, 200)
        val y = scroll.scrollY
        assertTrue("the page scrolls", y > 0)
        val row = first.parent as android.view.ViewGroup
        fun drawn() = android.graphics.Bitmap.createBitmap(row.width, row.height, android.graphics.Bitmap.Config.ARGB_8888).also { row.draw(android.graphics.Canvas(it)) }
        prefs.overlayTheme = "dune/dark"
        o.refresh()
        val before = drawn()
        // Manage changes the dark Custom accent.
        prefs.customTheme = Themes.custom(Themes.Palette(0xff22d3ee.toInt(), Themes.GLASSWORKS.dark.b, Themes.GLASSWORKS.dark.ground), Themes.GLASSWORKS.light)
        o.refresh()
        dev.glassworks.ui.Mockup.layout(o)
        dev.glassworks.ui.Mockup.idle()
        assertTrue("the same lamp, so what has the focus keeps it", first === lamp(o, "Custom"))
        assertFalse("in its new colors", before.sameAs(drawn()))
        assertEquals("where the person had scrolled it", y, scroll.scrollY)
    }

    /** Home Assistant decides what shows; what was chosen here is what's saved, and what comes back once it doesn't. */
    @Test fun aPickWhileHomeAssistantDecidesKeepsTheChosenVariant() {
        prefs.haColors = haDarkColors
        prefs.overlayTheme = "dune/light"
        prefs.followHaDark = true
        prefs.haDark = true
        val o = menu()
        tap(o, lamp(o, "Dusk"))
        assertTrue("Home Assistant's variant shows", checked(word(o, "Dark")) && checked(lamp(o, "Dusk")))
        assertEquals("dusk/dark", prefs.overlayPick.id)
        assertEquals("dusk/light", prefs.overlayTheme)
        // Its own theme has no variant: the one after it takes the last one chosen.
        tap(o, lamp(o, "Home Assistant"))
        assertEquals(Themes.HA_PICK, prefs.overlayTheme)
        tap(o, lamp(o, "Aurora"))
        assertEquals("aurora/light", prefs.overlayTheme)
        prefs.followHaDark = false
        o.refresh()
        assertEquals("aurora/light", prefs.overlayPick.id)
        assertTrue(checked(word(o, "Light")) && word(o, "Light").isEnabled)
    }

    /** With a keyboard or a remote: picking draws the rows again in the theme's colors, and nothing loses its place. */
    @Test fun theFocusStaysWhereItIsWhenTheThemeChanges() {
        val o = menu()
        val dusk = lamp(o, "Dusk")
        assertTrue(dusk.requestFocusFromTouch())
        tap(o, dusk)
        assertEquals("dusk/dark", prefs.overlayTheme)
        assertTrue("on the lamp: ${o.findFocus()}", lamp(o, "Dusk").isFocused)
        tap(o, lamp(o, "Custom"))
        lamp(o, "Custom").requestFocusFromTouch()
        fun accent(c: Int) {
            prefs.customTheme = Themes.custom(Themes.Palette(c, Themes.GLASSWORKS.dark.b, Themes.GLASSWORKS.dark.ground), Themes.GLASSWORKS.light)
            o.refresh()
            dev.glassworks.ui.Mockup.idle(); dev.glassworks.ui.Mockup.layout(o)
        }
        accent(0xff22d3ee.toInt())
        assertTrue("Custom in new colors: ${o.findFocus()}", lamp(o, "Custom").isFocused)
        // A row is another view after that, in the same place.
        val lightBtn = word(o, "Light")
        assertTrue(lightBtn.requestFocusFromTouch())
        accent(0xffff5722.toInt())
        assertTrue("a row's option keeps focus: ${o.findFocus()}", word(o, "Light").isFocused)
    }

    // ---- #691: follow Home Assistant's dark mode

    private fun follow(s: SettingsSection) =
        SettingsChange.find(s, "${CoreSettings.THEME_TITLE}/${CoreSettings.FOLLOW_HA_DARK}") as SettingsItem.Switch

    @Test fun followingHomeAssistantsDarkModeKeepsTheThemeAndTakesItsVariant() {
        prefs.overlayTheme = "dune/light"
        val s = section()
        val f = follow(s)
        assertFalse("off by default", f.value())
        var why: String? = "not called"
        SettingsChange.change(f, "on") { why = it }
        assertEquals(null, why)
        assertTrue(prefs.followHaDark)
        assertEquals(1, changed)
        // Home Assistant hasn't said yet: the pick as saved.
        assertEquals("dune/light", prefs.overlayPick.id)
        prefs.haDark = true
        assertEquals("dune/dark", prefs.overlayPick.id)
        assertEquals("the picker rings what shows now", "dune/dark", picker(section()).value())
        assertEquals("the saved pick stays", "dune/light", prefs.overlayTheme)
        prefs.haDark = false
        assertEquals("dune/light", prefs.overlayPick.id)
        // Off again: the pick as saved, whatever HA says.
        prefs.haDark = true
        SettingsChange.change(f, "off") { why = it }
        assertEquals("dune/light", prefs.overlayPick.id)
    }

    /** While Home Assistant's dark mode decides, Light and Dark are grayed on Manage; before it has said anything, and once it's off, they aren't. */
    @Test fun onManageLightAndDarkAreGrayedWhileHomeAssistantDecides() {
        prefs.overlayTheme = "dune/light"
        val s = section()
        val f = ManageFixture()
        f.statusFn = { f.status.copy(sections = listOf(s)) }
        val b = f.Browser().also { it.signInWithHa() }
        fun grayed() = Regex("""aria-pressed="(true|false)" disabled>""").findAll(b.get("/${CoreSettings.APPEARANCE}").text()).count()
        assertEquals(0, grayed())
        prefs.followHaDark = true
        assertEquals("it hasn't said yet", 0, grayed())
        prefs.haDark = true
        assertEquals(2, grayed())
        val page = b.get("/${CoreSettings.APPEARANCE}").text()
        assertTrue("dark shows, as Home Assistant is", page.contains("""value="dune/dark" aria-pressed="true" disabled>Dark</button>"""))
        assertTrue("another theme keeps the light that was picked", page.contains("""value="aurora/light" aria-pressed="false""""))
        prefs.followHaDark = false
        assertEquals(0, grayed())
    }

    @Test fun aCustomThemeFollowsToo() {
        val c = Themes.custom(Themes.Palette(0xffff5722.toInt(), 0xff00bcd4.toInt(), 0xff101418.toInt()), Themes.Palette(0xffbf360c.toInt(), 0xff006064.toInt(), 0xfff5f5f5.toInt()))
        prefs.customTheme = c
        prefs.overlayTheme = "custom/light"
        prefs.followHaDark = true
        prefs.haDark = true
        assertEquals(c.dark, prefs.overlayPick.palette)
    }

    @Test fun theSwitchIsUnderTheLampsOnManageToo() {
        val f = ManageFixture()
        f.statusFn = { f.status.copy(sections = listOf(section())) }
        val b = f.Browser().also { it.signInWithHa() }
        // Hidden while Home Assistant is picked.
        val haPage = b.get("/${CoreSettings.APPEARANCE}").text()
        assertFalse(haPage.contains(CoreSettings.FOLLOW_HA_DARK))
        assertFalse(haPage.contains("Light or dark"))
        // Visible under the lamps once another theme is picked.
        prefs.overlayTheme = "dusk/dark"
        val page = b.get("/${CoreSettings.APPEARANCE}").text()
        assertTrue(page.contains(CoreSettings.FOLLOW_HA_DARK))
        assertTrue("under the lamps", page.indexOf(CoreSettings.FOLLOW_HA_DARK) > page.indexOf("""<button class="th"""))
        val r = b.post("/settings", mapOf("csrf" to b.csrf(), "section" to CoreSettings.APPEARANCE, "key" to "${CoreSettings.THEME_TITLE}/${CoreSettings.FOLLOW_HA_DARK}", "value" to "on"))
        assertEquals(303, r.status)
        assertTrue(prefs.followHaDark)
    }

    @Test fun whatHomeAssistantSaidIsKeptAndAFactoryResetForgetsIt() {
        assertEquals(null, prefs.haDark)
        prefs.haDark = true
        assertEquals(true, KioskPrefs(app).haDark)
        prefs.followHaDark = true
        assertTrue(prefs.resetSettings())
        assertEquals(null, KioskPrefs(app).haDark)
        assertFalse(KioskPrefs(app).followHaDark)
    }

    // ---- #691: Home Assistant's theme

    private val haDarkColors = Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), 0xff111111.toInt())

    @Test fun homeAssistantsCardIsAlwaysPresentWithNeutralGrayBeforeColorsArrive() {
        val before = picker(section())
        assertTrue("always available even before HA sends colors", before.options().contains(Themes.HA_PICK to "Home Assistant"))
        assertEquals(Themes.HA_NEUTRAL_DARK.ground, before.swatch!!(Themes.HA_PICK).ground)
        prefs.haColors = haDarkColors
        val c = picker(section())
        assertTrue(c.options().contains(Themes.HA_PICK to "Home Assistant"))
        val sw = c.swatch!!(Themes.HA_PICK)
        assertEquals("Home Assistant", sw.group)
        assertEquals(CoreSettings.HA_THEME_NOTE, sw.note)
        assertTrue("its badge is half sun, half moon", sw.auto)
        assertTrue("a dark ground: dark glass", sw.dark)
        assertEquals(haDarkColors.ground, sw.ground)
        assertEquals(1, c.options().count { c.swatch!!(it.first).group == "Home Assistant" })
    }

    @Test fun pickedTheOverlaysTakeHomeAssistantsColorsAndFollowThem() {
        prefs.setHaColors(haDarkColors, accentChosen = false)
        val derivedDark = Themes.haPalette(haDarkColors, accentChosen = false)
        var why: String? = "not called"
        SettingsChange.change(picker(section()), Themes.HA_PICK) { why = it }
        assertEquals(null, why)
        assertEquals(Themes.HA_PICK, prefs.overlayTheme)
        assertEquals(derivedDark, prefs.overlayPick.palette)
        assertEquals("stored haColors stays raw", haDarkColors, prefs.haColors)
        assertTrue(prefs.overlayPick.dark)
        assertEquals("Home Assistant", SettingsChange.shown(picker(section())))
        // The dashboard turns light: so do the overlays, without the switch.
        val light = Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), 0xfffafafa.toInt())
        val derivedLight = Themes.haPalette(light, accentChosen = false)
        prefs.setHaColors(light, accentChosen = false)
        assertEquals(derivedLight, prefs.overlayPick.palette)
        assertFalse(prefs.overlayPick.dark)
        // The switch changes nothing for HA's own theme.
        prefs.followHaDark = true; prefs.haDark = true
        assertEquals(derivedLight, prefs.overlayPick.palette)
        assertEquals(Themes.HA_PICK, picker(section()).value())
    }

    @Test fun manageLivePickChangesUpdateOverlaysAndMatchLampColors() {
        val stockDark = Themes.Palette(0xff009ac7.toInt(), 0xffff9800.toInt(), 0xff111111.toInt())
        prefs.setHaColors(stockDark, accentChosen = false)
        val customOpposite = Themes.custom(
            Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), 0xff111111.toInt()),
            Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), 0xfffafafa.toInt()),
        )
        prefs.customTheme = customOpposite
        val f = ManageFixture()
        f.statusFn = { f.status.copy(sections = listOf(section()), theme = prefs.ownTheme) }
        val b = f.Browser().also { it.signInWithHa() }

        // Default HA_PICK: Manage lamp shows derived +35° blue (--na:0,154,199;--nb:99,139,216), never stock orange (255,152,0).
        val haPage = b.get("/${CoreSettings.APPEARANCE}").text()
        assertTrue("Manage HA lamp shows primary blue", haPage.contains("--na:0,154,199"))
        assertTrue("Manage HA lamp shows +35° blue", haPage.contains("--nb:99,139,216"))
        assertEquals(Themes.haPalette(stockDark, accentChosen = false), prefs.overlayPick.palette)

        // Switch live to Aurora dark via Manage POST: overlayPick switches immediately and keeps both teal & violet.
        assertEquals(303, b.post("/settings", mapOf("csrf" to b.csrf(), "section" to CoreSettings.APPEARANCE, "key" to "Theme/Theme", "value" to "aurora/dark")).status)
        assertEquals("aurora/dark", prefs.overlayTheme)
        assertEquals(Themes.AURORA.dark, prefs.overlayPick.palette)

        // Switch live to Custom dark with blue+orange: both opposite colors kept verbatim.
        assertEquals(303, b.post("/settings", mapOf("csrf" to b.csrf(), "section" to CoreSettings.APPEARANCE, "key" to "Theme/Theme", "value" to "custom/dark")).status)
        assertEquals(customOpposite.dark, prefs.overlayPick.palette)

        // Switch back to Home Assistant live, and pick green + violet in HA profile: Manage lamp updates to green + violet.
        assertEquals(303, b.post("/settings", mapOf("csrf" to b.csrf(), "section" to CoreSettings.APPEARANCE, "key" to "Theme/Theme", "value" to Themes.HA_PICK)).status)
        val picked = Themes.Palette(0xff2e9e5b.toInt(), 0xff7c3aed.toInt(), 0xff111111.toInt())
        prefs.setHaColors(picked, accentChosen = true)
        assertEquals(picked, prefs.overlayPick.palette)
        val pickedPage = b.get("/${CoreSettings.APPEARANCE}").text()
        assertTrue("Manage HA lamp shows picked green", pickedPage.contains("--na:46,158,91"))
        assertTrue("Manage HA lamp shows picked violet", pickedPage.contains("--nb:124,58,237"))
    }

    @Test fun onManageLightOrDarkAndFollowAreHiddenForHomeAssistantsOwnTheme() {
        prefs.haColors = haDarkColors
        prefs.overlayTheme = Themes.HA_PICK
        val f = ManageFixture()
        f.statusFn = { f.status.copy(sections = listOf(section())) }
        val b = f.Browser().also { it.signInWithHa() }
        val page = b.get("/${CoreSettings.APPEARANCE}").text()
        assertTrue(page.contains("""value="${Themes.HA_PICK}" aria-pressed="true""""))
        assertFalse("Light or dark hidden for HA", page.contains("Light or dark"))
        assertFalse("Follow HA dark mode hidden for HA", page.contains(CoreSettings.FOLLOW_HA_DARK))
        assertTrue(page.contains("Home Assistant, light or dark as Home Assistant is"))
        // Picking Dusk via POST brings both rows back on the redirected page.
        val r = b.post("/settings", mapOf("csrf" to b.csrf(), "section" to CoreSettings.APPEARANCE, "key" to "Theme/Theme", "value" to "dusk/dark"))
        assertEquals(303, r.status)
        val after = b.get("/${CoreSettings.APPEARANCE}").text()
        assertTrue("Light or dark shown for Dusk", after.contains("Light or dark"))
        assertTrue("Follow HA dark mode shown for Dusk", after.contains(CoreSettings.FOLLOW_HA_DARK))
    }
}

