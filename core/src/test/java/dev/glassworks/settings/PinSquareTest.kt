/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import dev.glassworks.i18n.Language
import dev.glassworks.i18n.Languages
import dev.glassworks.pane.SettingsItem
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Inter
import dev.glassworks.ui.Uplight
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** The PIN page on a square screen, where there's little room (the maintainer on #4633: "very crammed"): what stands there in every state, whole and with air around it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PinSquareTest {
    private val bakeOn = Uplight.bakeOn

    @Before fun inter() {
        Uplight.bakeOn = { it.run() }
        val font = RepoFiles.inModule("src/main/res/font/inter.ttf")
        Inter.load = { font.readBytes() }
    }

    @After fun reset() { Language.reset(); Uplight.bakeOn = bakeOn }

    private val app = RuntimeEnvironment.getApplication()
    private var uptime = 1_000_000L
    private fun lock() = PinLock(app.getSharedPreferences("pin-square", 0), elapsed = { uptime }).apply { set("2580") }
    private val dp get() = app.resources.displayMetrics.density

    /** On a window, as its answers come through it. */
    private fun pad() = Robolectric.buildActivity(Activity::class.java).setup().get().let { a -> PinPad(a).also(a::setContentView) }

    private fun PinPad.kids() = List(childCount) { getChildAt(it) }.filter { it !== light && it.visibility == View.VISIBLE }
    private fun PinPad.texts() = kids().filterIsInstance<TextView>().filter { it.text.isNotBlank() }
    private fun PinPad.says(words: String) = texts().any { it.text.toString() == words }
    private fun PinPad.name() = texts().filter { it.text.length > 1 && !it.isClickable }.maxBy { it.textSize }
    private fun PinPad.line() = texts().filter { it.text.length > 1 && !it.isClickable }.firstOrNull { it !== name() }
    private fun PinPad.dots() = kids().firstOrNull { it !is TextView }
    private fun PinPad.round() = kids().filterIsInstance<TextView>().filter { it.isClickable && it.accessibilityClassName == android.widget.Button::class.java.name && it.text.length <= 1 }
    /** The way back comes first, then the twelve keys. */
    private fun PinPad.keys() = round().drop(1)
    private fun PinPad.type(digits: String) = digits.forEach { key(KeyEvent.KEYCODE_0 + (it - '0')) }

    private fun PinPad.settle(px: Int) {
        val until = System.currentTimeMillis() + 10_000
        do {
            ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS)
            Thread.sleep(3)
        } while (busy && System.currentTimeMillis() < until)
        val exactly = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
        measure(exactly, exactly)
        layout(0, 0, px, px)
    }

    private fun wrong(pad: PinPad, px: Int) { pad.type("1111"); pad.key(KeyEvent.KEYCODE_ENTER); pad.settle(px) }

    private fun box(v: View) = Rect(v.left, v.top, v.right, v.bottom)

    /** Everything's on the glass and whole, nothing covers anything, and there's air under the name and over the keys. */
    private fun check(pad: PinPad, px: Int, state: String) {
        val kids = pad.kids().filter { it !is TextView || it.text.isNotBlank() || it.isClickable }
        for (v in kids) {
            assertTrue("$state: ${words(v)} ${box(v)} in $px", v.left >= 0 && v.top >= 0 && v.right <= px && v.bottom <= px)
            if (v is TextView && v.text.isNotBlank()) {
                val lines = checkNotNull(v.layout)
                val room = v.height - v.compoundPaddingTop - v.compoundPaddingBottom
                assertTrue("$state: “${v.text}” is ${lines.height} high in $room", lines.height <= room)
                // Without the space a line ends with.
                val wide = (0 until lines.lineCount).maxOf { lines.getLineMax(it) }
                assertTrue("$state: “${v.text}” is $wide wide in ${v.width}", wide <= v.width && (0 until lines.lineCount).all { lines.getEllipsisCount(it) == 0 })
                for (word in v.text.split(' ', '\u200B')) assertTrue("$state: “$word” isn't broken", v.paint.measureText(word) <= v.width)
            }
        }
        for ((i, a) in kids.withIndex()) for (b in kids.drop(i + 1)) assertFalse("$state: ${words(a)} ${box(a)} over ${words(b)} ${box(b)}", Rect.intersects(box(a), box(b)))
        val under = pad.line() ?: pad.dots()!!
        assertTrue("$state: ${(under.top - pad.name().bottom) / dp} dp under the name", under.top - pad.name().bottom >= 12 * dp - 1)
        // The buttons in the name's row keep 20 dp from its words, not only from its view.
        val name = pad.name()
        val words = checkNotNull(name.layout).let { l -> (0 until l.lineCount).minOf { l.getLineLeft(it) } + name.left..(0 until l.lineCount).maxOf { l.getLineRight(it) } + name.left }
        for (b in kids) if (b.isClickable && b.top < name.bottom && b.bottom > name.top && b !in pad.keys()) {
            val air = maxOf(words.start - b.right, b.left - words.endInclusive) / dp
            assertTrue("$state: $air dp between “${name.text}” and ${words(b)}", air >= 20 - 1 / dp)
        }
        val first = pad.keys().minOf { it.top }
        // Beside the keys, on the smallest, nothing stands over them.
        for (v in listOfNotNull(pad.line(), pad.dots())) if (v.right > pad.keys().minOf { it.left }) assertTrue("$state: ${(first - v.bottom) / dp} dp over the keys", first - v.bottom >= 12 * dp - 1)
        assertEquals("$state: the keys", 12, pad.keys().size)
        for (k in pad.round()) assertTrue("$state: a key or the way back is ${k.width / dp} dp", k.width >= 48 * dp - 1)
    }

    private fun words(v: View) = (v as? TextView)?.text?.ifBlank { null } ?: v.contentDescription ?: v.javaClass.simpleName

    private fun states(px: Int) {
        for (tag in listOf("en", "de")) {
            Language.setProfile(tag)
            for ((address, home) in listOf(null to true, "homeassistant.local:8099" to true, null to false)) {
                val lock = lock()
                val pad = pad()
                pad.ask(lock, address, home, opened = {}, canceled = {})
                pad.settle(px)
                check(pad, px, "$tag, asked")
                assertEquals(settingsText("settings.pin.enter"), pad.name().text.toString())
                assertEquals("only the name and the dots", null, pad.line())
                val at = box(pad.name()) to box(pad.dots()!!)
                pad.type("123")
                pad.settle(px)
                check(pad, px, "$tag, typed")
                pad.key(KeyEvent.KEYCODE_DEL); pad.key(KeyEvent.KEYCODE_DEL); pad.key(KeyEvent.KEYCODE_DEL)
                wrong(pad, px)
                check(pad, px, "$tag, wrong")
                assertEquals(settingsText("settings.pin.wrong", "count" to 4), pad.line()!!.text.toString())
                assertEquals("nothing moves for it", at, box(pad.name()) to box(pad.dots()!!))
                repeat(4) { wrong(pad, px) }
                check(pad, px, "$tag, waiting, $address, $home")
                assertTrue(pad.name().text.toString(), pad.name().text.contains("0:"))
                assertTrue("how to get back in", pad.line()!!.text.length > 40)
                assertEquals("no dots while nothing can be typed", null, pad.dots())
                lock.clear()
            }
            for (set in listOf(false, true)) {
                val pad = pad()
                var refuse: String? = settingsText("settings.pin.noWayBack")
                pad.choose(SettingsItem.SignIn("PIN", { set }, { "" }, digits = PinLock.LENGTH) { _, done -> done(refuse) }) {}
                pad.settle(px)
                check(pad, px, "$tag, choosing, $set")
                assertTrue("how many digits", pad.says(settingsText("settings.pin.chooseHint")))
                if (px / dp == 480f && app.resources.configuration.fontScale == 1f) assertEquals("the name over the dots", pad.dots()!!.let { it.left + it.right }, pad.name().let { it.left + it.right })
                pad.type("1234"); pad.key(KeyEvent.KEYCODE_ENTER); pad.settle(px)
                check(pad, px, "$tag, again, $set")
                pad.type("1235"); pad.key(KeyEvent.KEYCODE_ENTER); pad.settle(px)
                assertTrue(pad.says(settingsText("settings.pin.mismatch")))
                check(pad, px, "$tag, not the same, $set")
                repeat(2) { pad.type("1234"); pad.key(KeyEvent.KEYCODE_ENTER); pad.settle(px) }
                assertTrue("why it wasn't saved", pad.says(refuse!!))
                check(pad, px, "$tag, refused, $set")
            }
        }
    }

    @Test @Config(qualifiers = "w480dp-h480dp-mdpi") fun aSquareScreen() = states(480)
    @Test @Config(qualifiers = "w320dp-h320dp-hdpi") fun theSmallestSquare() = states(480)
    /** Large text in Android's settings. */
    @Test @Config(qualifiers = "w480dp-h480dp-mdpi") fun aSquareScreenWithLongerWords() { RuntimeEnvironment.setFontScale(1.3f); states(480) }
    @Test @Config(qualifiers = "w320dp-h320dp-hdpi") fun theSmallestSquareWithLongerWords() { RuntimeEnvironment.setFontScale(1.3f); states(480) }
    @Test @Config(qualifiers = "w560dp-h560dp-hdpi") fun aLargerSquare() = states(840)

    /** The change prompt shares its row with both Back and Turn off, even after the first entry. */
    @Test @Config(qualifiers = "w480dp-h480dp-mdpi")
    fun translatedPinPromptsFitBesideTurnOff() = translatedPrompts()

    /** The same 480 pixels at hdpi put Turn off next to the keypad instead. */
    @Test @Config(qualifiers = "w320dp-h320dp-hdpi")
    fun translatedTurnOffFitsBesideTheKeys() = translatedPrompts()

    private fun translatedPrompts() {
        Language.setProfile("en")
        val english = settingsText("settings.pin.change")
        for (tag in Languages.tags.filterNot { it == "en" }) {
            Language.setProfile(tag)
            val pad = pad()
            pad.choose(SettingsItem.SignIn("PIN", { true }, { "" }, digits = PinLock.LENGTH) { _, done -> done(null) }) {}
            pad.settle(480)
            assertFalse("$tag fell back to English", pad.says(english))
            assertTrue(tag, pad.says(settingsText("settings.pin.change")))
            check(pad, 480, "$tag, change")
            pad.type("1234")
            pad.key(KeyEvent.KEYCODE_ENTER)
            pad.settle(480)
            assertTrue(tag, pad.says(settingsText("settings.pin.again")))
            check(pad, 480, "$tag, repeat")
        }
    }

    /** The wait is said once as it starts, not every second; the way back says where it goes. */
    @Test @Config(qualifiers = "w480dp-h480dp-mdpi") fun aReaderHearsTheWaitOnceAndTheArrowSaysWhereItGoes() {
        val pad = pad()
        pad.ask(lock(), null, home = true, opened = {}, canceled = {})
        pad.settle(480)
        assertTrue(pad.kids().any { it.isClickable && it.contentDescription == settingsText("settings.nav.dashboardLabel") })
        repeat(5) { wrong(pad, 480) }
        val said = pad.name().text.toString()
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, pad.name().accessibilityLiveRegion)
        uptime += 2_000
        ShadowLooper.idleMainLooper(1100, TimeUnit.MILLISECONDS)
        assertFalse(said == pad.name().text.toString())
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_NONE, pad.name().accessibilityLiveRegion)
        pad.choose(SettingsItem.SignIn("PIN", { false }, { "" }, digits = PinLock.LENGTH) { _, done -> done(null) }) {}
        pad.settle(480)
        assertTrue(pad.kids().any { it.isClickable && it.contentDescription == settingsText("settings.edit.cancel") })
    }

    /** At 160% and 200% font on 480x480 (1.0x, where it holds without scrolling, and S1 hdpi), keys never drop below 48 dp, digits fit inside keys, and scrolling reaches any overflow. */
    private fun checkExtremeFont(px: Int) {
        try {
            for (scale in listOf(1.6f, 2.0f)) {
                RuntimeEnvironment.setFontScale(scale)
                for (choosing in listOf(false, true)) {
                    val pad = pad()
                    if (choosing) pad.choose(SettingsItem.SignIn("PIN", { true }, { "" }, digits = PinLock.LENGTH) { _, done -> done(null) }) {}
                    else pad.ask(lock(), "homeassistant.local:8099", home = true, opened = {}, canceled = {})
                    pad.settle(px)
                    val keys = pad.keys()
                    assertEquals("scale=$scale choosing=$choosing: 12 keys", 12, keys.size)
                    for (k in keys) {
                        assertTrue("scale=$scale choosing=$choosing: key ${k.width}x${k.height} < 48dp", k.width >= 48 * dp - 1 && k.height >= 48 * dp - 1)
                        if (k.text.length == 1) assertTrue("scale=$scale: digit textSize ${k.textSize} > key height ${k.height}", k.textSize <= k.height)
                    }
                    val kids = pad.kids().filter { it !is TextView || it.text.isNotBlank() || it.isClickable }
                    for ((i, a) in kids.withIndex()) for (b in kids.drop(i + 1)) {
                        assertFalse("scale=$scale choosing=$choosing: ${words(a)} ${box(a)} over ${words(b)} ${box(b)}", Rect.intersects(box(a), box(b)))
                    }
                    val bottom = kids.maxOf { it.bottom }
                    if (bottom > px) {
                        assertTrue("scale=$scale choosing=$choosing: overflow ($bottom > $px) must scroll", pad.canScrollVertically(1))
                        pad.scrollTo(0, pad.scrollRange)
                        assertTrue("scale=$scale choosing=$choosing: scrolled bottom fits", bottom - pad.scrollY <= px)
                    }
                }
            }
        } finally {
            RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test @Config(qualifiers = "w480dp-h480dp-mdpi") fun square1xAtExtremeFontNeverLocksOut() = checkExtremeFont(480)
    @Test @Config(qualifiers = "w320dp-h320dp-hdpi") fun squareS1AtExtremeFontNeverLocksOut() = checkExtremeFont(480)
}
