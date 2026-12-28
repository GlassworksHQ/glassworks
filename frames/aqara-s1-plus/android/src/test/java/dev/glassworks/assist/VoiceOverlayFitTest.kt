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
import dev.glassworks.i18n.Language
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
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
    @get:Rule val light = LightInPlace()

    @Before fun setUp() {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        Mockup.interFromSources()
    }

    @After fun tearDown() {
        Language.reset()
    }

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
        val REPLIES = listOf(
            "Is the front door locked?" to "Yes.",
            "How's it going?" to "I'm doing well, thanks. How can I help you today?",
            "What's going on at home?" to "The living room lights are off and the front door is locked. " +
                "The thermostat is set to 21 degrees, and the washing machine finishes in 25 minutes. " +
                "Tomorrow looks sunny, with a high of 18 degrees.",
        )
    }
}
