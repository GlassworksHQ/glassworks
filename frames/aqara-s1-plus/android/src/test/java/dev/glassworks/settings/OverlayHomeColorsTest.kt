/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.KioskPrefs
import dev.glassworks.TimerBoard
import dev.glassworks.TimerOverlay
import dev.glassworks.VoiceOverlay
import dev.glassworks.manage.ManageApi
import dev.glassworks.manage.ManageFixture
import dev.glassworks.manage.SettingsBackup
import dev.glassworks.manage.text
import dev.glassworks.notifications.NotificationCenter
import dev.glassworks.notifications.NotificationOutputs
import dev.glassworks.notifications.NotificationOverlay
import dev.glassworks.notifications.NotificationStore
import dev.glassworks.notifications.NotificationsHub
import dev.glassworks.notifications.Sound
import java.util.concurrent.CompletableFuture
import dev.glassworks.pane.LocalRelay
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsPlace
import dev.glassworks.radio.FixedReadout
import dev.glassworks.radio.radioDefinition
import dev.glassworks.relays.OfflineClock
import dev.glassworks.relays.OfflineRelayScreen
import dev.glassworks.relays.OfflineStatus
import dev.glassworks.setup.ShardsInSetup
import dev.glassworks.setup.ShardsNote
import dev.glassworks.testing.FreshFrames
import dev.glassworks.theme.Themes
import dev.glassworks.ui.LampLight
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import dev.glassworks.ui.OverlayLook
import dev.glassworks.ui.SetupLight
import dev.glassworks.ui.halo.AudioHalo
import dev.glassworks.video.Phase
import dev.glassworks.video.VideoHub
import dev.glassworks.video.VideoOverlay
import dev.glassworks.video.VideoState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Overlays part A: with nothing saved in `overlay_theme`, overlays over a dashboard match Home Assistant's theme
 * (or neutral gray before colors arrive), while Glassworks' own screens (offline, settings, Manage) keep Glassworks'
 * sky-to-violet look, and explicit picks stay as they are.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OverlayHomeColorsTest {
    @get:Rule val frames = FreshFrames()
    @get:Rule val lightInPlace = LightInPlace()

    private val app get() = RuntimeEnvironment.getApplication()
    private val sp get() = app.getSharedPreferences("kiosk", 0)
    private lateinit var prefs: KioskPrefs

    private val haDark = Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), 0xff111111.toInt())
    private val haLight = Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), 0xfffafafa.toInt())
    private val lake = Themes.Palette(0xfff5ae5c.toInt(), 0xfff5ae5c.toInt(), 0xff08161e.toInt())
    private val warm = Themes.Palette(0xff1f7a78.toInt(), 0xffc96f4b.toInt(), 0xfff6efe2.toInt())
    private val grayHome = Themes.Palette(0xffe4e4e7.toInt(), 0xffa1a1aa.toInt(), 0xff101012.toInt())

    @Before fun clean() {
        Mockup.interFromSources()
        sp.edit().clear().commit()
        prefs = KioskPrefs(app)
        TimerBoard.reset()
    }

    @After fun tearDown() {
        TimerBoard.reset()
        sp.edit().clear().commit()
    }

    @Test fun freshInstallUsesNeutralGrayBeforeHomeAssistantColorsArriveAndKeepsOwnScreensGlassworks() {
        assertFalse(sp.contains("overlay_theme"))
        assertEquals(Themes.HA_PICK, prefs.overlayTheme)
        assertEquals(Themes.HA_PICK, prefs.overlayPick.id)
        assertEquals(Themes.HA_NEUTRAL_DARK, prefs.overlayPick.palette)
        assertTrue(prefs.overlayPick.dark)
        assertNotEquals("never sky and violet before colors arrive", Themes.GLASSWORKS.dark, prefs.overlayPick.palette)
        assertEquals("own screens keep Glassworks", Themes.GLASSWORKS, prefs.ownTheme)

        // Home Assistant says light mode before sending full colors: neutral light (#fafafa).
        prefs.haDark = false
        assertEquals(Themes.HA_NEUTRAL_LIGHT, prefs.overlayPick.palette)
        assertFalse(prefs.overlayPick.dark)
        assertEquals("own screens still keep Glassworks", Themes.GLASSWORKS, prefs.ownTheme)
        assertFalse("reading never writes overlay_theme", sp.contains("overlay_theme"))
    }

    @Test fun upgradeWithNothingSavedAdoptsSavedHomeColorsForOverlaysAndKeepsOwnScreensGlassworks() {
        // Existing panel upgraded with saved HA colors and no haAccentChosen flag:
        // 1. Saved untouched stock HA (#009ac7 + #ff9800) derives +35° blue immediately, and stays identical once HA connects with accentChosen = false (zero double flip).
        val stockDark = Themes.Palette(0xff009ac7.toInt(), 0xffff9800.toInt(), 0xff111111.toInt())
        prefs.haColors = stockDark
        assertNull("pre-upgrade panel has no accentChosen flag yet", prefs.haAccentChosen)
        assertFalse(sp.contains("overlay_theme"))
        assertEquals(Themes.HA_PICK, prefs.overlayPick.id)
        val beforeConnect = prefs.overlayPick.palette
        assertEquals(Themes.haPalette(stockDark, accentChosen = false), beforeConnect)
        assertEquals("own screens stay Glassworks with nothing saved", Themes.GLASSWORKS, prefs.ownTheme)
        prefs.setHaColors(stockDark, accentChosen = false)
        assertEquals("no double flip when HA connects with accentChosen = false", beforeConnect, prefs.overlayPick.palette)

        // 2. Saved picked colors (green + violet) without flag keep both before connect AND after connect with accentChosen = true (zero double flip).
        sp.edit().clear().commit()
        val picked = Themes.Palette(0xff2e9e5b.toInt(), 0xff7c3aed.toInt(), 0xff111111.toInt())
        prefs.haColors = picked
        assertNull(prefs.haAccentChosen)
        assertEquals(picked, prefs.overlayPick.palette)
        prefs.setHaColors(picked, accentChosen = true)
        assertEquals("no double flip when HA connects with accentChosen = true", picked, prefs.overlayPick.palette)
    }

    @Test fun setHaColorsWritesAtomicallySoListenersNeverObserveStaleFlag() {
        val stock = Themes.Palette(0xff009ac7.toInt(), 0xffff9800.toInt(), 0xff111111.toInt())
        val pickedStockOrange = Themes.Palette(0xff009ac7.toInt(), 0xffff9800.toInt(), 0xff111111.toInt())
        val pickedGreen = Themes.Palette(0xff2e9e5b.toInt(), 0xffff9800.toInt(), 0xff111111.toInt())
        prefs.setHaColors(stock, accentChosen = false)

        val seen = mutableListOf<Themes.Palette>()
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key in KioskPrefs.THEME_KEYS) seen += prefs.overlayPick.palette
        }
        prefs.registerListener(listener)
        try {
            // Switching from stock untouched to green with explicitly picked stock orange in one atomic write:
            prefs.setHaColors(pickedGreen, accentChosen = true)
            assertTrue("every listener observation already has the final palette", seen.isNotEmpty() && seen.all { it == pickedGreen })
            seen.clear()
            // Switching from green + explicit orange to stock blue + explicit orange:
            prefs.setHaColors(pickedStockOrange, accentChosen = true)
            assertTrue(seen.all { it == pickedStockOrange })
        } finally {
            prefs.unregisterListener(listener)
        }
    }

    @Test fun everyExplicitPickStaysAsItIsForBothOverlaysAndOwnScreens() {
        prefs.setHaColors(lake, accentChosen = true)
        val custom = Themes.custom(
            Themes.Palette(0xffff5722.toInt(), 0xff00bcd4.toInt(), 0xff101418.toInt()),
            Themes.Palette(0xffbf360c.toInt(), 0xff006064.toInt(), 0xfff5f5f5.toInt()),
        )
        prefs.customTheme = custom

        for (theme in Themes.ALL + custom) {
            for (dark in listOf(true, false)) {
                val id = Themes.id(theme, dark)
                prefs.overlayTheme = id
                assertEquals(id, sp.getString("overlay_theme", null))
                assertEquals(id, prefs.overlayPick.id)
                assertEquals(if (dark) theme.dark else theme.light, prefs.overlayPick.palette)
                assertEquals(theme.id, prefs.ownTheme.id)
            }
        }

        // Home Assistant's again after another theme: own screens are as they were before anyone picked.
        prefs.overlayTheme = Themes.HA_PICK
        assertEquals(Themes.HA_PICK, sp.getString("overlay_theme", null))
        assertEquals(lake, prefs.overlayPick.palette)
        assertEquals(Themes.GLASSWORKS, prefs.ownTheme)

        // The same before its colors arrive: overlays stay neutral gray.
        prefs.setHaColors(null, null)
        assertEquals(Themes.HA_NEUTRAL_DARK, prefs.overlayPick.palette)
        assertEquals(Themes.GLASSWORKS, prefs.ownTheme)
    }

    @Test fun grayHomeUsesSoftNeutralWhiteLampForOverlaysWhileSetupStaysUnchanged() {
        prefs.setHaColors(grayHome, accentChosen = false)
        assertNull("SetupLight.of stays null for gray homes", SetupLight.of("#e4e4e7", "#a1a1aa"))
        val lamp = LampLight.forOverlay(prefs.overlayPick.palette)
        assertEquals(0xffd8dce4.toInt(), lamp.a)
        assertEquals(0xff949aa6.toInt(), lamp.b)
        assertEquals(0.72f, lamp.gain, 0.001f)
        assertEquals(LampLight.NEUTRAL, lamp)
    }

    @Test fun backupAndRestoreWithNothingSavedKeepsNothingSaved() {
        prefs.haColors = lake
        val section = CoreSettings(
            prefs, "1.0.0", status = { "" }, deviceSettings = null,
            licences = SettingsItem.Link(CoreSettings.LICENCES_TITLE, "") {}, hardware = MenuFixture.S1_HARDWARE,
        ).sections().getValue(SettingsPlace.APPEARANCE)
        val f = ManageFixture()
        f.statusFn = { f.status.copy(sections = listOf(section), theme = prefs.ownTheme) }

        val backup = SettingsBackup.of(f.statusFn!!(), 1_700_000_000_000L)
        assertFalse("exporting backup never writes overlay_theme", sp.contains("overlay_theme"))
        val entry = backup.entries.single { it.section == CoreSettings.APPEARANCE && it.key == "Theme/Theme" }
        assertEquals(Themes.HA_PICK, entry.value)

        // Restoring that backup onto a panel with nothing saved sees no change and writes nothing.
        val plan = backup.plan(f.statusFn!!())
        assertTrue("nothing to change when both have nothing saved", plan.rows.none { it.entry.key == "Theme/Theme" })
        assertFalse("overlay_theme remains absent", sp.contains("overlay_theme"))

        // Tapping Glassworks explicitly writes glassworks/dark.
        val picker = SettingsChange.find(section, "${CoreSettings.THEME_TITLE}/${CoreSettings.THEME_TITLE}") as SettingsItem.Choice
        SettingsChange.change(picker, "glassworks/dark") {}
        assertEquals("glassworks/dark", sp.getString("overlay_theme", null))
        assertEquals(Themes.GLASSWORKS, prefs.ownTheme)
    }

    @Test fun liveColorArrivalAndLightDarkSwitchingUpdateAllDashboardOverlays() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = FrameLayout(activity)

        val notificationsHub = NotificationsHub()
        val notifications = NotificationOverlay(activity, notificationsHub, null)
        val center = NotificationCenter(
            NotificationStore({ 0L }),
            object : NotificationOutputs {
                override fun render(cards: List<NotificationStore.Entry>, page: NotificationStore.Entry?, list: List<NotificationStore.Entry>) {
                    val s = NotificationsHub.State(cards, page, list)
                    notificationsHub.publish(s)
                    notifications.update(s)
                }
                override fun wake(overNight: Boolean) {}
                override fun play(sound: Sound, critical: Boolean) {}
            },
            {}, { false }, { "http://homeassistant.local:8123" }, { 0L }, { _, _ -> CompletableFuture<Unit>() },
        ).also { notificationsHub.attach(it) }
        val timers = TimerOverlay(activity)
        val voice = VoiceOverlay(activity)
        val note = ShardsNote(activity)
        val hint = CornerHint(activity)
        val videoHub = VideoHub()
        val video = VideoOverlay(activity, videoHub)
        val halo = AudioHalo(activity, "test").apply { theme = { KioskPrefs(activity).overlayPick } }

        listOf(notifications, timers, voice, note, hint, video, halo).forEach {
            root.addView(it, FrameLayout.LayoutParams(-1, -1))
        }
        activity.setContentView(root, ViewGroup.LayoutParams(-1, -1))
        shadowOf(Looper.getMainLooper()).idle()

        // Show each overlay before HA has sent colors: starts neutral dark (#101012).
        center.handle("Package arrived", "Front door", "")
        TimerBoard.update(listOf(TimerBoard.Entry("e", "Eggs", 420, 220, true)))
        timers.refresh()
        note.show(ShardsNote.Says("Intercom is ready", "Starts after restart.", emptyList(), restart = true))
        hint.show(true)
        halo.update(AudioHalo.Content("t1", "Song", "Artist", source = "Music Assistant"))
        video.update(VideoState(phase = Phase.PLAYING))
        Mockup.layout(root)

        assertEquals(Themes.HA_NEUTRAL_DARK, notificationPalette(notifications))
        assertEquals(Themes.HA_NEUTRAL_DARK, voicePalette(voice))
        assertEquals(Themes.HA_NEUTRAL_DARK, firstPillPalette(timers))
        assertEquals(OverlayLook(Themes.HA_NEUTRAL_DARK).glass, firstCardColor(note))
        assertEquals(OverlayLook(Themes.HA_NEUTRAL_DARK).glass, firstCardColor(hint))
        assertEquals(Themes.HA_NEUTRAL_DARK, fieldPalette(video, VideoOverlay::class.java))
        assertEquals(Themes.HA_NEUTRAL_DARK, fieldPalette(halo, AudioHalo::class.java))

        // Live arrival of a light HA dashboard theme with chosen accent: every showing overlay flips to light verbatim.
        prefs.setHaColors(warm, accentChosen = true)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(warm, notificationPalette(notifications))
        assertEquals(warm, voicePalette(voice))
        assertEquals(warm, firstPillPalette(timers))
        assertEquals(OverlayLook(warm).glass, firstCardColor(note))
        assertEquals(OverlayLook(warm).glass, firstCardColor(hint))
        assertEquals(warm, fieldPalette(video, VideoOverlay::class.java))
        assertEquals(warm, fieldPalette(halo, AudioHalo::class.java))

        // Live switch to a dark colorful HA dashboard theme with chosen equal accent: every showing overlay flips to dark amber.
        prefs.setHaColors(lake, accentChosen = true)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(lake, notificationPalette(notifications))
        assertEquals(lake, voicePalette(voice))
        assertEquals(lake, firstPillPalette(timers))
        assertEquals(OverlayLook(lake).glass, firstCardColor(note))
        assertEquals(OverlayLook(lake).glass, firstCardColor(hint))
        assertEquals(lake, fieldPalette(video, VideoOverlay::class.java))
        assertEquals(lake, fieldPalette(halo, AudioHalo::class.java))

        // Critical notification still keeps its status rose in every theme.
        assertEquals(0xfffb7185.toInt(), dev.glassworks.ui.OverlayStage.StageLook(prefs.overlayPick.palette).rose)
    }

    @Test fun ownScreensOfflineSettingsAndManageArePixelAndHtmlIdenticalWithNothingSaved() {
        // Even with colorful HA colors saved, nothing in overlay_theme keeps offline, settings and Manage identical to Glassworks.
        prefs.haColors = lake
        assertFalse(sp.contains("overlay_theme"))

        // 1. Offline screen: pixel-for-pixel identical.
        fun drawOffline(light: LampLight): Bitmap {
            val a = Mockup.activity()
            val screen = OfflineRelayScreen(
                a, { 0L }, { OfflineStatus() },
                OfflineClock({ 1_700_000_000_000L }, { 1_700_000_000_000L - 60_000L }),
                { light },
            ) { _, _, done -> done(true) }
            a.setContentView(screen, ViewGroup.LayoutParams(-1, -1))
            screen.show(true, listOf(
                LocalRelay(1, { true }, {}, { "Kitchen" }),
                LocalRelay(2, { false }, {}, { "Hallway" }),
                LocalRelay(3, { false }, {}, { "Porch" }),
            ))
            Mockup.idle()
            Mockup.layout(screen)
            return Bitmap.createBitmap(Mockup.W, Mockup.H, Bitmap.Config.ARGB_8888).also { screen.draw(Canvas(it)) }
        }
        val offlineBefore = drawOffline(LampLight.of(Themes.GLASSWORKS))
        val offlineAfter = drawOffline(LampLight.of(prefs.ownTheme))
        assertTrue("offline screen must be pixel-identical with nothing saved", offlineBefore.sameAs(offlineAfter))

        // 2. Settings (Dashboard, Screen, Sound): pixel-for-pixel identical.
        fun drawSettings(sectionId: String, theme: Themes.Theme): Bitmap {
            val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
            val radio = radioDefinition(app, FixedReadout(null, running = false))
            o.theme = { theme }
            o.show(MenuFixture.model(app, radio, panes = listOf(radio)))
            o.previewSection(sectionId)
            Mockup.idle()
            Mockup.layout(o)
            return Bitmap.createBitmap(Mockup.W, Mockup.H, Bitmap.Config.ARGB_8888).also { o.draw(Canvas(it)) }
        }
        for (sectionId in listOf("dashboard", CoreSettings.SCREEN, CoreSettings.SOUND)) {
            val before = drawSettings(sectionId, Themes.GLASSWORKS)
            val after = drawSettings(sectionId, prefs.ownTheme)
            assertTrue("settings $sectionId must be pixel-identical with nothing saved", before.sameAs(after))
        }

        // 3. Manage pages (Overview, Dashboard, Screen, Sound): exact same HTML and CSS variables.
        val f = ManageFixture()
        val b = f.Browser().also { it.signInWithHa() }
        fun manageHtml(path: String, theme: Themes.Theme): String {
            f.statusFn = { f.status.copy(theme = theme) }
            return b.get(path).text()
        }
        for (path in listOf("/", "/dashboard", "/screen", "/sound")) {
            assertEquals("Manage $path must be identical with nothing saved", manageHtml(path, Themes.GLASSWORKS), manageHtml(path, prefs.ownTheme))
        }
    }

    @Test fun untouchedHaDerivesNeighborWhilePickedHaNamedAndCustomKeepBothLightsVerbatim() {
        // 1. Untouched HA dark & light (stock blue + stock orange, accentChosen = false): second light becomes +35° OKLCH neighbor;
        // stored haColors stays raw, ownTheme stays Glassworks, and Appearance swatch & lamp match the overlay.
        val expectedDerivedB = 0xff8194ff.toInt()
        for (raw in listOf(haDark, haLight)) {
            sp.edit().clear().commit()
            prefs.setHaColors(raw, accentChosen = false)
            assertEquals("haColors stored verbatim", raw, prefs.haColors)
            assertEquals("ownTheme stays Glassworks when nothing saved", Themes.GLASSWORKS, prefs.ownTheme)

            val p = prefs.overlayPick.palette
            assertEquals(raw.a, p.a)
            assertEquals(expectedDerivedB, p.b)
            assertNotEquals("untouched stock orange replaced", raw.b, p.b)

            val look = OverlayLook(p)
            if (!p.darkGround) {
                assertTrue("glowA passes 3:1 on light ground", Themes.contrast(look.glowA, p.ground) >= 3.0)
                assertTrue("glowB passes 3:1 on light ground", Themes.contrast(look.glowB, p.ground) >= 3.0)
            }

            val section = CoreSettings(
                prefs, "1.0.0", status = { "" }, deviceSettings = null,
                licences = SettingsItem.Link(CoreSettings.LICENCES_TITLE, "") {}, hardware = MenuFixture.S1_HARDWARE,
            ).sections().getValue(SettingsPlace.APPEARANCE)
            val picker = SettingsChange.find(section, "${CoreSettings.THEME_TITLE}/${CoreSettings.THEME_TITLE}") as SettingsItem.Choice
            val sw = picker.swatch!!(Themes.HA_PICK)
            assertEquals("Appearance swatch a matches overlay a", 0xff03a9f4.toInt(), sw.a)
            assertEquals("Appearance swatch b matches overlay b", expectedDerivedB, sw.b)
            val lamp = LampLight.forOverlay(Themes.Palette(sw.a, sw.b, Themes.GLASSWORKS.dark.ground))
            assertEquals("Appearance lamp a is stock primary blue", 0xff03a9f4.toInt(), lamp.a)
            assertEquals("Appearance lamp b is +35° OKLCH periwinkle lifted to glow", 0xff7b8fff.toInt(), lamp.b)

            prefs.overlayTheme = Themes.HA_PICK
            assertEquals("ownTheme stays Glassworks on an explicit HA pick", Themes.GLASSWORKS, prefs.ownTheme)
        }

        // 2. Picked accent (green + violet), picked accent == primary, and picked stock orange all stay verbatim.
        sp.edit().clear().commit()
        val pickedGreenViolet = Themes.Palette(0xff2e9e5b.toInt(), 0xff7c3aed.toInt(), 0xff111111.toInt())
        prefs.setHaColors(pickedGreenViolet, accentChosen = true)
        assertEquals(pickedGreenViolet, prefs.overlayPick.palette)
        assertEquals(pickedGreenViolet.b, LampLight.forOverlay(prefs.overlayPick.palette).b)

        prefs.setHaColors(lake, accentChosen = true)
        assertEquals("picked accent == primary stays verbatim", lake, prefs.overlayPick.palette)

        prefs.setHaColors(haDark, accentChosen = true)
        assertEquals("picked stock orange stays verbatim", haDark, prefs.overlayPick.palette)
        assertEquals(haDark.b, LampLight.forOverlay(prefs.overlayPick.palette).b)

        // 3. Non-HA custom theme with opposite hues keeps both lights in BOTH palette and forOverlay.
        val customOpposite = Themes.custom(haDark, haLight)
        prefs.customTheme = customOpposite
        prefs.overlayTheme = "custom/dark"
        assertEquals(haDark, prefs.overlayPick.palette)
        val customLamp = LampLight.forOverlay(prefs.overlayPick.palette)
        assertEquals(haDark.a, customLamp.a)
        assertEquals(haDark.b, customLamp.b)
    }

    @Test fun appearanceHidesVariantAndFollowRowsWhileHomeAssistantIsPickedWithoutLosingSavedStateOrBackupAndAllPanels() {
        prefs.haColors = haDark
        prefs.followHaDark = true
        assertFalse(sp.contains("overlay_theme"))

        // 1. On the panel: both rows hidden, excluded from focusables and visible views; saved followHaDark untouched.
        val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
        val radio = radioDefinition(app, FixedReadout(null, running = false))
        fun model() = MenuFixture.model(app, radio, panes = listOf(radio))
        o.reload = ::model
        o.theme = { prefs.ownTheme }
        o.show(model())
        o.previewSection(CoreSettings.APPEARANCE)
        Mockup.idle()
        Mockup.layout(o)

        fun allViews(v: View): List<View> =
            listOf(v) + ((v as? ViewGroup)?.let { g -> List(g.childCount) { g.getChildAt(it) }.flatMap(::allViews) }.orEmpty())
        fun visibleText(text: String) = allViews(o).filterIsInstance<TextView>().any { it.isShown && it.text.toString() == text }
        fun focusableViews(): List<View> = ArrayList<View>().also { o.addFocusables(it, View.FOCUS_DOWN) }

        assertFalse("Light or dark hidden on panel", visibleText("Light or dark"))
        assertFalse("Follow HA dark mode hidden on panel", visibleText(CoreSettings.FOLLOW_HA_DARK))
        val hiddenSwitch = allViews(o).first { v -> v is ViewGroup && allViews(v).filterIsInstance<TextView>().any { it.text.toString() == CoreSettings.FOLLOW_HA_DARK } && v.visibility == View.GONE }
        val hiddenVariant = allViews(o).first { v -> v is ViewGroup && allViews(v).filterIsInstance<TextView>().any { it.text.toString() == "Light or dark" } && v.visibility == View.GONE }
        val focusables = focusableViews()
        assertFalse("focus cannot land inside hidden Follow row", allViews(hiddenSwitch).any { it in focusables })
        assertFalse("focus cannot land inside hidden Light or dark row", allViews(hiddenVariant).any { it in focusables })
        assertTrue("followHaDark stays true while hidden", prefs.followHaDark)
        assertFalse("hiding never writes overlay_theme", sp.contains("overlay_theme"))

        // Picking Dusk brings both rows back immediately, with followHaDark still On.
        val duskLamp = allViews(o).first { it.isShown && it.accessibilityClassName == android.widget.RadioButton::class.java.name && it.contentDescription?.toString() == "Dusk" }
        duskLamp.performClick()
        Mockup.idle()
        Mockup.layout(o)
        assertEquals("dusk/dark", prefs.overlayTheme)
        assertTrue("Light or dark appears for Dusk", visibleText("Light or dark"))
        assertTrue("Follow HA dark mode appears for Dusk", visibleText(CoreSettings.FOLLOW_HA_DARK))
        assertTrue("followHaDark stayed true", prefs.followHaDark)

        // Picking Home Assistant again hides both rows again, still leaving followHaDark intact.
        val haLamp = allViews(o).first { it.isShown && it.accessibilityClassName == android.widget.RadioButton::class.java.name && it.contentDescription?.toString()?.startsWith("Home Assistant") == true }
        haLamp.performClick()
        Mockup.idle()
        Mockup.layout(o)
        assertEquals(Themes.HA_PICK, prefs.overlayTheme)
        assertFalse("Light or dark hidden again for HA", visibleText("Light or dark"))
        assertFalse("Follow HA dark mode hidden again for HA", visibleText(CoreSettings.FOLLOW_HA_DARK))
        assertTrue("followHaDark still true", prefs.followHaDark)

        // 2. Manage Appearance, All panels API, and Backup: hidden on Appearance page, still carried in All panels & backup!
        val section = CoreSettings(
            prefs, "1.0.0", status = { "" }, deviceSettings = null,
            licences = SettingsItem.Link(CoreSettings.LICENCES_TITLE, "") {}, hardware = MenuFixture.S1_HARDWARE,
        ).sections().getValue(SettingsPlace.APPEARANCE)
        val f = ManageFixture()
        f.statusFn = { f.status.copy(sections = listOf(section), theme = prefs.ownTheme) }
        val b = f.Browser().also { it.signInWithHa() }
        val manageHa = b.get("/${CoreSettings.APPEARANCE}").text()
        assertFalse("Manage omits Light or dark for HA", manageHa.contains("Light or dark"))
        assertFalse("Manage omits Follow HA dark mode for HA", manageHa.contains(CoreSettings.FOLLOW_HA_DARK))

        // Backup still carries follow_ha_dark = "on".
        val backup = SettingsBackup.of(f.statusFn!!(), 1_700_000_000_000L)
        val followBackup = backup.entries.single { it.section == CoreSettings.APPEARANCE && it.key == "${CoreSettings.THEME_TITLE}/${CoreSettings.FOLLOW_HA_DARK}" }
        assertEquals("on", followBackup.value)

        // All panels settings API still carries follow_ha_dark = "on" and accepts changes while HA is picked.
        val apiJson = ManageApi.settings(f.statusFn!!(), sectionFilter = CoreSettings.APPEARANCE)
        val apiItems = apiJson.getJSONArray("sections").getJSONObject(0).getJSONArray("items")
        val followApi = (0 until apiItems.length()).map { apiItems.getJSONObject(it) }
            .single { it.getString("key") == "${CoreSettings.THEME_TITLE}/${CoreSettings.FOLLOW_HA_DARK}" }
        assertEquals("on", followApi.getString("value"))
        assertTrue(followApi.getBoolean("writable"))
    }

    private fun notificationPalette(v: NotificationOverlay): Themes.Palette =
        (NotificationOverlay::class.java.getDeclaredField("look").apply { isAccessible = true }.get(v) as OverlayLook).palette

    private fun voicePalette(v: VoiceOverlay): Themes.Palette =
        VoiceOverlay::class.java.getDeclaredField("palette").apply { isAccessible = true }.get(v) as Themes.Palette

    private fun fieldPalette(v: Any, cls: Class<*>): Themes.Palette =
        cls.getDeclaredField("palette").apply { isAccessible = true }.get(v) as Themes.Palette

    private fun firstPillPalette(t: TimerOverlay): Themes.Palette {
        fun walk(v: View): Themes.Palette? {
            if (v is dev.glassworks.timers.EdgePillView) return v.look.palette
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))?.let { return it }
            return null
        }
        return walk(t)!!
    }

    private fun firstCardColor(v: ViewGroup): Int {
        fun walk(n: View): Int? {
            if (n !== v && n.background is GradientDrawable) return (n.background as GradientDrawable).color?.defaultColor
            if (n is ViewGroup) for (i in 0 until n.childCount) walk(n.getChildAt(i))?.let { return it }
            return null
        }
        return walk(v)!!
    }
}
