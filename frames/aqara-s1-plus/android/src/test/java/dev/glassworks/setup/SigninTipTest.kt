/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Application
import android.content.Context
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.auth.SignInServer.Phone
import dev.glassworks.frame.Frame
import dev.glassworks.i18n.Catalog
import dev.glassworks.i18n.Language
import dev.glassworks.i18n.Languages
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The tip about a user of the panel's own, at its first sign-in: a quiet line that takes no room from the code or the button.
 * `-Ps1MockupDir=<dir>` keeps the pictures. ([SetupShapesTest] walks every shape with it.)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h480dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SigninTipTest {
    @get:Rule val lightInPlace = LightInPlace()

    @Before fun ready() = Mockup.interFromSources()
    @After fun reset() { RuntimeEnvironment.setFontScale(1f); Language.setProfile(null) }

    private val first = SetupOverlay.Model(step = SetupFlow.SIGNIN, done = setOf(SetupFlow.WIFI), wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Maple Street"),
        haUrl = "http://homeassistant.local:8123", haSource = "mdns", panelIp = "192.0.2.10", signedIn = false, homeChosen = true, signinTip = true)
    private val tip get() = Catalog("auth")("auth.signin.tip")
    private val instead get() = Catalog("onboarding")("onboarding.signin.on_panel")

    private fun screen(w: Int = 480, h: Int = 480, rtl: Boolean = false, frame: (Context) -> Frame = { TestFrames.tablet(it) }, m: SetupOverlay.Model = first): SetupOverlay {
        val a = Mockup.activity()
        val s = SetupOverlay(a, frame(a))
        if (rtl) s.layoutDirection = View.LAYOUT_DIRECTION_RTL
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        SetupEyes.stage(s).inPlace = true
        s.draw(m, w, h)
        return s
    }

    private fun SetupOverlay.draw(m: SetupOverlay.Model, w: Int = 480, h: Int = 480) { render(m); Mockup.idle(); Mockup.layout(this, w, h) }
    private fun SetupOverlay.line(text: String): TextView = SetupEyes.shown(this).single { it.text.toString() == text }
    private fun SetupOverlay.tipSeen() = SetupEyes.shown(this).any { it.text.toString() == tip && !SetupEyes.seen(this, it).isEmpty }

    @Test fun onlyAPanelsFirstSignInHasIt() {
        assertEquals("Tip: Give the panel its own Home Assistant user, not an administrator.", tip)
        assertTrue(screen().tipSeen())
        for ((why, m) in listOf(
            "signed in before" to first.copy(signinTip = false),
            "Home Assistant moved" to first.copy(signinMoved = true),
            "the phone has the page, which has it" to first.copy(phone = SetupSignals.PhoneSignIn(Phone.OPENED, android.os.SystemClock.elapsedRealtime())),
            "what went wrong comes first" to first.copy(phone = SetupSignals.PhoneSignIn(Phone.FAILED, android.os.SystemClock.elapsedRealtime())),
            "Add it" to first.copy(step = SetupFlow.HA, done = setOf(SetupFlow.WIFI, SetupFlow.SIGNIN), signedIn = true),
        )) assertFalse(why, screen(m = m).tipSeen())
    }

    /** Home Assistant doesn't answer: that's what the line is for then, and it's read out. */
    @Test fun noAnswerTakesItsPlaceAndGivesItBack() {
        val s = screen()
        val line = s.line(tip)
        s.page = { SetupOverlay.PageState.STUCK }
        s.draw(first)
        assertEquals(Catalog("onboarding")("onboarding.signin.no_answer"), line.text.toString().substringBefore(" Tap"))
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, line.accessibilityLiveRegion)
        s.page = { SetupOverlay.PageState.READY }
        s.draw(first)
        assertTrue(s.tipSeen())
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_NONE, line.accessibilityLiveRegion)
    }

    /** The step is drawn again every couple of seconds: nothing of it is read out again, or ahead of the explanation. */
    @Test fun aScreenReaderComesToItOnceAfterTheExplanation() {
        val s = screen()
        val tips = s.line(tip)
        var changes = 0
        tips.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) { changes++ }
            override fun afterTextChanged(t: android.text.Editable?) = Unit
        })
        repeat(3) { s.draw(first) }
        assertEquals(0, changes)
        assertEquals("it isn't read out by itself", View.ACCESSIBILITY_LIVE_REGION_NONE, tips.accessibilityLiveRegion)
        val order = SetupEyes.shown(s).map { it.text.toString() }.toList()
        val body = Catalog("onboarding")("onboarding.signin.body")
        assertEquals("$order", listOf(body, tip, instead), order.filter { it in listOf(body, tip, instead) })
        assertFalse("not a button", tips.isClickable || tips.isFocusable)
    }

    /** Where things are, taken down at once: the next screen's activity has this one laid out anew, in its own window. */
    private class Seen(s: SetupOverlay, button: String) {
        val code = SetupEyes.held(s)!!
        val button = SetupEyes.box(s, SetupEyes.shown(s).single { it.text.toString() == button }).let { it.width() to it.height() }
        val scrolls = SetupEyes.scroll(s).canScrollVertically(1)
        val lines = SetupEyes.shown(s).associate { it.text.toString() to SetupEyes.box(s, it) }
    }

    private class Shape(val name: String, val w: Int, val h: Int, val frame: (Context) -> Frame)

    /** In every language: the code and the button as large as without it, all of it whole and nothing scrolling. */
    private fun fits(shape: Shape, rtl: Boolean = false) {
        for (l in Languages.tags) {
            Language.setProfile(l)
            val at = "${shape.name} $l"
            val without = Seen(screen(shape.w, shape.h, rtl, shape.frame, first.copy(signinTip = false)), instead)
            val s = screen(shape.w, shape.h, rtl, shape.frame)
            val with = Seen(s, instead)
            assertEquals("$at: the code", without.code, with.code)
            assertEquals("$at: the button", without.button, with.button)
            assertTrue("$at: the tip is there", s.tipSeen())
            for (v in SetupEyes.shown(s)) assertTrue("$at: '${v.text}' is whole", SetupEyes.whole(s, v))
            assertFalse("$at scrolls", with.scrolls)
            Mockup.assertFullText(s.line(tip))
            assertFalse("$at: over the code", Rect.intersects(with.lines.getValue(tip), with.code))
        }
    }

    private val square = Shape("480x480", 480, 480) { TestFrames.tablet(it) }
    private val s1 = Shape("s1", 1440, 720) { TestFrames.s1() }
    @Test fun onASquare() = fits(square)
    @Test fun onASquareRightToLeft() = fits(square, rtl = true)
    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi") fun onTheS1() = fits(s1)
    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi") fun onTheS1RightToLeft() = fits(s1, rtl = true)

    /** With large letters something has to go on a small screen, and that's the tip: nothing else gives up any room for it. */
    @Test fun withLargeLettersItGivesWay() {
        for (scale in listOf(1.3f, 2f)) for (l in listOf("en", "de")) {
            RuntimeEnvironment.setFontScale(scale)
            Language.setProfile(l)
            val at = "$l at $scale"
            val without = Seen(screen(m = first.copy(signinTip = false)), instead)
            val s = screen()
            val with = Seen(s, instead)
            Mockup.dir?.let { Mockup.save("large-$l-$scale", s, 480, 480) }
            assertEquals("$at: the code", without.code, with.code)
            assertEquals("$at: it scrolls only if it did", without.scrolls, with.scrolls)
            if (s.tipSeen()) assertTrue("$at: whole", SetupEyes.whole(s, s.line(tip)))
            else assertEquals("$at: everything is where it was", without.lines, with.lines - tip)
        }
    }

    @Test fun picturesOfASquare() = picture("480-en", "en", square)
    @Test fun picturesOfASquareInGerman() = picture("480-de", "de", square)
    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi") fun picturesOfTheS1() = picture("s1-en", "en", s1)

    private fun picture(name: String, language: String, shape: Shape) {
        org.junit.Assume.assumeTrue("set -Ps1MockupDir=<dir> to keep them", Mockup.dir != null)
        Language.setProfile(language)
        Mockup.save(name, screen(shape.w, shape.h, frame = shape.frame), shape.w, shape.h)
    }
}
