/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.app.Application
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.auth.HttpPoster
import dev.glassworks.auth.SignInServer
import dev.glassworks.KioskPrefs
import dev.glassworks.glassworks
import dev.glassworks.manage.AppManage
import dev.glassworks.manage.ManageApi
import dev.glassworks.manage.SettingsBackup
import dev.glassworks.radio.FixedReadout
import dev.glassworks.radio.radioDefinition
import dev.glassworks.s1.KioskApp
import dev.glassworks.ui.Mockup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLog
import org.junit.Rule
import dev.glassworks.ui.LightInPlace

/**
 * The PIN's row and keypad in the menu, and that the keypad fits each screen. With -Ps1MockupDir=<dir> the screens are
 * written as mock-ups (`pin-*`). Made-up PINs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PinPadTest {
    @get:Rule val light = LightInPlace()
    @Before fun inter() = Mockup.interFromSources()

    private val app = RuntimeEnvironment.getApplication()
    private var uptime = 1_000_000L
    private val lock by lazy { PinLock(app.getSharedPreferences("kiosk", Context.MODE_PRIVATE), elapsed = { uptime }) }

    private fun menu(touch: Boolean = true): KioskSettingsOverlay {
        val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
        fun model() = MenuFixture.model(o.context, radioDefinition(o.context, FixedReadout(null, running = true)), pin = lock, panelIp = { "192.0.2.40" },
            hardware = if (touch) MenuFixture.S1_HARDWARE else dev.glassworks.screen.ScreenHardware(dev.glassworks.screen.ScreenHardware.Presence.None, light = false, touch = false))
        o.lock = lock
        o.reload = ::model
        o.show(model())
        Mockup.idle()
        return o
    }

    private fun views(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
    }
    private fun words(o: View) = views(o).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()
    private fun tap(o: View, digits: String) { for (d in digits) views(o).filterIsInstance<TextView>().first { it.isShown && it.text.toString() == d.toString() }.performClick() }
    private fun done(o: View) {
        views(o).first { it.isShown && it.contentDescription == "Done" }.performClick()
        saved(o)
    }
    /** Waits until the pad has its answer, which comes from another thread. */
    private fun saved(o: View) {
        val until = System.currentTimeMillis() + 10_000
        do { Mockup.idle(); Thread.sleep(5) } while ("Checking…" in words(o) && System.currentTimeMillis() < until)
        Mockup.idle()
    }
    private fun row(o: View): View { var v: View = Mockup.label(o, "Settings PIN"); while (!v.isClickable) v = v.parent as View; return v }

    @Test fun chosenTwiceItIsSetThenTurnedOffFromTheMenu() {
        val o = menu()
        o.previewSection(CoreSettings.SECURITY); Mockup.idle()
        row(o).performClick()
        assertTrue(words(o).toString(), "Choose a PIN" in words(o) && "Turn off" !in words(o))
        tap(o, "258")
        assertFalse("too short", views(o).first { it.contentDescription == "Done" }.isEnabled)
        tap(o, "0"); done(o)
        assertTrue("Type it again" in words(o))
        tap(o, "2581"); done(o)
        assertTrue(words(o).toString(), "Those didn't match. Start again." in words(o) && "Choose a PIN" in words(o))
        assertFalse(lock.isSet)
        tap(o, "2580"); done(o); tap(o, "2580"); done(o)
        assertEquals(PinLock.Check.Ok, lock.check("2580"))
        assertTrue("back on the page: ${words(o)}", "Settings PIN" in words(o) && "On" in words(o))

        row(o).performClick()
        assertTrue(words(o).toString(), "Choose a new PIN" in words(o))
        o.back()
        assertTrue("Back leaves the keypad, not the menu", o.isShowing && lock.isSet && "Settings PIN" in words(o))
        row(o).performClick()
        views(o).filterIsInstance<TextView>().first { it.isShown && it.text.toString() == "Turn off" }.performClick()
        saved(o)
        assertFalse(lock.isSet)
        assertTrue(words(o).toString(), "Settings PIN" in words(o))
    }

    /** A key held on a keyboard or a remote is one digit; Delete goes on. */
    @Test fun aHeldKeyIsOneDigit() {
        lock.set("2580")
        val o = menu()
        fun down(code: Int, times: Int) = repeat(times) { assertTrue(o.onKeyDown(code, android.view.KeyEvent(0, 0, android.view.KeyEvent.ACTION_DOWN, code, it))) }
        fun typed() = views(o).first { it.isShown && it.javaClass.simpleName == "Dots" }.contentDescription.toString()
        val none = typed()
        down(android.view.KeyEvent.KEYCODE_2, 6)
        val one = typed()
        down(android.view.KeyEvent.KEYCODE_NUMPAD_5, 6)
        assertTrue("$none, $one, ${typed()}", one != none && typed() != one)
        down(android.view.KeyEvent.KEYCODE_DEL, 1)
        assertEquals(one, typed())
        down(android.view.KeyEvent.KEYCODE_2, 3)
        down(android.view.KeyEvent.KEYCODE_DEL, 2)
        assertEquals(none, typed())
    }

    /** Once it saves, it's too late to cancel: the pad must not close as if nothing changed. */
    @Test fun aPinBeingSavedIsNotCanceled() {
        val o = menu()
        o.previewSection(CoreSettings.SECURITY); Mockup.idle()
        row(o).performClick()
        tap(o, "2580"); done(o); tap(o, "2580")
        views(o).first { it.isShown && it.contentDescription == "Done" }.performClick()
        assertTrue(words(o).toString(), "Checking…" in words(o))
        views(o).filterIsInstance<TextView>().first { it.isShown && it.text.toString() == "Cancel" }.performClick()
        o.back()
        assertTrue("still saving: ${words(o)}", "Checking…" in words(o))
        saved(o)
        assertTrue(words(o).toString(), lock.isSet && "Settings PIN" in words(o))
    }

    /** Whoever wakes the panel next isn't the person who typed the PIN. */
    @Test fun theScreenGoingOffLocksAnOpenMenu() {
        val o = menu()
        o.screenOff()
        assertTrue("without a PIN it stays where it was", o.isShowing)
        lock.set("2580")
        o.screenOff()
        assertFalse(o.isShowing)
        assertEquals("gone at once, with nothing fading as the panel wakes", View.GONE, o.visibility)
        o.show(o.reload!!()); Mockup.idle()
        assertTrue(words(o).toString(), "Enter the PIN" in words(o) && o.alpha == 1f)
    }

    /** Something else closed the menu (a notification) while a PIN was being chosen: the next opening is whole. */
    @Test fun closedWhileChoosingTheMenuOpensAsUsual() {
        val o = menu()
        o.previewEdit("Settings PIN")
        tap(o, "25")
        o.hide(); Mockup.idle()
        o.show(o.reload!!()); Mockup.idle()
        assertTrue(words(o).toString(), "Security" in words(o) && "Choose a PIN" !in words(o))
        o.previewEdit("Settings PIN")
        assertTrue("nothing left over", views(o).any { it.isShown && it.contentDescription == "0 digits typed" })
    }

    /** Heard: what went wrong, and once that there's a wait, but not each second of it. */
    @Test fun aReaderHearsAWrongPinAndNotEverySecondOfTheWait() {
        lock.set("2580")
        val o = menu()
        fun line() = views(o).filterIsInstance<TextView>().first { it.isShown && (it.text.startsWith("Wrong PIN") || it.text.startsWith("Too many")) }
        tap(o, "1111"); done(o)
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, line().accessibilityLiveRegion)
        repeat(4) { tap(o, "1111"); done(o) }
        assertTrue(line().text.startsWith("Too many"))
        val first = line().text.toString()
        uptime += 2_000
        org.robolectric.shadows.ShadowLooper.idleMainLooper(1100, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertFalse(first == line().text.toString())
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_NONE, line().accessibilityLiveRegion)
    }

    @Test fun withoutTouchTheRowSaysWhatThePinIsFor() {
        val o = menu(touch = false)
        o.previewSection(CoreSettings.SECURITY); Mockup.idle()
        assertTrue(words(o).toString(), words(o).any { it.startsWith("This panel has no settings menu to lock") })
        assertFalse(words(o).any { it.startsWith("Asked before this panel's settings open") })
    }

    /**
     * Before Android 12 `homeassistant.local` stands for whatever last answered to it, and Manage signs people in there: another
     * one that announces itself doesn't count, though the setting still reads the same.
     */
    @Test @Config(application = KioskApp::class, sdk = [23, 30])
    fun anotherHomeAssistantUnderTheSameNameIsNotTrusted() {
        val prefs = KioskPrefs(app).also { it.urlSetting = "http://homeassistant.local:8123" }
        val lock = (app.glassworks as dev.glassworks.GlassworksRuntime).pinLock(app)
        assertNull(lock.set("2580"))
        prefs.setHaUrl("http://192.0.2.10:8123", "mdns")
        lock.trustHome()
        assertTrue(lock.trustsHome())
        prefs.setHaUrl("http://192.0.2.66:8123", "mdns")
        assertEquals("the setting reads the same", "http://homeassistant.local:8123", prefs.settingBase)
        assertFalse(lock.trustsHome())
        prefs.setHaUrl("http://192.0.2.10:8123", "mdns")
        assertTrue("the owner's is back", lock.trustsHome())
    }

    /** The app's own diagnostics, settings API, backup and Log, with the PIN set through the app's own lock. */
    @Test @Config(application = KioskApp::class)
    fun thePinIsInNothingTheAppWrites() {
        val prefs = KioskPrefs(app).also { it.urlSetting = "http://homeassistant.local:8123/lovelace/0" }
        val tokens = HaTokenClient(object : HttpPoster {
            override fun postForm(url: String, body: String) = 0 to ""
            override fun get(url: String, maxBytes: Int) = 0 to ""
        })
        val runtime = app.glassworks as dev.glassworks.GlassworksRuntime
        assertNull(runtime.pinLock(app).set("86427531", "Alex"))
        runtime.pinLock(app).check("97531864")
        val m = AppManage(app, runtime, SignInServer(0, { null }, tokens, { _, _ -> }), tokens, prefs)
        val logged = ShadowLog.getLogs().map { it.msg }
        assertTrue("who set it is in the Log", logged.any { it == "The settings PIN was set by Alex" })
        val written = listOf(m.diagnostics(), ManageApi.settings(m.status()).toString(), SettingsBackup.of(m.status(), 0).write(), logged.toString())
        for (text in written) for (secret in listOf("86427531", "97531864", app.getSharedPreferences("kiosk", 0).getString(PinLock.PIN, null)!!)) assertFalse(secret in text)
        assertTrue("whether one is set helps support", m.diagnostics().contains("Settings PIN: On"))
        assertFalse(written[1].contains("Settings PIN") || written[2].contains("Settings PIN"))
    }

    // ------------------------------------------------------------------ every screen

    /** Everything on the keypad is on the screen, whole, and no key is under 48 dp. */
    private fun fits(name: String, w: Int, h: Int) {
        lock.set("2580")
        val dp = app.resources.displayMetrics.density
        fun shot(state: String, o: KioskSettingsOverlay) {
            Mockup.layout(o, w, h)
            if (Mockup.dir != null) Mockup.save("pin-$name-$state", o, w, h)
            val pad = o.previewPad()!!
            for (v in views(pad).filter { it.isShown && (it is TextView || it.contentDescription != null) }) {
                val r = android.graphics.Rect(0, 0, v.width, v.height).also { (pad as ViewGroup).offsetDescendantRectToMyCoords(v, it) }
                assertTrue("$name $state: ${(v as? TextView)?.text} at $r in ${w}x$h", r.left >= 0 && r.top >= 0 && r.right <= w && r.bottom <= h)
                if (v is TextView && v.text.isNotEmpty()) Mockup.assertFullText(v)
            }
            val keys = views(pad).filterIsInstance<TextView>().filter { it.isShown && it.text.length == 1 }.toList()
            assertEquals(10, keys.size)
            fun at(v: View) = android.graphics.Rect(0, 0, v.width, v.height).also { (pad as ViewGroup).offsetDescendantRectToMyCoords(v, it) }
            val buttons = views(pad).filter { it.isShown && it.isClickable && it is TextView && it.text.length > 1 }.toList()
            for (b in buttons) for (k in keys) assertFalse("$name $state: “${(b as TextView).text}” ${at(b)} over ${k.text} ${at(k)}", android.graphics.Rect.intersects(at(b), at(k)))
            assertTrue("$name: a key is ${keys[0].width / dp} dp", keys.all { minOf(it.width, it.height) >= 48 * dp })
        }
        val o = menu()
        shot("enter", o)
        tap(o, "123")
        shot("typed", o)
        tap(o, "4"); done(o)
        shot("wrong", o)
        repeat(4) { tap(o, "1111"); done(o) }
        uptime += 3_000
        Mockup.idle()
        shot("wait", o)
        uptime += 40_000; Mockup.idle()
        tap(o, "2580"); done(o)
        o.previewSection(CoreSettings.SECURITY); Mockup.idle()
        Mockup.layout(o, w, h)
        if (Mockup.dir != null) Mockup.save("pin-$name-security", o, w, h)
        o.previewEdit("Settings PIN"); Mockup.idle()
        shot("change", o)
        lock.clear()
        menu().let { it.previewEdit("Settings PIN"); Mockup.idle(); shot("choose", it) }
    }

    @Test fun fitsTheS1() = fits("s1", 1440, 720)
    @Test @Config(qualifiers = "w500dp-h889dp-port-hdpi") fun fitsAPortraitPanel() = fits("portrait", 750, 1334)
    @Test @Config(qualifiers = "w480dp-h480dp-mdpi") fun fitsASquareScreen() = fits("square", 480, 480)
    @Test @Config(qualifiers = "w320dp-h320dp-hdpi") fun fitsADenseSquareScreen() = fits("square-dense", 480, 480)
    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") fun fitsATablet() = fits("tablet", 1280, 800)
    @Test @Config(qualifiers = "w360dp-h640dp-port-xhdpi") fun fitsAPhone() = fits("phone", 720, 1280)

    /** #2664: upright portrait (750x1334) balances the hint line, gives 22 dp before dots from spare room, keeps key size and stays steady on wrong/wait. */
    @Test @Config(qualifiers = "w500dp-h889dp-port-hdpi")
    fun uprightPortraitBalancesHintAndAddsRoomAboveDotsWithoutMovingOrShrinkingKeys() {
        lock.set("2580")
        val dp = app.resources.displayMetrics.density
        val o = menu()
        Mockup.layout(o, 750, 1334)
        val pad = o.previewPad()!!
        fun at(v: View) = android.graphics.Rect(0, 0, v.width, v.height).also { (pad as ViewGroup).offsetDescendantRectToMyCoords(v, it) }
        val line = views(pad).filterIsInstance<TextView>().first { it.isShown && it.text.startsWith("Forgot it?") }
        val dots = views(pad).first { it.isShown && it.javaClass.simpleName == "Dots" }
        val keys = views(pad).filterIsInstance<TextView>().filter { it.isShown && it.text.length == 1 }.toList()
        assertEquals("balanced break on upright", android.text.Layout.BREAK_STRATEGY_BALANCED, line.breakStrategy)
        val layout = line.layout!!
        assertEquals("two balanced lines", 2, layout.lineCount)
        val line2 = line.text.substring(layout.getLineStart(1), layout.getLineEnd(1)).trim()
        assertTrue("line 2 has more than just 'Manage page.': '$line2'", line2.split(' ').size >= 3)
        assertEquals("22 dp gap from spare room", (22f * dp).toInt(), at(dots).top - at(line).bottom)
        assertEquals("key size unchanged (70 dp = 105 px)", (70f * dp).toInt(), keys[0].width)

        val dotsTopBefore = at(dots).top
        val firstKeyTopBefore = at(keys[0]).top
        // Wrong PIN and lockout wait must not move the dots or keys.
        tap(o, "1111"); done(o)
        Mockup.layout(o, 750, 1334)
        assertEquals("dots steady on wrong PIN", dotsTopBefore, at(dots).top)
        assertEquals("keys steady on wrong PIN", firstKeyTopBefore, at(keys[0]).top)
        repeat(4) { tap(o, "1111"); done(o) }
        Mockup.layout(o, 750, 1334)
        assertEquals("dots steady on wait", dotsTopBefore, at(dots).top)
        assertEquals("keys steady on wait", firstKeyTopBefore, at(keys[0]).top)
    }

    /** #2664: upright 480x800 and 480x900 keep the exact same key size as main and take extra gap only from spare room. */
    @Test @Config(qualifiers = "w480dp-h800dp-port-mdpi")
    fun upright480x800KeepsKeySizeAndUsesSpareForDotsGap() = assertUprightKeySizeAndGap(480, 800)

    @Test @Config(qualifiers = "w480dp-h900dp-port-mdpi")
    fun upright480x900KeepsKeySizeAndUsesSpareForDotsGap() = assertUprightKeySizeAndGap(480, 900)

    /** #2664: phone (360x640 dp, small) also gets balanced hint lines and up to 22 dp dots gap from spare room, keeping exact main key size. */
    @Test @Config(qualifiers = "w360dp-h640dp-port-xhdpi")
    fun phoneSmallUprightBalancesHintAndUsesSpareForDotsGap() {
        lock.set("2580")
        val dp = app.resources.displayMetrics.density
        val o = menu()
        Mockup.layout(o, 720, 1280)
        val pad = o.previewPad()!!
        fun at(v: View) = android.graphics.Rect(0, 0, v.width, v.height).also { (pad as ViewGroup).offsetDescendantRectToMyCoords(v, it) }
        val line = views(pad).filterIsInstance<TextView>().first { it.isShown && it.text.startsWith("Forgot it?") }
        val dots = views(pad).first { it.isShown && it.javaClass.simpleName == "Dots" }
        val keys = views(pad).filterIsInstance<TextView>().filter { it.isShown && it.text.length == 1 }.toList()
        assertEquals("phone balanced break", android.text.Layout.BREAK_STRATEGY_BALANCED, line.breakStrategy)
        assertEquals("phone key size unchanged (70 dp = 140 px)", (70f * dp).toInt(), keys[0].width)
        assertEquals("phone uses spare room for 22 dp gap", (22f * dp).toInt(), at(dots).top - at(line).bottom)

        val dotsTopBefore = at(dots).top
        val firstKeyTopBefore = at(keys[0]).top
        tap(o, "1111"); done(o)
        Mockup.layout(o, 720, 1280)
        assertEquals("phone dots steady on wrong PIN", dotsTopBefore, at(dots).top)
        assertEquals("phone keys steady on wrong PIN", firstKeyTopBefore, at(keys[0]).top)
    }

    private fun assertUprightKeySizeAndGap(w: Int, h: Int) {
        lock.set("2580")
        val dp = app.resources.displayMetrics.density
        val o = menu()
        Mockup.layout(o, w, h)
        val pad = o.previewPad()!!
        fun at(v: View) = android.graphics.Rect(0, 0, v.width, v.height).also { (pad as ViewGroup).offsetDescendantRectToMyCoords(v, it) }
        val line = views(pad).filterIsInstance<TextView>().first { it.isShown && it.text.startsWith("Forgot it?") }
        val dots = views(pad).first { it.isShown && it.javaClass.simpleName == "Dots" }
        val keys = views(pad).filterIsInstance<TextView>().filter { it.isShown && it.text.length == 1 }.toList()
        val gap = at(dots).top - at(line).bottom
        assertEquals("${w}x$h key size stays 70 dp", (70f * dp).toInt(), keys[0].width)
        assertTrue("${w}x$h gap $gap in 10..22 dp", gap in (10f * dp).toInt()..(22f * dp).toInt())
        if (h >= 800) assertEquals("${w}x$h has spare room for full 22 dp gap", (22f * dp).toInt(), gap)
    }

    /** #2664: wide (S1 1440x720) keeps default break strategy, 22 dp gap, and exact key size. */
    @Test fun s1WideLayoutUnchanged() {
        lock.set("2580")
        val dp = app.resources.displayMetrics.density
        val o = menu()
        Mockup.layout(o, 1440, 720)
        val pad = o.previewPad()!!
        fun at(v: View) = android.graphics.Rect(0, 0, v.width, v.height).also { (pad as ViewGroup).offsetDescendantRectToMyCoords(v, it) }
        val line = views(pad).filterIsInstance<TextView>().first { it.isShown && it.text.startsWith("Forgot it?") }
        val dots = views(pad).first { it.isShown && it.javaClass.simpleName == "Dots" }
        val keys = views(pad).filterIsInstance<TextView>().filter { it.isShown && it.text.length == 1 }.toList()
        assertEquals("S1 key size unchanged (76 dp = 114 px)", (76f * dp).toInt(), keys[0].width)
        assertEquals("S1 dots gap unchanged (22 dp)", (22f * dp).toInt(), at(dots).top - at(line).bottom)
        assertTrue("S1 keeps default break strategy", line.breakStrategy != android.text.Layout.BREAK_STRATEGY_BALANCED)
    }

    @Test fun theNoTouchPageMockup() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        val o = menu(touch = false)
        o.previewSection(CoreSettings.SECURITY); Mockup.idle()
        Mockup.save("pin-no-touch-security", o)
    }

    /** Captures PinPad at each font scale when -Ps1MockupDir is set (for before/after comparison). */
    private fun capturePinScales(prefix: String, w: Int, h: Int, scales: List<Float>) {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        lock.set("2580")
        try {
            for (scale in scales) {
                RuntimeEnvironment.setFontScale(scale)
                val pct = (scale * 100).toInt()
                val o = menu()
                val name = "$prefix-$pct"
                Mockup.save("pin-scale-$name", o, w, h)
                val pad = o.previewPad()!!
                val dp = o.resources.displayMetrics.density
                val keys = views(pad).filterIsInstance<TextView>().filter { it.isShown && it.text.length == 1 }.toList()
                val k = keys.first()
                val last = keys.last()
                val r0 = android.graphics.Rect(0, 0, k.width, k.height).also { (pad as ViewGroup).offsetDescendantRectToMyCoords(k, it) }
                val rLast = android.graphics.Rect(0, 0, last.width, last.height).also { (pad as ViewGroup).offsetDescendantRectToMyCoords(last, it) }
                println("PINPAD $name (${w}x$h dp=$dp): key=${k.width}x${k.height}px (${"%.1f".format(java.util.Locale.ROOT, k.width / dp)}dp) keysY=${r0.top}..${rLast.bottom} scroll=${pad.canScrollVertically(1)}")
            }
        } finally {
            RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test @Config(qualifiers = "w320dp-h320dp-hdpi")
    fun pinScaleMockupsSquareS1Density() = capturePinScales("square-s1", 480, 480, listOf(1.0f, 1.3f, 1.6f, 2.0f))

    @Test @Config(qualifiers = "w480dp-h480dp-mdpi")
    fun pinScaleMockupsSquare1xDensity() = capturePinScales("square-1x", 480, 480, listOf(1.0f, 1.3f, 1.6f, 2.0f))

    @Test @Config(qualifiers = "w640dp-h360dp-land-xhdpi")
    fun pinScaleMockupsPhoneLandscape() = capturePinScales("phone-land", 1280, 720, listOf(1.0f, 2.0f))

    @Test @Config(qualifiers = "w360dp-h320dp-port-xhdpi")
    fun pinScaleMockupsSplitScreen() = capturePinScales("split", 720, 640, listOf(1.0f, 1.6f, 2.0f))

    @Test @Config(qualifiers = "w360dp-h440dp-port-xhdpi")
    fun pinScaleMockupsSplitPortrait() = capturePinScales("split-port", 720, 880, listOf(1.0f, 2.0f))

    @Test @Config(qualifiers = "w360dp-h640dp-port-xhdpi")
    fun pinScaleMockupsPhonePortrait() = capturePinScales("phone-port", 720, 1280, listOf(1.0f, 2.0f))

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun pinScaleMockupsS1Baseline() = capturePinScales("s1", 1440, 720, listOf(1.0f))

    /** Even at 200% font in portrait, landscape, or split screen, keys stay >= 48 dp with no overlap and scroll if needed. */
    private fun assertNeverLocksOut(name: String, w: Int, h: Int, scale: Float = 2.0f) {
        lock.set("2580")
        try {
            RuntimeEnvironment.setFontScale(scale)
            val dp = app.resources.displayMetrics.density
            val o = menu()
            Mockup.layout(o, w, h)
            val pad = o.previewPad()!! as ViewGroup
            fun at(v: View) = android.graphics.Rect(0, 0, v.width, v.height).also { pad.offsetDescendantRectToMyCoords(v, it) }
            val keys = views(pad).filterIsInstance<TextView>().filter { it.isShown && it.text.length == 1 }.toList()
            assertEquals("$name: 10 digits", 10, keys.size)
            for (k in keys) {
                assertTrue("$name: key ${k.width}x${k.height} < 48dp", k.width >= 48 * dp - 1 && k.height >= 48 * dp - 1)
                assertTrue("$name: digit textSize ${k.textSize} > key height ${k.height}", k.textSize <= k.height)
            }
            val textControls = views(pad).filterIsInstance<TextView>().filter { it.isShown && it.text.length > 1 }.toList()
            for (t in textControls) for (k in keys) {
                assertFalse("$name: '${t.text}' ${at(t)} overlaps key '${k.text}' ${at(k)}", android.graphics.Rect.intersects(at(t), at(k)))
            }
            val maxBottom = (keys + textControls).maxOf { at(it).bottom }
            if (maxBottom > h) {
                assertTrue("$name: overflow ($maxBottom > $h) must scroll", pad.canScrollVertically(1))
            }
        } finally {
            RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test @Config(qualifiers = "w360dp-h320dp-port-xhdpi")
    fun splitScreenAt200PercentNeverLocksOut() = assertNeverLocksOut("split-200", 720, 640)

    @Test @Config(qualifiers = "w360dp-h440dp-port-xhdpi")
    fun uprightSplitScreenAt200PercentNeverLocksOut() = assertNeverLocksOut("split-port-200", 720, 880)

    @Test @Config(qualifiers = "w640dp-h240dp-land-xhdpi")
    fun lowPhoneLandscapeAt200PercentNeverLocksOut() = assertNeverLocksOut("phone-land-200", 1280, 480)

    @Test @Config(qualifiers = "w360dp-h500dp-port-xhdpi")
    fun shortPhonePortraitAt200PercentNeverLocksOut() = assertNeverLocksOut("phone-port-200", 720, 1000)
}
