/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Application
import android.content.Context
import android.widget.TextView
import dev.glassworks.frame.Frame
import dev.glassworks.i18n.Catalog
import dev.glassworks.i18n.Language
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.ui.ChoiceTile
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import dev.glassworks.ui.SetupLight
import org.junit.After
import org.junit.Assert.assertEquals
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
 * Small screens that cut setup's words: a phone on its side, the smallest phones with larger text, and a square panel in
 * German. With -Ps1MockupDir=<dir> each is written there too.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetupCutsTest {
    @get:Rule val lightInPlace = LightInPlace()
    private val T = Catalog("onboarding")

    /** What's wrong, all of it: each picture is drawn whatever the one before it had. */
    private val wrong = ArrayList<String>()
    private fun check(yes: Boolean, says: String) { if (!yes) wrong += says }
    private fun allRight() = assertEquals("", wrong.joinToString("\n"))

    @Before fun ready() = Mockup.interFromSources()
    @After fun reset() { RuntimeEnvironment.setFontScale(1f); SetupLight.now = SetupLight.BRAND; Language.setProfile(null) }

    /** The scene called [only], in [language] with text [letters] times as large. */
    private fun scene(w: Int, h: Int, only: String, language: String, letters: Float, frame: (Context) -> Frame, play: SetupScenes.() -> Unit, look: (SetupOverlay) -> Unit) {
        Language.setProfile(language)
        RuntimeEnvironment.setFontScale(letters)
        var seen = 0
        SetupScenes(w, h, frame) { name, s ->
            if (name != only) return@SetupScenes
            seen++
            if (Mockup.dir != null) Mockup.save("cuts-$name-${w}x$h-$language-$letters", s, w, h)
            look(s)
        }.play()
        assertEquals(only, 1, seen)
    }

    @Test @Config(qualifiers = "w640dp-h360dp-land-xhdpi") fun aPhoneOnItsSideShowsWhatAddItWaitsFor() {
        for ((language, letters) in listOf("en" to 1f, "de" to 1f, "fr" to 1f, "en" to 1.3f, "de" to 1.3f)) scene(1280, 720, "steps", language, letters, { TestFrames.phone(it) }, { approval() }) { s ->
            val waits = SetupEyes.shown(s).single { it.text.toString() == T("onboarding.ha.waiting") }
            check(SetupEyes.whole(s, waits), "$language at $letters: '${waits.text}' is cut (${SetupEyes.seen(s, waits)} of ${SetupEyes.box(s, waits)})")
            check(!SetupEyes.scroll(s).canScrollVertically(1), "$language at $letters: it scrolls")
        }
        allRight()
    }

    @Test @Config(qualifiers = "w360dp-h640dp-port-xhdpi") fun theSmallestPhoneShowsWhyThereIsNoHome() {
        for (language in listOf("en", "de")) scene(720, 1280, "03c-find-nothing", language, 1.3f, { TestFrames.phone(it) }, { find() }) { s ->
            check(!SetupEyes.scroll(s).canScrollVertically(1), "$language: it scrolls: ${SetupEyes.texts(s)}")
        }
        allRight()
    }

    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi") fun noPanesNameBreaksInAWordOnASquare() {
        for ((language, letters) in listOf("de" to 1.3f, "de" to 1f, "nl" to 1.3f, "en" to 1.3f)) scene(480, 480, "08-panes", language, letters, { TestFrames.tablet(it) }, { all() }) { s ->
            val names = SetupEyes.views(s).filterIsInstance<ChoiceTile>().filter { it.isShown }.map { it.name }.toList()
            assertTrue(names.size > 3)
            for (t in names) check(!breaks(t), "$language at $letters: a word broke in '${t.text}'")
        }
        allRight()
    }

    private fun breaks(t: TextView) = (1 until t.lineCount).any { t.layout.getLineStart(it).let { at -> t.text[at - 1].isLetterOrDigit() && t.text[at].isLetterOrDigit() } }

    /** The second line began with the dot: "· homeassistant.local". */
    @Test @Config(qualifiers = "w360dp-h760dp-port-480dpi") fun connectingNeverBeginsALineWithTheDot() {
        for ((language, letters) in listOf("en" to 1f, "de" to 1f, "de" to 1.3f)) {
            Language.setProfile(language)
            RuntimeEnvironment.setFontScale(letters)
            for (host in listOf("homeassistant.local", "home-assistant-upstairs.example.com")) {
                val o = LoadingOverlay(Mockup.activity())
                o.show(LoadingOverlay.State.Connecting(LoadingOverlay.CONNECTING, host))
                o.previewBoot(LoadingOverlay.BOOT_END_MS)
                Mockup.layout(o, 1080, 2280)
                if (Mockup.dir != null) Mockup.save("cuts-connecting-$language-$letters-${host.length}", o, 1080, 2280)
                val line = Mockup.label(o, o.lineText)
                val lines = (0 until line.layout.lineCount).map { line.text.substring(line.layout.getLineStart(it), line.layout.getLineEnd(it)).trim() }
                check(lines.none { it.startsWith("\u00b7") || it.endsWith("\u00b7") }, "$language: $lines")
                check(lines.joinToString(" ").let { LoadingOverlay.CONNECTING in it && host in it.replace(" ", "") }, "$language: $lines says both")
            }
        }
        allRight()
    }
}
