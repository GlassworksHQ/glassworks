/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.VoiceOverlay
import dev.glassworks.i18n.Language
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Inter
import dev.glassworks.ui.LampLight
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import dev.glassworks.voice.VoiceEvent
import java.io.File
import java.util.Locale
import org.junit.After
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
 * Assist on the shared full-screen stage across dark, light, colorful, and gray themes at 1440×720 (S1), 480×480
 * (square, including German), and 1080×1920 (upright, no touch). Illustrative texts only. Skipped unless asked:
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*VoiceThemeMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VoiceThemeMockups {
    @get:Rule val light = LightInPlace()

    @Before fun setUp() {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        Mockup.interFromSources()
    }

    @After fun tearDown() {
        Language.reset()
        VoiceLevels.mic = 0f
        VoiceLevels.ttsPlaying = false
    }

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun shootState(
        name: String,
        pick: Themes.Pick,
        state: String,
        touch: Boolean = true,
        heard: String = "Turn off the kitchen lights",
        reply: String = "Turned off 3 lights in the kitchen.",
    ) {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val m = a.resources.displayMetrics
        val root = FrameLayout(a)
        root.addView(Dashboard(a, pick.palette.darkGround), FrameLayout.LayoutParams(-1, -1))
        val voice = VoiceOverlay(a).apply {
            onCancel = {}
            theme = { pick }
            this.touch = { touch }
        }
        root.addView(voice, FrameLayout.LayoutParams(-1, -1))
        a.setContentView(root, ViewGroup.LayoutParams(-1, -1))
        when (state) {
            "listen" -> {
                VoiceLevels.mic = 0.35f
                voice.update(VoiceUi("listening", seq = 1), enabled = true)
            }
            "heard" -> {
                VoiceLevels.mic = 0.42f
                voice.update(VoiceUi("listening", heard = heard, seq = 1), enabled = true)
            }
            "think" -> {
                voice.update(VoiceUi("listening", seq = 1), true)
                voice.update(VoiceUi("thinking", heard = heard, seq = 2), true)
            }
            "answer" -> {
                VoiceLevels.ttsPlaying = true
                voice.update(VoiceUi("speaking", heard = heard, reply = reply, seq = 1), true)
            }
            "long" -> {
                VoiceLevels.ttsPlaying = true
                voice.update(
                    VoiceUi(
                        "speaking",
                        heard = "What's going on at home?",
                        reply = "The living room lights are off and the front door is locked. The thermostat is set to 21 degrees, and the washing machine finishes in 25 minutes. Tomorrow looks sunny with a high of 18 degrees.",
                        seq = 1,
                    ),
                    true,
                )
            }
            // The reply played on a speaker in the room (#5423): the question waits for a tap.
            "question" -> {
                val asked = VoiceUi("speaking", heard = heard, reply = reply, seq = 1)
                voice.update(asked, true)
                voice.update(asked.on(VoiceEvent.Question), true)
            }
            "error" -> {
                voice.update(VoiceUi("error: Home Assistant is not connected", seq = 1), true)
            }
        }
        repeat(3) { Mockup.layout(root, m.widthPixels, m.heightPixels); idle(220) }
        Mockup.save(name, root, m.widthPixels, m.heightPixels)
        VoiceLevels.mic = 0f
        VoiceLevels.ttsPlaying = false
    }

    private fun haPick(dark: Boolean): Themes.Pick {
        val raw = if (dark) Themes.Palette(0xff009ac7.toInt(), 0xffff9800.toInt(), 0xff111111.toInt())
        else Themes.Palette(0xff009ac7.toInt(), 0xffff9800.toInt(), 0xfffafafa.toInt())
        return Themes.Pick(Themes.ha(Themes.haPalette(raw, accentChosen = false)), dark)
    }

    /** 6-frame strip showing smooth lamp easing and word cross-fade across listening -> thinking -> answer. */
    @Test fun transitionStrip() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val w = 1440
        val h = 720
        val pick = haPick(dark = true)
        val root = FrameLayout(a)
        root.addView(Dashboard(a, dark = true), FrameLayout.LayoutParams(-1, -1))
        val voice = VoiceOverlay(a).apply {
            onCancel = {}
            theme = { pick }
            touch = { true }
        }
        root.addView(voice, FrameLayout.LayoutParams(-1, -1))
        a.setContentView(root, ViewGroup.LayoutParams(-1, -1))

        fun snap(): Bitmap {
            Mockup.layout(root, w, h)
            return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
        }
        fun step(ms: Long) {
            var left = ms
            while (left > 0L) {
                val d = minOf(16L, left)
                idle(d)
                left -= d
            }
        }

        val frames = ArrayList<Pair<String, Bitmap>>()
        VoiceLevels.mic = 0.55f
        var ui = VoiceUi("idle").on(VoiceEvent.Listening).on(VoiceEvent.Heard("turn off the kitchen lights"))
        voice.update(ui, enabled = true)
        step(480)
        frames += String.format(Locale.US, "1. Listening (height %.2f)", voice.lampScaleYNow) to snap()

        ui = ui.on(VoiceEvent.Thinking)
        voice.update(ui, enabled = true)
        step(160)
        frames += String.format(Locale.US, "2. Thinking +160 ms (height %.2f)", voice.lampScaleYNow) to snap()

        step(320)
        frames += String.format(Locale.US, "3. Thinking +480 ms (height %.2f)", voice.lampScaleYNow) to snap()

        VoiceLevels.ttsPlaying = true
        ui = ui.on(VoiceEvent.Reply("Turned off 3 lights in the kitchen.", announcement = false)).on(VoiceEvent.Speaking)
        voice.update(ui, enabled = true)
        step(96)
        frames += String.format(Locale.US, "4. Answer +96 ms (cross-fade, height %.2f)", voice.lampScaleYNow) to snap()

        step(144)
        frames += String.format(Locale.US, "5. Answer +240 ms (height %.2f)", voice.lampScaleYNow) to snap()

        step(260)
        frames += String.format(Locale.US, "6. Answer +500 ms (height %.2f)", voice.lampScaleYNow) to snap()

        val tw = 640
        val th = 320
        val labelH = 34
        val pad = 16
        val cols = 3
        val rows = 2
        val outW = pad + cols * (tw + pad)
        val outH = pad + rows * (th + labelH + pad)
        val strip = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(strip)
        canvas.drawColor(Color.rgb(12, 13, 16))
        val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = Color.argb(64, 255, 255, 255)
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(228, 232, 240)
            textSize = 20f
            typeface = Inter.typeface(a, Inter.MEDIUM, 14f)
        }
        val srcRect = Rect(0, 0, w, h)
        for ((idx, entry) in frames.withIndex()) {
            val col = idx % cols
            val row = idx / cols
            val x = pad + col * (tw + pad)
            val y = pad + row * (th + labelH + pad)
            canvas.drawText(entry.first, x.toFloat(), (y + 22).toFloat(), textPaint)
            val dst = Rect(x, y + labelH, x + tw, y + labelH + th)
            canvas.drawBitmap(entry.second, srcRect, dst, imgPaint)
            canvas.drawRect(dst, borderPaint)
        }
        File(File(Mockup.dir!!).apply { mkdirs() }, "assist-transition-strip.png").outputStream().use {
            strip.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun s1() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        val haDark = haPick(dark = true)
        val haLight = haPick(dark = false)
        val colorful = Themes.pick("aurora/dark")
        val gray = Themes.pick("graphite/dark")

        for (st in listOf("listen", "heard", "think", "answer", "long", "error")) {
            shootState("assist-s1-ha-dark-$st", haDark, st)
        }
        for ((look, pick) in listOf("dark" to haDark, "light" to haLight)) {
            shootState("assist-s1-ha-$look-question", pick, "question", heard = "Set a timer", reply = "For how long?")
        }
        for (st in listOf("listen", "answer", "error")) {
            shootState("assist-s1-ha-light-$st", haLight, st)
        }
        for (st in listOf("listen", "answer")) {
            shootState("assist-s1-aurora-dark-$st", colorful, st)
            shootState("assist-s1-graphite-dark-$st", gray, st)
        }
    }

    @Test @Config(qualifiers = "w480dp-h480dp-mdpi")
    fun square480() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        val haDark = haPick(dark = true)
        val haLight = haPick(dark = false)
        shootState("assist-480-ha-dark-listen", haDark, "listen")
        shootState("assist-480-ha-dark-long", haDark, "long")
        shootState("assist-480-ha-light-answer", haLight, "answer")
        shootState("assist-480-ha-dark-question", haDark, "question", heard = "Set a timer", reply = "For how long?")

        Language.setProfile("de")
        shootState(
            "assist-480-de-ha-dark-answer",
            haDark,
            "answer",
            heard = "Schalte die Küchenlichter aus",
            reply = "Drei Lichter in der Küche wurden ausgeschaltet. Die Haustür ist abgeschlossen.",
        )
        Language.reset()
    }

    @Test @Config(qualifiers = "w540dp-h960dp-port-xhdpi")
    fun mirror() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        val haDark = haPick(dark = true)
        val haLight = haPick(dark = false)
        shootState("assist-mirror-ha-dark-listen", haDark, "listen", touch = false)
        shootState("assist-mirror-ha-dark-question", haDark, "question", touch = false, heard = "Set a timer", reply = "For how long?")
        shootState("assist-mirror-ha-dark-answer", haDark, "answer", touch = false)
        shootState("assist-mirror-ha-light-answer", haLight, "answer", touch = false)
    }

    /** A stand-in dashboard in dark or light look so the rising ground veil shows cleanly. */
    private class Dashboard(context: Context, private val dark: Boolean) : View(context) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            val d = resources.displayMetrics.density
            c.drawColor(if (dark) Color.rgb(16, 18, 22) else Color.rgb(238, 240, 244))
            val card = if (dark) Color.rgb(27, 29, 34) else Color.WHITE
            val cols = if (width > height) 3 else 2
            val gap = 12f
            val cw = (width / d - gap * (cols + 1)) / cols
            for (i in 0 until 6) {
                val x = gap + (i % cols) * (cw + gap)
                val y = gap + (i / cols) * 140f
                p.color = card
                c.drawRoundRect(x * d, y * d, (x + cw) * d, (y + 128f) * d, 14 * d, 14 * d, p)
                p.color = if (dark) Color.rgb(200, 204, 210) else Color.rgb(60, 64, 72)
                p.textSize = 13 * d
                c.drawText("Living room ${i + 1}", (x + 14) * d, (y + 28) * d, p)
            }
        }
    }
}
