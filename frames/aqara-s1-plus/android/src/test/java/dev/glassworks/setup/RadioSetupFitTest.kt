/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Application
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.i18n.Language
import dev.glassworks.i18n.Languages
import dev.glassworks.radio.FixedReadout
import dev.glassworks.radio.ui.RadioFollowUp
import dev.glassworks.radio.ui.RadioSetupScreen
import dev.glassworks.radio.ui.RoleStyle
import dev.glassworks.testing.EndsScreens
import dev.glassworks.ui.Mockup
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.junit.Rule
import dev.glassworks.ui.LightInPlace

/**
 * Setup's last radio page has an address to type into Home Assistant: the serial path or the border router's URL. It's
 * whole and in sight without scrolling. It was cut off under the QR code, and only the mock-ups said so.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RadioSetupFitTest {
    @get:Rule val screens = EndsScreens()
    @get:Rule val light = LightInPlace()
    private val ip = "198.51.100.123" // as long as an address in a home gets

    @Before fun font() = Mockup.interFromSources()
    @After fun language() = Language.setProfile(null)

    private fun views(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
    }

    /** Setup's last radio page on a [w] x [h] px screen. */
    private fun page(w: Int, h: Int, dpi: Int, language: String, page: RadioPages.Page) = RadioPages.show(RadioPages.Screen(w, h, dpi), language, page, ip)

    private fun address(s: SetupOverlay) = views(s).filterIsInstance<TextView>().single { it.isShown && ip in it.text }

    private fun code(s: SetupOverlay) =
        views(s).single { it.isShown && it.contentDescription?.isNotEmpty() == true && it.width == it.height && it.width >= 130 * s.resources.displayMetrics.density }

    /** What's wrong with the page [s] shows. */
    private fun wrong(s: SetupOverlay, at: String, code: Boolean): List<String> {
        val wrong = ArrayList<String>()
        val address = address(s)
        val scroll = generateSequence(address.parent) { it.parent }.filterIsInstance<ScrollView>().first()
        // What's in the part that fades out can't be read.
        val end = scroll.height - if (scroll.canScrollVertically(1)) scroll.verticalFadingEdgeLength else 0
        fun bottom(v: View) = Rect(0, 0, v.width, v.height).also { scroll.offsetDescendantRectToMyCoords(v, it) }.bottom
        val lines = address.layout
        if (lines.lineCount != 1 || lines.getEllipsisCount(0) != 0) wrong += "$at: the address isn't whole"
        if (bottom(address) > end) wrong += "$at: the address ends ${bottom(address) - end} px too low"
        if (code) {
            val qr = code(s)
            // Its white rim may start to fade: that still scans.
            if (bottom(qr) > scroll.height) wrong += "$at: the code ends ${bottom(qr) - scroll.height} px too low"
        }
        return wrong
    }

    /** What's wrong with the page, in [languages]. */
    private fun wrong(w: Int, h: Int, dpi: Int, languages: Collection<String>, code: Boolean): List<String> {
        val wrong = ArrayList<String>()
        for (language in languages) for (page in PAGES) {
            val s = page(w, h, dpi, language, page)
            val at = "$w x $h px at $dpi dpi, $language, $page"
            wrong += wrong(s, at, code)
            screens.end()
        }
        return wrong
    }

    /** The panels with a radio, in every language: the code to scan is in sight too. */
    @Test fun onThePanelsWithARadio() = assertEquals(emptyList<String>(), listOf(
        Triple(1440, 720, 240), // Aqara S1 Plus
        Triple(750, 1334, 240), Triple(750, 1334, 250), // NSPanel Pro 120, its own density and the one it's set to
        Triple(480, 480, 160), // NSPanel Pro, second generation
    ).flatMap { (w, h, dpi) -> wrong(w, h, dpi, Languages.tags, code = true) })

    /** Any other size and density, in English and the languages with the longest words. */
    @Test fun onOtherScreens() = assertEquals(emptyList<String>(), listOf(
        Triple(1440, 720, listOf(213, 320)),
        Triple(480, 480, listOf(120)),
        Triple(720, 1280, listOf(160, 213, 240, 320)),
        Triple(800, 1280, listOf(160, 213, 240, 320)),
    ).flatMap { (w, h, all) -> all.flatMap { dpi -> wrong(w, h, dpi, listOf("en", "de", "es", "fr"), code = false) } })

    /** 360 and 320 dp square, smaller than any panel with a radio: longer words than English scroll there. */
    @Test fun onTheSmallestSquares() =
        assertEquals(emptyList<String>(), listOf(213, 240).flatMap { wrong(480, 480, it, listOf("en"), code = false) })

    /** The code goes under the words and back beside them while setup measures its column. That comes to rest, on Android 8.1 too. */
    @Test @Config(sdk = [27, 34]) fun itSettlesWhenTheWidthChanges() {
        for (page in PAGES) {
            val s = page(480, 480, 160, "en", page)
            var layouts = 0
            s.viewTreeObserver.addOnGlobalLayoutListener { layouts++ }
            for (w in listOf(360, 480, 360, 480)) {
                layouts = 0
                s.layoutParams = s.layoutParams.apply { width = w; height = 480 } // the test's window is lower than the screen
                Mockup.idle()
                assertTrue("$page at $w: $layouts layouts", layouts in 1..3)
                layouts = 0
                Mockup.idle()
                assertEquals("$page at $w: still laying out", 0, layouts)
                assertEquals("$page at $w", emptyList<String>(), wrong(s, "$w px", code = false))
            }
        }
    }

    private fun strip(s: SetupOverlay, page: RadioPages.Page) =
        views(s).filterIsInstance<TextView>().any { it.text.toString() == RoleStyle.header(page.mode) && it.isShown && (it.parent as View).height > 0 }

    /** "Running" is beside the title instead. */
    private fun sign(s: SetupOverlay) = views(s).filterIsInstance<TextView>().any { it.isShown && it.compoundDrawables[2] != null }

    /** Large letters move the code under the address only when they're very large, and don't hide the address. */
    @Test fun withLargeLetters() {
        val wrong = ArrayList<String>()
        for (on in PANELS) for (letters in listOf(1f, 1.15f, 1.3f, 2f)) for (language in listOf("en", "de")) for (page in PAGES + RadioPages.Page.ERROR) {
            val s = RadioPages.show(on, language, page, ip, letters = letters)
            val at = "$on, letters x $letters, $language, $page"
            // Twice as large, what went wrong and a heading on two lines take the whole of the smallest screen: it scrolls.
            if (letters < 2f || page != RadioPages.Page.ERROR) wrong += wrong(s, at, code = false)
            val address = SetupEyes.box(s, address(s))
            val beside = SetupEyes.box(s, code(s)).right <= address.left
            if (beside != (letters < 2f || !on.over)) wrong += "$at: the code is ${if (beside) "beside" else "under"} the address"
            screens.end()
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    @Test fun theTitleFollowsTheRadioThroughFailureAndRecovery() {
        val on = RadioPages.Screen(480, 480, 160)
        val radio = FixedReadout(RadioPages.facts(RadioPages.Page.ERROR, ip))
        val s = RadioPages.show(on, "en", RadioPages.Page.ERROR, ip, readout = radio)
        for (page in listOf(RadioPages.Page.ERROR, RadioPages.Page.ZIGBEE, RadioPages.Page.ERROR)) {
            radio.facts = RadioPages.facts(page, ip)
            RadioPages.draw(s, on)
            val words = SetupEyes.texts(s)
            val failed = page == RadioPages.Page.ERROR
            assertEquals(failed, "Zigbee coordinator isn't working" in words)
            assertEquals(!failed, "Zigbee coordinator is on" in words)
            assertEquals(failed, "Try restarting the panel. The radio didn't answer." in words)
            assertFalse(words.any { "cpcd" in it })
        }
    }

    /** What went wrong is said first, and the address stands right under it. */
    @Test fun anErrorComesFirst() {
        val problems = ArrayList<String>()
        val squares = listOf(213, 320, 420).map { dpi -> RadioPages.Screen(3 * dpi, 3 * dpi, dpi) }
        for (on in PANELS + squares) for (language in Languages.tags) for (page in PAGES) {
            val radio = FixedReadout(RadioPages.facts(page, ip))
            val s = RadioPages.show(on, language, page, ip, readout = radio)
            // Include failures from the previous role too: the controller can report a failed switch.
            val cases = listOf(
                "cpcd socket missing", "Silicon Labs zigbeed keeps exiting (try the Aqara stack)",
                "radio firmware missing after an interrupted flash: flash Aqara stock", "interrupted switch, recovery failed",
                "no glassworks_serial_bridge in the boot image", "joining failed 21 times (dataset rejected?): send a new one",
                "join failed", "leave failed", "firewall rules for tcp:6638 could not be set", "unknown failure",
                "reinstall the radio frame bundle to restore SONOFF",
            ).map { RadioPages.facts(page, ip).copy(status = "error ${page.mode.label}: $it") }
            val longest = cases.sortedByDescending { RadioFollowUp.statusDetail(it).length }.take(3)
            val old = RadioPages.facts(page, ip).copy(status = "${page.mode.label} needs the root helper v4 or newer")
            for (facts in longest + old) {
                val advice = RadioFollowUp.statusDetail(facts)
                radio.facts = facts
                RadioPages.draw(s, on)
                val at = "$on, $language, $page, $advice"
                val error = SetupEyes.shown(s).single { it.text.toString() == advice }
                assertTrue("$at: the error is in sight", SetupEyes.whole(s, error))
                assertTrue("$at: the address is under it", SetupEyes.box(s, error).bottom <= SetupEyes.box(s, address(s)).top)
                problems += wrong(s, at, code = false)
            }
            screens.end()
        }
        assertEquals("", problems.joinToString("\n"))
    }

    @Test fun theTimeoutIsInSightUnderTheChoices() {
        for (on in PANELS) for (language in Languages.tags) {
            val s = RadioPages.show(on, language, RadioPages.Page.QUESTION, timeout = true)
            val status = SetupEyes.shown(s).single { RadioSetupScreen.DIDNT_ANSWER in it.text }
            assertTrue("$on, $language: the timeout is in sight", SetupEyes.whole(s, status))
            assertTrue("$on, $language: the timeout is whole", (0 until status.lineCount).all { status.layout.getEllipsisCount(it) == 0 })
            screens.end()
        }
    }

    /** One page as the radio goes on: the strip is back whenever there's no address it would push out. */
    @Test fun theStripComesBack() {
        val on = RadioPages.Screen(480, 480, 160)
        val radio = FixedReadout(RadioPages.facts(RadioPages.Page.ZIGBEE, ip))
        val s = RadioPages.show(on, "en", RadioPages.Page.ZIGBEE, ip, readout = radio)
        fun becomes(page: RadioPages.Page) {
            radio.facts = RadioPages.facts(page, ip)
            RadioPages.draw(s, on)
        }
        val pages = listOf(RadioPages.Page.ZIGBEE, RadioPages.Page.ERROR, RadioPages.Page.JOINING, RadioPages.Page.QUESTION, RadioPages.Page.ZIGBEE, RadioPages.Page.JOINED, RadioPages.Page.BORDER)
        for (page in pages) {
            becomes(page)
            val address = page in PAGES || page == RadioPages.Page.ERROR
            val off = page == RadioPages.Page.QUESTION
            assertEquals("$page: the strip", !address && !off, strip(s, page))
            assertEquals("$page: beside the title", address, sign(s))
            if (address) assertEquals("", wrong(s, "$page", code = false).joinToString("\n"))
            // As a page that begins with it has it.
            fun words(o: SetupOverlay) = SetupEyes.shown(o).map { "${it.text} at ${SetupEyes.seen(o, it)}" }.toList()
            val changed = words(s) // showing another page lays this one out in the test's own window
            assertEquals("$page", words(RadioPages.show(on, "en", RadioPages.Page.ZIGBEE, ip, readout = FixedReadout(RadioPages.facts(page, ip)))), changed)
        }
    }

    /** The card's strip repeats the page's title. It goes where it would push the address out. */
    @Test fun theStripGoesOnlyForTheAddress() {
        for (page in PAGES) {
            for ((w, h, dpi) in listOf(Triple(1440, 720, 240), Triple(750, 1334, 250))) {
                val s = page(w, h, dpi, "en", page)
                assertTrue("$page at $w x $h", strip(s, page))
                assertFalse("$page at $w x $h: twice", sign(s))
            }
            val small = page(480, 480, 160, "en", page)
            assertFalse("$page, NSPanel Pro gen 2", strip(small, page))
            assertTrue("$page, NSPanel Pro gen 2", sign(small))
        }
    }

    private companion object {
        /** The pages with an address. */
        val PAGES = listOf(RadioPages.Page.ZIGBEE, RadioPages.Page.BORDER)

        /** The panels with a radio: Aqara S1 Plus, NSPanel Pro 120 and the second generation. */
        val PANELS = listOf(RadioPages.Screen(1440, 720, 240), RadioPages.Screen(750, 1334, 250), RadioPages.Screen(480, 480, 160))
    }
}
