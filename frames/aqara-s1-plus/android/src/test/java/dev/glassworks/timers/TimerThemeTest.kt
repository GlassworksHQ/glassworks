package dev.glassworks.timers

import org.robolectric.annotation.GraphicsMode
import dev.glassworks.assist.ThemedBackdrop
import android.graphics.Canvas
import android.graphics.Bitmap
import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.KioskPrefs
import dev.glassworks.TimerBoard
import dev.glassworks.TimerBoard.Entry
import dev.glassworks.TimerOverlay
import dev.glassworks.theme.Themes
import dev.glassworks.ui.OverlayLook
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** #691: the timers take the overlays' theme, follow it when it changes, and adapt to the Assist look. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class TimerThemeTest {

    @After fun tearDown() = TimerBoard.reset()

    private fun overlay(): TimerOverlay {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = FrameLayout(a)
        val t = TimerOverlay(a)
        root.addView(t, t.layoutParams())
        a.setContentView(root, ViewGroup.LayoutParams(-1, -1))
        shadowOf(Looper.getMainLooper()).idle()
        return t
    }

    private fun <T : android.view.View> find(t: TimerOverlay, type: Class<T>): List<T> {
        val out = ArrayList<T>()
        fun walk(v: android.view.View) {
            if (type.isInstance(v)) out += type.cast(v)!!
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(t)
        return out
    }

    private fun pills(t: TimerOverlay) = find(t, EdgePillView::class.java)
    private fun rings(t: TimerOverlay) = find(t, RingView::class.java)

    @Test fun thePillsTakeThePickedThemeAndFollowAChange() {
        val prefs = KioskPrefs(RuntimeEnvironment.getApplication())
        prefs.overlayTheme = "dusk/light"
        val t = overlay()
        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 492, true), Entry("e", "Eggs", 420, 220, true)))
        t.refresh()
        assertEquals(2, pills(t).size)
        for (p in pills(t)) assertEquals(Themes.DUSK.light, p.look.palette)
        // The listener outlives a garbage collection (it was once held only weakly and went at the next one).
        repeat(3) { System.gc(); System.runFinalization() }
        // Picked again on the Appearance page (or on Manage): the pills follow.
        prefs.overlayTheme = "aurora/dark"
        shadowOf(Looper.getMainLooper()).idle()
        for (p in pills(t)) assertEquals(Themes.AURORA.dark, p.look.palette)
        // A pill that comes after the change is in it too.
        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 492, true), Entry("e", "Eggs", 420, 220, true), Entry("r", "Rice", 900, 800, true)))
        t.refresh()
        assertEquals(3, pills(t).size)
        for (p in pills(t)) assertEquals(Themes.AURORA.dark, p.look.palette)
    }

    @Test fun inOrbModeTheRingsTakeThePickedThemeAndFollowAChange() {
        val prefs = KioskPrefs(RuntimeEnvironment.getApplication())
        prefs.assistLook = KioskPrefs.ASSIST_ORB
        prefs.overlayTheme = "dusk/light"
        val t = overlay()
        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 492, true), Entry("e", "Eggs", 420, 220, true)))
        t.refresh()
        assertEquals(2, rings(t).size)
        for (r in rings(t)) assertEquals(Themes.DUSK.light, r.look.palette)
        prefs.overlayTheme = "aurora/dark"
        shadowOf(Looper.getMainLooper()).idle()
        for (r in rings(t)) assertEquals(Themes.AURORA.dark, r.look.palette)
    }

    @Test fun followingHomeAssistantTheTimersTurnLightOrDarkWithIt() {
        val prefs = KioskPrefs(RuntimeEnvironment.getApplication())
        prefs.overlayTheme = "dusk/light"
        prefs.followHaDark = true
        prefs.haDark = false
        val t = overlay()
        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 492, true)))
        t.refresh()
        assertEquals(Themes.DUSK.light, pills(t).single().look.palette)
        // The dashboard goes dark (content.js tells the app, which saves it): the timers follow.
        prefs.haDark = true
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(Themes.DUSK.dark, pills(t).single().look.palette)
    }

    @Test fun theDefaultMatchesHomeAssistantAndUsesNeutralGrayBeforeColorsArrive() {
        val app = RuntimeEnvironment.getApplication()
        assertFalse(app.getSharedPreferences("kiosk", 0).contains("overlay_theme"))
        assertEquals(Themes.HA_PICK, KioskPrefs(app).overlayTheme)
        val t = overlay()
        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 492, true)))
        t.refresh()
        assertEquals(Themes.HA_NEUTRAL_DARK, pills(t).single().look.palette)
        val lake = Themes.Palette(0xfff5ae5c.toInt(), 0xfff5ae5c.toInt(), 0xff08161e.toInt())
        KioskPrefs(app).haColors = lake
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(lake, pills(t).single().look.palette)
        assertFalse("matching HA by default never writes overlay_theme", app.getSharedPreferences("kiosk", 0).contains("overlay_theme"))
    }

    @Test fun glassTintsFromTheThemesGroundInsteadOfNeutralGray() {
        val duneDark = TimerLook(Themes.DUNE.dark).glass
        val auroraDark = TimerLook(Themes.AURORA.dark).glass
        assertNotEquals(duneDark, auroraDark)
        assertTrue("Dune dark glass is warmer (more red than blue)", Color.red(duneDark) > Color.blue(duneDark))
        assertTrue("Aurora dark glass is cooler (more green/blue than red)", Color.green(auroraDark) > Color.red(auroraDark))

        val duneLight = TimerLook(Themes.DUNE.light).glass
        val duskLight = TimerLook(Themes.DUSK.light).glass
        assertNotEquals(duneLight, duskLight)
        assertTrue("Dune light glass is warm ivory", Color.red(duneLight) > Color.blue(duneLight))
        assertTrue("Dusk light glass carries lavender tint", Color.blue(duskLight) > Color.green(duskLight))
    }

    @Test fun aWhiteLightOnAGrayGroundStillShowsOnTheChipsWhiteGlass() {
        val l = TimerLook(Themes.Palette(0xffffffff.toInt(), 0xffdddddd.toInt(), 0xff808080.toInt()))
        assertTrue(l.light)
        assertTrue(Themes.contrast(l.glassAccent, l.glass) >= 3.0)
        assertTrue(Themes.contrast(l.glassProgressA, l.glass) >= 3.0)
        assertTrue(Themes.contrast(l.glassProgressB, l.glass) >= 3.0)
        assertTrue(Themes.contrast(l.glassHotBar, l.glass) >= 3.0)
    }

    @Test fun aMidGrayGroundStillGivesTextThatReadsOnTheGlass() {
        // Dark glass (the ground is just on the dark side) with the ground's ink black: the glass's own text is light.
        for (g in listOf(0xff747676.toInt(), 0xff767676.toInt(), 0xff787878.toInt(), 0xff7a7a7a.toInt())) {
            val l = TimerLook(Themes.Palette(0xff38bdf8.toInt(), 0xffa78bfa.toInt(), g))
            assertTrue(Themes.hex(g), Themes.contrast(l.glassInk, l.glass) >= 4.5)
            assertTrue(Themes.hex(g), Themes.contrast(l.glassMu, l.glass) >= 4.5)
        }
    }

    @Test fun aNotificationsTextReadsInEveryThemeAndOnAnyGray() {
        val grays = (0..255 step 5).map { Themes.Palette(0xff38bdf8.toInt(), 0xffa78bfa.toInt(), (0xff shl 24) or (it * 0x010101)) }
        for (p in Themes.ALL.flatMap { listOf(it.dark, it.light) } + grays) {
            val l = OverlayLook(p)
            val row = Themes.mix(l.glass, l.glassInk, 0.08f) // a button, or a row of the list
            val name = Themes.hex(p.ground)
            for ((what, c) in listOf("text" to l.colors.tx, "message" to l.colors.mu, "time" to l.colors.fa, "Live" to l.glassLabel, "Critical" to l.glassRose))
                assertTrue("$name: $what ${Themes.hex(c)} on ${Themes.hex(row)}", Themes.contrast(c, row) >= 4.5)
            assertTrue("$name: Important", Themes.contrast(l.glassAmber, l.glass) >= 4.5)
            for ((what, c) in listOf("title" to l.groundColors.tx, "message" to l.groundColors.mu, "Critical" to l.groundRose))
                assertTrue("$name: the alert's $what ${Themes.hex(c)}", Themes.contrast(c, p.ground) >= 4.5)
        }
    }

    /** Drawn for real and measured all over: where [ThemedBackdrop.textReads] keeps the lights, the text reads on them. */
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) fun textReadsAllOverTheBackdropWhereItKeepsItsLights() {
        val named = Themes.ALL.flatMap { listOf(it.dark, it.light) }
        for (p in named) assertTrue(Themes.hex(p.ground), ThemedBackdrop.textReads(p))
        val black = 0xff000000.toInt()
        val white = 0xffffffff.toInt()
        assertFalse(ThemedBackdrop.textReads(Themes.Palette(black, black, 0xff787878.toInt())))
        assertFalse(ThemedBackdrop.textReads(Themes.Palette(white, white, 0xff757575.toInt())))
        val red = 0xffff0000.toInt()
        val green = 0xff00ff00.toInt()
        assertFalse("darkest partway into the light", ThemedBackdrop.textReads(Themes.Palette(green, green, red)))
        val grays = listOf(black, white).flatMap { l -> (0..255 step 3).map { Themes.Palette(l, l, (0xff shl 24) or (it * 0x010101)) } }
        fun colors(vararg levels: Int) = levels.flatMap { r -> levels.flatMap { g -> levels.map { b -> Color.rgb(r, g, b) } } }
        val colored = colors(0, 255).flatMap { a -> colors(0, 255).flatMap { b -> colors(0, 128, 255).map { Themes.Palette(a, b, it) } } }
        val bitmap = Bitmap.createBitmap(48, 24, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(48 * 24)
        for (p in (named + grays + colored).filter(ThemedBackdrop::textReads)) {
            ThemedBackdrop(p).apply { setBounds(0, 0, 48, 24) }.draw(Canvas(bitmap))
            bitmap.getPixels(pixels, 0, 48, 0, 0, 48, 24)
            val l = OverlayLook(p)
            val middle = pixels.toList().subList(48 * 9, 48 * 15) // the "Critical" label's height
            for ((what, c, on) in listOf(Triple("title", p.ink, pixels.toList()), Triple("message", l.groundColors.mu, pixels.toList()), Triple("Critical", l.groundRose, middle))) {
                val worst = on.distinct().minOf { Themes.contrast(c, it) }
                assertTrue("$what, ${Themes.hex(p.a)} and ${Themes.hex(p.b)} on ${Themes.hex(p.ground)}: $worst", worst >= 4.4) // 4.5, less a dithered step
            }
        }
    }

    @Test fun theTextReadsAndTheLastSecondsStayAmberInEveryTheme() {
        val custom = Themes.custom(
            Themes.Palette(0xfffde68a.toInt(), 0xfffef3c7.toInt(), 0xfffffbeb.toInt()), // pale lights on a pale ground
            Themes.Palette(0xff1e293b.toInt(), 0xff334155.toInt(), 0xff0f172a.toInt()), // dark lights on a dark ground
        )
        for (theme in Themes.ALL + custom) for (p in listOf(theme.dark, theme.light)) {
            val l = TimerLook(p)
            val name = "${theme.name} ${Themes.hex(p.ground)}"
            assertTrue(name, Themes.contrast(l.ink, p.ground) >= 4.5)
            assertTrue("$name: the last seconds' text", Themes.contrast(l.hotText, p.ground) >= 4.5)
            assertTrue("$name: the last seconds' label on glass", Themes.contrast(l.hotGlassText, l.glass) >= 4.5)
            assertTrue("$name: the last seconds' digits, on the glass", Themes.contrast(l.hotDigits, l.glass) >= 3.0)
            assertTrue("$name: the digits and the chip's label, on the glass", Themes.contrast(l.glassInk, l.glass) >= 4.5)
            assertTrue("$name: paused digits, on the glass", Themes.contrast(l.glassMu, l.glass) >= 4.5)
            assertTrue("$name: the drag guide's target", Themes.contrast(l.accent, p.ground) >= 3.0)
            assertTrue("$name: the chip's arrow and the peek's arc, on the glass", Themes.contrast(l.glassAccent, l.glass) >= 3.0)
            assertTrue("$name: pill/board progress bar start, on the glass", Themes.contrast(l.glassProgressA, l.glass) >= 3.0)
            assertTrue("$name: pill/board progress bar end, on the glass", Themes.contrast(l.glassProgressB, l.glass) >= 3.0)
            assertTrue("$name: urgent progress bar, on the glass", Themes.contrast(l.glassHotBar, l.glass) >= 3.0)
            if (l.light) {
                assertTrue("$name: light edge glow a readable", Themes.contrast(l.glowA, p.ground) >= 3.0)
                assertTrue("$name: light edge glow b readable", Themes.contrast(l.glowB, p.ground) >= 3.0)
                assertTrue("$name: light edge glow amber readable", Themes.contrast(l.glowAmber, p.ground) >= 3.0)
            }
            assertEquals("$name: amber is a status color", TimerLook.AMBER, l.hotRing)
            assertEquals(!p.darkGround, l.light)
        }
    }
}
