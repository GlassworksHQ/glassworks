/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.timers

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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The timers take the overlays' theme, follow it when it changes, and maintain WCAG contrast without amber. */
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

    @Test fun thePillsTakeThePickedThemeAndFollowAChange() {
        val prefs = KioskPrefs(RuntimeEnvironment.getApplication())
        prefs.overlayTheme = "dusk/light"
        val t = overlay()
        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 492, true), Entry("e", "Eggs", 420, 220, true)))
        t.refresh()
        assertEquals(2, pills(t).size)
        for (p in pills(t)) assertEquals(Themes.DUSK.light, p.look.palette)
        repeat(3) { System.gc(); System.runFinalization() }
        prefs.overlayTheme = "aurora/dark"
        shadowOf(Looper.getMainLooper()).idle()
        for (p in pills(t)) assertEquals(Themes.AURORA.dark, p.look.palette)
        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 492, true), Entry("e", "Eggs", 420, 220, true), Entry("r", "Rice", 900, 800, true)))
        t.refresh()
        assertEquals(3, pills(t).size)
        for (p in pills(t)) assertEquals(Themes.AURORA.dark, p.look.palette)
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
        KioskPrefs(app).setHaColors(lake, accentChosen = true)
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
        assertTrue(Themes.contrast(l.progressA, l.glass) >= 3.0)
        assertTrue(Themes.contrast(l.progressB, l.glass) >= 3.0)
    }

    @Test fun aMidGrayGroundStillGivesTextThatReadsOnTheGlass() {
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
            val row = Themes.mix(l.glass, l.glassInk, 0.08f)
            val name = Themes.hex(p.ground)
            for ((what, c) in listOf("text" to l.colors.tx, "message" to l.colors.mu, "time" to l.colors.fa, "Live" to l.glassLabel, "Critical" to l.glassRose))
                assertTrue("$name: $what ${Themes.hex(c)} on ${Themes.hex(row)}", Themes.contrast(c, row) >= 4.5)
            assertTrue("$name: Important", Themes.contrast(l.glassAmber, l.glass) >= 4.5)
        }
    }

    @Test fun timerTextAndProgressLineReadInEveryTheme() {
        val custom = Themes.custom(
            Themes.Palette(0xfffde68a.toInt(), 0xfffef3c7.toInt(), 0xfffffbeb.toInt()),
            Themes.Palette(0xff1e293b.toInt(), 0xff334155.toInt(), 0xff0f172a.toInt()),
        )
        for (theme in Themes.ALL + custom) for (p in listOf(theme.dark, theme.light)) {
            val l = TimerLook(p)
            val name = "${theme.name} ${Themes.hex(p.ground)}"
            assertTrue(name, Themes.contrast(l.ink, p.ground) >= 4.5)
            assertTrue("$name: digits and label on glass", Themes.contrast(l.glassInk, l.glass) >= 4.5)
            assertTrue("$name: paused digits on glass", Themes.contrast(l.glassMu, l.glass) >= 4.5)
            assertTrue("$name: drag guide target", Themes.contrast(l.accent, p.ground) >= 3.0)
            assertTrue("$name: chip arrow and peek dot on glass", Themes.contrast(l.glassAccent, l.glass) >= 3.0)
            assertTrue("$name: progress line start on glass", Themes.contrast(l.progressA, l.glass) >= 3.0)
            assertTrue("$name: progress line end on glass", Themes.contrast(l.progressB, l.glass) >= 3.0)
            assertEquals(!p.darkGround, l.light)
        }
    }
}
