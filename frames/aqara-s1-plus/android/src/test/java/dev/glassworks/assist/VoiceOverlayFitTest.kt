/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.VoiceOverlay
import dev.glassworks.i18n.Catalog
import dev.glassworks.i18n.Language
import dev.glassworks.testing.EndsScreens
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import dev.glassworks.ui.OverlayStage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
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
import java.time.Duration

/**
 * The Assist overlay's reply stays on the screen on every frame: 480×480 square, the S1 (1440×720), a Pixel Tablet
 * (2560×1600), and the lululemon Mirror standing portrait (1080×1920), including German.
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*VoiceOverlayFitTest*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VoiceOverlayFitTest {
    @get:Rule val screens = EndsScreens()
    @get:Rule val light = LightInPlace()

    @Before fun setUp() {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        Mockup.interFromSources()
    }

    @After fun tearDown() {
        Language.reset()
    }

    private val LONG_ANSWER = "Die Lichter im Wohnzimmer sind aus und die Haustür ist abgeschlossen. Der Thermostat steht auf 21 Grad, die Waschmaschine ist in " +
        "25 Minuten fertig und morgen wird es sonnig bei 18 Grad."

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private class Stage(val root: FrameLayout, val voice: VoiceOverlay, val w: Int, val h: Int)

    private fun stage(): Stage {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val m = a.resources.displayMetrics
        val root = FrameLayout(a).apply { setBackgroundColor(Color.rgb(16, 18, 22)) }
        val voice = VoiceOverlay(a).apply { onCancel = {} }
        root.addView(voice, FrameLayout.LayoutParams(-1, -1))
        a.setContentView(root, ViewGroup.LayoutParams(-1, -1))
        return Stage(root, voice, m.widthPixels, m.heightPixels)
    }

    private fun Stage.reply(heard: String, reply: String) {
        voice.update(VoiceUi("speaking", heard = heard, reply = reply, seq = 1), enabled = true)
        repeat(3) { Mockup.layout(root, w, h); idle(300) }
    }

    /** The reply's lines, as drawn, lie inside the screen, below the echo transcript and above the close hint. */
    private fun Stage.assertFits(heard: String, reply: String, closeHint: String = "Tap anywhere to close") {
        reply(heard, reply)
        val main = Mockup.label(root, reply)
        val echo = Mockup.label(root, heard)
        val hint = Mockup.label(root, closeHint)
        val layout = main.layout
        val shown = minOf(layout.lineCount, main.maxLines)
        val where = "${w}x$h px, \"$reply\""
        val mainPos = IntArray(2).also { main.getLocationInWindow(it) }
        val echoPos = IntArray(2).also { echo.getLocationInWindow(it) }
        val hintPos = IntArray(2).also { hint.getLocationInWindow(it) }
        for (i in 0 until shown) {
            val left = mainPos[0] + layout.getLineLeft(i)
            val right = mainPos[0] + layout.getLineRight(i)
            assertTrue("$where: line $i spans $left..$right", left >= 0f && right <= w)
        }
        val textBottom = mainPos[1] + layout.getLineBottom(shown - 1)
        assertTrue("$where: echo ends at ${echoPos[1] + echo.height}, reply starts at ${mainPos[1]}", echoPos[1] + echo.height <= mainPos[1])
        assertTrue("$where: reply ends at $textBottom, hint starts at ${hintPos[1]}", textBottom <= hintPos[1])
        assertTrue("$where: hint stays on screen (${hintPos[1] + hint.height} <= $h)", hintPos[1] + hint.height <= h)
    }

    private fun assertAllFit() {
        val s = stage()
        for ((heard, reply) in REPLIES) s.assertFits(heard, reply)
    }

    @Test @Config(qualifiers = "w480dp-h480dp-mdpi")
    fun square480() = assertAllFit()

    @Test @Config(qualifiers = "w480dp-h480dp-mdpi")
    fun square480German() {
        Language.setProfile("de")
        val s = stage()
        s.assertFits(
            "Ist die Haustür abgeschlossen?",
            "Die Lichter im Wohnzimmer sind aus und die Haustür ist abgeschlossen. Morgen wird es sonnig bei 18 Grad.",
            closeHint = "Zum Schließen auf den Bildschirm tippen",
        )
    }

    @Test @Config(qualifiers = Mockup.PORTRAIT)
    fun nsPanel() = assertAllFit()

    @Test fun s1() = assertAllFit()

    @Test @Config(qualifiers = "w1280dp-h800dp-land-xhdpi")
    fun pixelTablet() = assertAllFit()

    @Test @Config(qualifiers = "w540dp-h960dp-port-xhdpi")
    fun mirror() = assertAllFit()

    /** A long answer on a small or short screen, with large text: whole lines only, "…" where it stops, and the hint under it. */
    @Test @Config(qualifiers = "w480dp-h480dp-mdpi")
    fun aLongAnswerEndsOnAWholeLineAndKeepsItsHint() {
        val wrong = ArrayList<String>()
        for (scale in listOf(1f, 1.3f, 1.5f)) {
            RuntimeEnvironment.setFontScale(scale)
            for (language in listOf("en", "de", "es", "fr", "it", "nl", "pl", "pt-BR", "sv")) {
                Language.setProfile(language)
                val closeHint = Catalog("assist")("assist.tapClose")
                for ((w, h) in listOf(640 to 320, 780 to 360, 360 to 640, 360 to 780, 480 to 480)) {
                    val s = stage().let { Stage(it.root, it.voice, w, h) }
                    s.reply(LONG_QUESTION, LONG_ANSWER)
                    Mockup.layout(s.root, w, h) // the activity laid it out at its own size since
                    val what = "$language at ${w}x$h, text $scale"
                    val echo = Mockup.label(s.root, LONG_QUESTION)
                    val main = Mockup.label(s.root, LONG_ANSWER)
                    val hint = Mockup.label(s.root, closeHint)
                    fun top(v: View) = IntArray(2).also { v.getLocationInWindow(it) }[1] - IntArray(2).also { s.root.getLocationInWindow(it) }[1]
                    val lines = main.layout
                    val shown = minOf(lines.lineCount, main.maxLines)
                    if (top(echo) < 0) wrong += "$what: the question starts at ${top(echo)}"
                    if (main.height < lines.getLineTop(shown)) wrong += "$what: ${main.height} px for $shown lines, ${lines.getLineTop(shown)} px"
                    if (lines.getLineEnd(shown - 1) < LONG_ANSWER.length && lines.getEllipsisCount(shown - 1) == 0) wrong += "$what: stops without an ellipsis"
                    val cut = lines.getEllipsisCount(shown - 1)
                    if (cut > 0) {
                        val from = lines.getLineStart(shown - 1)
                        val seen = LONG_ANSWER.substring(from, from + lines.getEllipsisStart(shown - 1)) + "…"
                        val right = lines.getLineLeft(shown - 1) + main.paint.measureText(seen)
                        if (right > main.width + 1) wrong += "$what: the … ends at $right of ${main.width}"
                    }
                    if (top(echo) + echo.height > top(main)) wrong += "$what: the answer starts over the question"
                    if (top(main) + main.height > top(hint)) wrong += "$what: the hint starts over the answer"
                    if (hint.height < hint.layout.height) wrong += "$what: the hint has ${hint.height} px of ${hint.layout.height}"
                    if (top(hint) + hint.height > h) wrong += "$what: the hint ends at ${top(hint) + hint.height}"
                }
            }
        }
        RuntimeEnvironment.setFontScale(1f)
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    /** Measuring again with nothing changed asks for no further layout: that would never end. */
    @Test @Config(qualifiers = "w640dp-h320dp-land-mdpi")
    fun aShortScreenSettles() {
        val s = stage()
        s.reply(LONG_QUESTION, LONG_ANSWER)
        Mockup.layout(s.root, s.w, s.h)
        assertFalse(s.voice.isLayoutRequested)
        Mockup.layout(s.root, s.w, s.h)
        assertFalse(s.voice.isLayoutRequested)
    }

    private fun shoot(name: String) {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        for ((i, r) in REPLIES.withIndex()) {
            val s = stage()
            s.reply(r.first, r.second)
            idle(600)
            Mockup.save("assist-$name-${listOf("short", "photo", "long")[i]}", s.root, s.w, s.h)
        }
    }

    @Test fun s1Mockups() = shoot("s1")

    @Test @Config(qualifiers = "w1280dp-h800dp-land-xhdpi")
    fun pixelTabletMockups() = shoot("tablet")

    @Test @Config(qualifiers = "w540dp-h960dp-port-xhdpi")
    fun mirrorMockups() = shoot("mirror")

    private companion object {
        const val LONG_QUESTION = "What's going on at home today?"
        const val LONG_ANSWER = "The living room lights are off and the front door is locked. The thermostat is set to 21 degrees, " +
            "and the washing machine finishes in 25 minutes. The garage door has been open since noon, the vacuum is back on its " +
            "dock, and the plants in the hallway need water. Tomorrow looks sunny, with a high of 18 degrees and a light wind from " +
            "the west in the afternoon, so it could be a good day to dry the laundry outside."
        val REPLIES = listOf(
            "Is the front door locked?" to "Yes.",
            "How's it going?" to "I'm doing well, thanks. How can I help you today?",
            "What's going on at home?" to "The living room lights are off and the front door is locked. " +
                "The thermostat is set to 21 degrees, and the washing machine finishes in 25 minutes. " +
                "Tomorrow looks sunny, with a high of 18 degrees.",
        )
    }

    private fun Stage.veil() = generateSequence(listOf<android.view.View>(voice)) { l -> l.flatMap { v -> (v as? ViewGroup)?.let { g -> (0 until g.childCount).map(g::getChildAt) }.orEmpty() }.ifEmpty { null } }
        .flatten().filterIsInstance<OverlayStage>().single().veilKind

    @Test fun aShortAnswerLeavesTheDashboardInView() {
        val s = stage()
        s.reply("What's going on at home?", LONG_ANSWER)
        s.reply("Is the door locked?", "Yes.")
        assertEquals(OverlayStage.Veil.ASSIST, s.veil())
    }

    /** At 200 % in the languages with the longest words: the whole hint, and no answer cut short while there's room for it. */
    private fun atLargestText(whole: Boolean) {
        for ((language, hint) in listOf("de" to "Zum Schließen auf den Bildschirm tippen", "pt-BR" to "Toque em qualquer lugar para fechar")) {
            Language.setProfile(language)
            val s = stage()
            s.assertFits("Was ist gerade im Haus los und sind alle Fenster geschlossen?", LONG_ANSWER, hint)
            val label = Mockup.label(s.root, hint)
            assertEquals("$language: the hint is whole", 0, (0 until label.layout.lineCount).sumOf { label.layout.getEllipsisCount(it) })
            assertEquals("$language: and not cut", label.layout.height, label.height)
            val top = IntArray(2).also { Mockup.label(s.root, "Was ist gerade im Haus los und sind alle Fenster geschlossen?").getLocationInWindow(it) }[1]
            assertEquals("$language: words at $top of ${s.h} px have the ground behind them", top < s.h * VoiceOverlay.VEIL_CLEAR, s.veil() == OverlayStage.Veil.FULL)
            val answer = Mockup.label(s.root, LONG_ANSWER)
            if (whole) assertEquals("$language: so is the answer", 0, (0 until answer.layout.lineCount).sumOf { answer.layout.getEllipsisCount(it) })
        }
    }

    @Test @Config(qualifiers = "w480dp-h480dp-mdpi", fontScale = 2f) fun largestTextOnASquarePanel() = atLargestText(whole = false)
    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi", fontScale = 2f) fun largestTextOnTheS1() = atLargestText(whole = false)
    @Test @Config(qualifiers = "w360dp-h800dp-port-xhdpi", fontScale = 2f) fun largestTextOnAPhone() = atLargestText(whole = true)
    @Test @Config(qualifiers = "w800dp-h1280dp-port-mdpi", fontScale = 2f) fun largestTextOnATablet() = atLargestText(whole = true)
}
