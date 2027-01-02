/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Application
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import dev.glassworks.i18n.Language
import dev.glassworks.radio.FixedReadout
import dev.glassworks.radio.RadioMode
import dev.glassworks.ui.ChoiceTile
import dev.glassworks.ui.Mockup
import dev.glassworks.ui.SetupLight
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** "Got smart lights or sensors?" on setup's own screen: what there is to see, to touch, to hear and to reach by keys. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RadioQuestionTest {
    private val s1 = RadioPages.Screen(1440, 720, 240)
    private val screens = listOf(s1, RadioPages.Screen(480, 480, 160), RadioPages.Screen(720, 720, 240), RadioPages.Screen(1280, 800, 160),
        RadioPages.Screen(720, 1440, 240), RadioPages.Screen(750, 1334, 240))

    @Before fun font() = Mockup.interFromSources()
    @After fun reset() {
        Language.setProfile(null)
        SetupLight.now = SetupLight.BRAND
        Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    }

    private fun open(on: RadioPages.Screen = s1, language: String = "en", letters: Float = 1f) = RadioPages.show(on, language, RadioPages.Page.QUESTION, letters = letters)

    /** The choice at [i] from the top, tapped, then [half] of it. */
    private fun pick(s: SetupOverlay, on: RadioPages.Screen, i: Int, half: String? = null) {
        SetupEyes.tiles(s)[i].performClick()
        Mockup.idle()
        RadioPages.draw(s, on)
        if (half != null) { half(s, half).performClick(); Mockup.idle(); RadioPages.draw(s, on) }
    }

    private fun halves(s: View) = SetupEyes.tiles(s).flatMap { t -> SetupEyes.views(t).filter { it !== t && it.isClickable && it.isShown } }.map { it as TextView }
    private fun half(s: View, name: String) = halves(s).single { it.text.toString() == name }

    /** Every size, in the language with the longest words too, and with large letters. */
    @Test fun everythingIsWholeAndLargeEnoughForAFinger() {
        for (on in screens) for (language in listOf("en", "de")) for (letters in listOf(1f, 1.3f)) for (i in listOf(0, 1)) {
            val s = open(on, language, letters)
            pick(s, on, i, "Thread")
            val at = "$on, $language, letters x $letters, choice $i"
            SetupEyes.assertWhole(at, s, on.w, on.h)
            assertEquals(at, 2, halves(s).size)
            for (v in SetupEyes.tiles(s) + halves(s)) SetupEyes.box(s, v).let { b -> assertTrue("$at: ${v.javaClass.simpleName} is $b", b.height() >= 48 * on.dpi / 160 - 1 && b.width() >= 48 * on.dpi / 160 - 1) }
            for (t in SetupEyes.views(SetupEyes.tiles(s)[i]).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }) {
                assertTrue("$at: '${t.text}' is cut", (0 until t.lineCount).all { t.layout.getEllipsisCount(it) == 0 } && t.layout.height <= t.height)
            }
        }
    }

    /** As it was drawn: on these the whole question is there at once, heading and all, whatever is picked. */
    @Test fun nothingScrollsInEnglish() {
        for (on in screens) for (i in listOf(0, 1)) {
            val s = open(on)
            pick(s, on, i, "Zigbee")
            assertFalse("$on, choice $i", SetupEyes.scroll(s).run { canScrollVertically(1) || canScrollVertically(-1) })
        }
    }

    /** At 480 x 480 the words are drawn smaller, and the last row of a "g" was gone. */
    @Test fun theTailsOfTheLettersHaveRoom() {
        val on = screens[1]
        val s = open(on)
        pick(s, on, 0, "Thread")
        val lines = SetupEyes.tiles(s).map { it.line } + SetupEyes.shown(s).single { it.text.toString() == "Makes this panel a Thread repeater." }
        for (t in lines) assertTrue("'${t.text}' ends at ${t.layout.height} of ${t.height}", t.height - t.layout.height >= 2)
    }

    /** What opens is in sight without a scroll, also where it ends below the edge of a small screen. */
    @Test fun whatOpensIsInSight() {
        for (on in screens) for (language in listOf("en", "de")) for (letters in listOf(1f, 1.3f)) for (i in listOf(0, 1)) {
            val s = open(on, language, letters)
            s.layoutParams = s.layoutParams.apply { width = on.w; height = on.h } // the scroll happens in the window's own layout
            Mockup.idle()
            SetupEyes.tiles(s)[i].performClick()
            Mockup.idle()
            for (half in halves(s)) assertTrue("$on, $language, letters x $letters, choice $i: ${half.text} ${SetupEyes.seen(s, half)} of ${SetupEyes.box(s, half)}", SetupEyes.whole(s, half))
        }
    }

    /** Setup draws its step every second or so: with a choice open too that lays nothing out. */
    @Test fun drawnAgainNothingMoves() {
        for (half in listOf(null, "Thread")) {
            val s = open()
            pick(s, s1, 0, half)
            s.render(s.model!!)
            Mockup.idle()
            Mockup.layout(s, s1.w, s1.h)
            s.render(s.model!!)
            assertFalse("with $half", s.isLayoutRequested)
        }
    }

    @Test fun continueWaitsForZigbeeOrThread() {
        val s = open()
        assertTrue("Not now is an answer", SetupEyes.go(s)!!.isEnabled)
        pick(s, s1, 0)
        assertEquals("Continue", SetupEyes.go(s)!!.text.toString())
        assertFalse(SetupEyes.go(s)!!.isEnabled)
        assertTrue(SetupEyes.sees(s, "Choose Zigbee or Thread to continue."))
        pick(s, s1, 0, "Thread")
        assertTrue(SetupEyes.go(s)!!.isEnabled)
        assertTrue(SetupEyes.sees(s, "Makes this panel a Thread repeater."))
    }

    /** Waiting for somebody isn't work: the way back stays. The radio has a role here, else setup's flow has no such step without Panes' answer. */
    @Test fun theWayBackStaysWhileItWaits() {
        val s = RadioPages.show(s1, "en", RadioPages.Page.QUESTION, readout = FixedReadout(null, mode = RadioMode.ZIGBEE_TCP))
        fun arrow() = SetupEyes.views(s).any { it.isShown && it.isClickable && it.contentDescription == "Back" }
        assertTrue("with an answer", SetupEyes.go(s)!!.isEnabled && arrow())
        pick(s, s1, 0)
        assertFalse(SetupEyes.go(s)!!.isEnabled)
        assertTrue("without one", arrow())
        assertTrue("Android's Back too", s.back())
    }

    @Suppress("DEPRECATION")
    private fun said(v: View): AccessibilityNodeInfo = v.createAccessibilityNodeInfo()

    @Suppress("DEPRECATION") // isChecked: its replacement is Android 16's
    @Test fun aScreenReaderHearsOneGroupInTheOther() {
        val s = open()
        pick(s, s1, 1)
        val tiles = SetupEyes.tiles(s)
        val group = said(tiles[0].parent as View)
        assertEquals("android.widget.RadioGroup", group.className)
        assertEquals(3, group.collectionInfo.rowCount)
        assertEquals(AccessibilityNodeInfo.CollectionInfo.SELECTION_MODE_SINGLE, group.collectionInfo.selectionMode)
        assertEquals(listOf(0, 1, 2), tiles.map { said(it).collectionItemInfo.rowIndex })
        assertTrue(tiles.all { said(it).className == "android.widget.RadioButton" && said(it).isCheckable })
        assertEquals(listOf(false, true, false), tiles.map { said(it).isChecked })
        assertEquals("Connect new devices here, Smart lights, buttons and sensors join this panel., Choose Zigbee or Thread to continue.", said(tiles[1]).text.toString())
        pick(s, s1, 1, "Zigbee")
        assertEquals("the choice says which half it is", "Connect new devices here, Smart lights, buttons and sensors join this panel., Zigbee, For ZHA or Zigbee2MQTT. Makes this panel a Zigbee coordinator.",
            said(SetupEyes.tiles(s)[1]).text.toString())
        assertEquals("Not now, It's in Settings when you want it.", said(SetupEyes.tiles(s)[2]).text.toString())
        val inner = half(s, "Zigbee").parent as View
        assertSame("inside its choice", SetupEyes.tiles(s)[1], SetupEyes.up(inner).first { it is ChoiceTile })
        assertEquals("android.widget.RadioGroup", said(inner).className)
        assertEquals("Zigbee or Thread", said(inner).contentDescription.toString())
        assertEquals(2, said(inner).collectionInfo.columnCount)
        assertEquals(listOf("Zigbee, For ZHA or Zigbee2MQTT. Makes this panel a Zigbee coordinator." to true, "Thread" to false), halves(s).map { said(it).text.toString() to said(it).isChecked })
        assertEquals("the tile's own light isn't theirs", listOf(true, false), halves(s).map { said(it).isSelected })
        val line = SetupEyes.shown(s).single { it.text.toString() == "For ZHA or Zigbee2MQTT. Makes this panel a Zigbee coordinator." }
        assertEquals("nor the line's, or what holds them", listOf(false, false, false), listOf(line, inner, line.parent as View).map { said(it).isSelected })
        assertTrue(halves(s).all { said(it).className == "android.widget.RadioButton" && it.isFocusable })
    }

    /** Down goes through the choices and into the one that's open, and a tap leaves the focus where it is. */
    @Test fun theKeysGoDownTheScreen() {
        val s = open()
        pick(s, s1, 0)
        val (join, connect, off) = SetupEyes.tiles(s)
        val group = join.parent as ViewGroup
        assertEquals(listOf(join, half(s, "Zigbee"), half(s, "Thread"), connect, off), ArrayList<View>().also { group.addFocusables(it, View.FOCUS_FORWARD, View.FOCUSABLES_ALL) })
        // The test's window is in touch mode, where the keys would find nothing.
        SetupEyes.views(s).filter { it.isFocusable }.forEach { it.isFocusableInTouchMode = true }
        assertSame(half(s, "Thread"), half(s, "Zigbee").focusSearch(View.FOCUS_RIGHT))
        assertSame(connect, half(s, "Thread").focusSearch(View.FOCUS_DOWN))
        val thread = half(s, "Thread")
        assertTrue(thread.requestFocus())
        thread.performClick()
        Mockup.idle()
        RadioPages.draw(s, s1)
        assertTrue("it's the same view still", thread.isFocused && thread.isShown)
    }

    @Test fun fromRightToLeftItIsMirrored() {
        RuntimeEnvironment.getApplication().applicationInfo.let { it.flags = it.flags or ApplicationInfo.FLAG_SUPPORTS_RTL }
        for (on in screens) {
            val s = open(on)
            s.context.applicationInfo.let { it.flags = it.flags or ApplicationInfo.FLAG_SUPPORTS_RTL }
            s.layoutDirection = View.LAYOUT_DIRECTION_RTL
            pick(s, on, 0, "Zigbee")
            val zigbee = half(s, "Zigbee")
            assertTrue("$on: Zigbee comes first, at the right", SetupEyes.box(s, zigbee).left >= SetupEyes.box(s, half(s, "Thread")).right)
            assertTrue("$on: its ring too", zigbee.compoundPaddingRight > zigbee.compoundPaddingLeft)
            SetupEyes.assertWhole("$on from right to left", s, on.w, on.h)
        }
    }

    private fun picture(v: View) = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it).apply { drawColor(Color.BLACK) }) }

    /** The choice that's picked is lit by the home, as on every other step; Zigbee and Thread have no color of their own. */
    @Test fun itsColorsAreTheHomes() {
        val s = open()
        pick(s, s1, 1, "Zigbee")
        fun edge(): Int = picture(SetupEyes.tiles(s)[1]).let { it.getPixel(it.width / 2, it.height - 1) }
        fun hue(c: Int) = FloatArray(3).also { Color.colorToHSV(c, it) }[0]
        fun gray(c: Int) = maxOf(Color.red(c), Color.green(c), Color.blue(c)) - minOf(Color.red(c), Color.green(c), Color.blue(c)) < 16
        val brand = hue(edge())
        assertEquals("before the sign-in the brand's", hue(SetupLight.BRAND.a), brand, 12f)
        for ((primary, accent, chosen) in listOf(Triple("#03a9f4", "#ff9800", false), Triple("#fbbf6b", "#2dd4bf", true), Triple("#4caf50", "#4caf50", true))) {
            val light = SetupLight.forHome(primary, accent, chosen)!!
            s.greet(null, light)
            Mockup.idle()
            RadioPages.draw(s, s1)
            assertEquals("$primary", hue(light.a), hue(edge()), 12f)
            val zigbee = picture(half(s, "Zigbee"))
            assertTrue("$primary: the half stays white", gray(zigbee.getPixel(zigbee.width * 3 / 4, zigbee.height / 2)))
        }
    }

    /** With Android's animations removed what a tap changes is there at once. */
    @Test fun withoutAnimationsNothingMoves() {
        fun settlesAtOnce(scale: Float): Boolean {
            Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, scale)
            val s = open()
            val tile = SetupEyes.tiles(s)[2] // lit: it goes out
            SetupEyes.tiles(s)[0].performClick()
            val now = picture(tile)
            Mockup.idle()
            return now.sameAs(picture(tile))
        }
        assertTrue(settlesAtOnce(0f))
        assertFalse("with them, its light goes slowly", settlesAtOnce(1f))
    }
}
