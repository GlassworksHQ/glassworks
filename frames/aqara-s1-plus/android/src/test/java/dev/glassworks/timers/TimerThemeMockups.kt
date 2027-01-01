/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.timers

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.KioskPrefs
import dev.glassworks.TimerBoard
import dev.glassworks.TimerBoard.Entry
import dev.glassworks.TimerOverlay
import dev.glassworks.i18n.Language
import dev.glassworks.theme.Themes
import dev.glassworks.ui.LampLight
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import org.junit.After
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
import java.io.File
import java.time.Duration

/**
 * Timers on quiet opaque glass pills + finished timers on the shared full-screen stage across dark, light, colorful,
 * and gray themes at 1440×720 (S1), 480×480 (square, including German), and 1080×1920 (upright, no touch).
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*TimerThemeMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TimerThemeMockups {
    @get:Rule val light = LightInPlace()

    private val dir = System.getProperty("s1.mockupDir")

    @Before fun setUp() {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        android.animation.ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, 0f)
        Mockup.interFromSources()
    }

    @After fun tearDown() {
        TimerBoard.reset()
        Language.reset()
        android.animation.ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, 1f)
    }

    private fun idle(ms: Long = 600) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun layout(v: View, w: Int, h: Int) {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
    }

    private fun save(name: String, v: View, w: Int, h: Int) {
        val scratch = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        repeat(3) { layout(v, w, h); v.draw(Canvas(scratch)); idle(200) }
        layout(v, w, h)
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        File(File(dir!!).apply { mkdirs() }, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun haPick(dark: Boolean): Themes.Pick {
        val raw = if (dark) Themes.Palette(0xff009ac7.toInt(), 0xffff9800.toInt(), 0xff111111.toInt())
        else Themes.Palette(0xff009ac7.toInt(), 0xffff9800.toInt(), 0xfffafafa.toInt())
        return Themes.Pick(Themes.ha(Themes.haPalette(raw, accentChosen = false)), dark)
    }

    private fun scene(pick: Themes.Pick, w: Int, h: Int, touch: Boolean = true): Pair<FrameLayout, TimerOverlay> {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        a.getSharedPreferences("timers", Context.MODE_PRIVATE).edit().clear().commit()
        val root = FrameLayout(a)
        root.addView(Dashboard(a, pick.palette.darkGround), FrameLayout.LayoutParams(-1, -1))
        val timers = TimerOverlay(a).apply {
            this.touch = { touch }
            this.theme = { pick }
        }
        root.addView(timers, timers.layoutParams())
        a.setContentView(root, ViewGroup.LayoutParams(-1, -1))
        layout(root, w, h)
        idle()
        return root to timers
    }

    private fun shootTheme(tag: String, name: String, pick: Themes.Pick, w: Int, h: Int, touch: Boolean, allStates: Boolean) {
        // t-two (normal running pills)
        var (root, timers) = scene(pick, w, h, touch)
        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 444, true), Entry("r", "Rice", 1200, 892, true)))
        timers.refresh(); idle(300)
        save("timers-$tag-$name-two", root, w, h)

        // t-ten (last 10 seconds: larger quiet pill, no amber, no edge light)
        TimerBoard.update(listOf(Entry("e", "Eggs", 420, 6, true)))
        timers.refresh(); idle(300)
        save("timers-$tag-$name-ten", root, w, h)

        if (allStates) {
            // t-paused
            TimerBoard.update(listOf(Entry("p", "Pasta", 600, 391, false)))
            timers.refresh(); idle(300)
            save("timers-$tag-$name-paused", root, w, h)

            // t-four (board)
            TimerBoard.update(listOf(
                Entry("p", "Pasta", 600, 491, true), Entry("r", "Rice", 1200, 892, true),
                Entry("o", "Oven", 2700, 1470, false), Entry("e", "Eggs", 420, 7, true),
            ))
            timers.refresh(); idle(300)
            save("timers-$tag-$name-four", root, w, h)
        }

        // t-done-running (Eggs done, Pasta still running)
        val s = scene(pick, w, h, touch); root = s.first; timers = s.second
        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 271, true), Entry("e", "Eggs", 420, 0, true)))
        TimerBoard.finished("Eggs")
        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 271, true)))
        timers.refresh(); idle(600)
        save("timers-$tag-$name-done-running", root, w, h)
        TimerBoard.dismissFinished(); TimerBoard.reset()

        if (allStates) {
            // t-done (only Eggs finished)
            val s2 = scene(pick, w, h, touch); root = s2.first; timers = s2.second
            TimerBoard.update(listOf(Entry("e", "Eggs", 420, 0, true)))
            TimerBoard.finished("Eggs")
            TimerBoard.update(emptyList())
            timers.refresh(); idle(600)
            save("timers-$tag-$name-done", root, w, h)
            TimerBoard.dismissFinished(); TimerBoard.reset()
        }
    }

    @Test fun missedTimers() = missed("s1", 1440, 720)

    @Test @Config(qualifiers = "w320dp-h480dp-port-mdpi")
    fun missedTimersNarrow() = missed("narrow", 320, 480)

    private fun missed(tag: String, w: Int, h: Int) {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", dir != null)
        for (language in listOf("en", "de", "es", "fr", "it", "nl", "pl", "pt-BR", "sv")) {
            Language.setProfile(language)
            for (dark in listOf(true, false)) {
                val theme = if (dark) "dark" else "light"
                val prefix = "missed-$tag-$language-$theme"
                TimerBoard.reset()
                val (root, timers) = scene(haPick(dark), w, h)
                TimerBoard.finished(if (language == "de") "Nudeln" else "Pasta", id = "p", totalSeconds = 600, missedByMs = 720_000)
                timers.refresh()
                idle()
                save("$prefix-one", root, w, h)
                TimerBoard.finished(if (language == "de") "Eier" else "Eggs", id = "e", totalSeconds = 420, missedByMs = 180_000)
                timers.refresh()
                idle()
                save("$prefix-two", root, w, h)
            }
        }
    }

    @Test fun s1() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", dir != null)
        shootTheme("s1", "ha-dark", haPick(dark = true), 1440, 720, touch = true, allStates = true)
        shootTheme("s1", "ha-light", haPick(dark = false), 1440, 720, touch = true, allStates = true)
        shootTheme("s1", "aurora-dark", Themes.pick("aurora/dark"), 1440, 720, touch = true, allStates = false)
        shootTheme("s1", "graphite-dark", Themes.pick("graphite/dark"), 1440, 720, touch = true, allStates = false)

        // Finished timer without touch (sentence-case self-closing hint).
        val (root, timers) = scene(haPick(dark = true), 1440, 720, touch = false)
        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 271, true), Entry("e", "Eggs", 420, 0, true)))
        TimerBoard.finished("Eggs")
        TimerBoard.update(listOf(Entry("p", "Pasta", 600, 271, true)))
        timers.refresh(); idle(600)
        save("timers-s1-ha-dark-done-notouch", root, 1440, 720)
        TimerBoard.dismissFinished(); TimerBoard.reset()
    }

    @Test @Config(qualifiers = "w480dp-h480dp-mdpi")
    fun square480() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", dir != null)
        val haDark = haPick(dark = true)
        val haLight = haPick(dark = false)
        shootTheme("480", "ha-dark", haDark, 480, 480, touch = true, allStates = false)
        shootTheme("480", "ha-light", haLight, 480, 480, touch = true, allStates = false)

        // German 480×480 Timer Done + still running
        Language.setProfile("de")
        val (root, timers) = scene(haDark, 480, 480, touch = true)
        TimerBoard.update(listOf(
            Entry("w", "Waschmaschine", 2700, 0, true),
            Entry("n", "Nudeln", 600, 271, true),
        ))
        TimerBoard.finished("Waschmaschine")
        TimerBoard.update(listOf(Entry("n", "Nudeln", 600, 271, true)))
        timers.refresh(); idle(600)
        save("timers-480-de-ha-dark-done-running", root, 480, 480)
        TimerBoard.dismissFinished(); TimerBoard.reset()
        Language.reset()
    }

    @Config(qualifiers = "w540dp-h960dp-port-xhdpi")
    @Test fun mirror() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", dir != null)
        shootTheme("mirror", "ha-dark", haPick(dark = true), 1080, 1920, touch = false, allStates = false)
        shootTheme("mirror", "ha-light", haPick(dark = false), 1080, 1920, touch = false, allStates = false)
    }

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
                p.color = if (i == 4) (if (dark) Color.rgb(74, 61, 26) else Color.rgb(254, 243, 199)) else card
                c.drawRoundRect(x * d, y * d, (x + cw) * d, (y + 128f) * d, 14 * d, 14 * d, p)
                p.color = if (dark) Color.rgb(200, 204, 210) else Color.rgb(60, 64, 72)
                p.textSize = 13 * d
                c.drawText("Card ${i + 1}", (x + 14) * d, (y + 28) * d, p)
            }
        }
    }
}
