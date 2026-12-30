/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.KioskPrefs
import dev.glassworks.manage.ManageFixture
import dev.glassworks.manage.SettingsNav
import dev.glassworks.manage.Tile
import dev.glassworks.manage.paneRow
import dev.glassworks.radio.FixedReadout
import dev.glassworks.radio.radioDefinition
import dev.glassworks.theme.Themes
import dev.glassworks.ui.LightInPlace
import dev.glassworks.ui.Mockup
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Uplight (#4449): every text on the Overview, on a narrow screen's list, on the pages with a lamp, on a sheet and on the PIN page stands out at least 4.5 to 1 from what is behind it,
 * the lamp at full height, in each theme, on a wide, a square and an upright glass, all fine and with something to fix.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsLampContrastTest {
    @get:Rule val lightInPlace = LightInPlace()
    @Before fun setUp() { Mockup.interFromSources() }

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi") fun wide() = check(1440, 720)
    @Test @Config(qualifiers = "w480dp-h480dp-mdpi") fun square() = check(480, 480)
    @Test @Config(qualifiers = "w800dp-h1280dp-port-mdpi") fun upright() = check(800, 1280)

    private val white = Themes.custom(Themes.Palette(Color.WHITE, Color.WHITE, Color.BLACK), Themes.Palette(Color.WHITE, Color.WHITE, Color.BLACK))

    private fun check(w: Int, h: Int) {
        val f = ManageFixture()
        val a = Mockup.activity()
        KioskPrefs(a).screenMode = "presence" // its idle timeout is a row then
        val m = MenuFixture.model(a, radioDefinition(a, FixedReadout(null, running = true)), volume = MenuFixture.volume(index = 15), wifi = MenuFixture.network())
        val panes = m.sections.filter { it.id in m.panes }.map { paneRow(it.id, it) }
        val pin = PinLock(a.getSharedPreferences("kiosk", android.content.Context.MODE_PRIVATE)).apply { set("12345678") }
        var theme = Themes.GLASSWORKS
        var bad = false
        val o = Mockup.show(KioskSettingsOverlay(a))
        o.overview = KioskSettingsOverlay.Overview({
            f.status.copy(theme = theme, panes = panes, sections = m.sections,
                tiles = f.status.tiles.map { if (bad && it.label == "Home Assistant") Tile(it.label, "Not connected", it.detail, Tile.Tone.PROBLEM) else it })
        }, f.actions)
        o.show(m)
        Mockup.layout(o, w, h) // it knows its shape once it's laid out
        var texts = 0
        val low = ArrayList<String>()
        for (t in Themes.ALL + white) for (wrong in listOf(false, true)) {
            theme = t; bad = wrong
            // The Appearance page's lamp is in its own pick's colors.
            KioskPrefs(a).apply { if (t === white) { customTheme = white; overlayTheme = "custom/dark" } else overlayTheme = "${t.id}/dark" }
            val pages = listOf(null, SettingsNav.OVERVIEW.takeIf { w < 600 }) + PAGES.takeIf { !wrong }.orEmpty()
            for (page in pages.distinct()) {
                if (page != null) o.previewSection(page) else if (w >= 600) o.previewSection(SettingsNav.OVERVIEW) else if (o.pageShown) o.back()
                o.refresh(); Mockup.idle(); Mockup.layout(o, w, h)
                val at = "${t.id}${if (wrong) ", a problem" else ""}${page?.let { ", $it" }.orEmpty()}"
                // The whole page, a screenful at a time: the light reaches under its slit, which a square glass has near its foot.
                val scroll = views(o).filterIsInstance<ScrollView>().filter { it.isShown }.maxBy { it.left + it.width }
                var y = 0
                do {
                    scroll.scrollTo(0, y)
                    texts += measure(o, w, h, "$at, $y px down", low)
                    y += scroll.height - 2 * scroll.verticalFadingEdgeLength
                } while (y < scroll.getChildAt(0).height - scroll.height + scroll.verticalFadingEdgeLength)
                scroll.scrollTo(0, 0)
            }
            if (wrong) continue
            o.previewSection("screen")
            o.previewEdit("Idle timeout"); Mockup.idle(); Mockup.layout(o, w, h)
            texts += measure(o, w, h, "${t.id}, a sheet", low, o.previewSheet()!!)
            // The PIN's keys stand in the light, which is as high as it gets with the longest PIN.
            o.hide(); Mockup.idle()
            o.lock = pin
            o.show(m); Mockup.idle(); Mockup.layout(o, w, h)
            repeat(8) { views(o.previewPad()!!).filterIsInstance<TextView>().first { it.text.toString() == "1" }.performClick() }
            Mockup.idle(); Mockup.layout(o, w, h)
            texts += measure(o, w, h, "${t.id}, the PIN", low)
            o.hide(); Mockup.idle()
            o.lock = null
            o.show(m); Mockup.idle(); Mockup.layout(o, w, h)
        }
        assertTrue("$texts texts measured", texts > 100)
        assertTrue(low.joinToString("\n"), low.isEmpty())
    }

    private companion object {
        /** Brightness and volume, both all the way up, a pane that runs, the signal and the themes. */
        val PAGES = listOf("screen", "sound", "voice", CoreSettings.NETWORK, CoreSettings.APPEARANCE)
    }

    private fun views(v: View): Sequence<View> = sequence { yield(v); if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i))) }

    /** Draws [o] without its texts (those in [from]) and holds each text's ink against the brightest and the darkest pixel behind it. */
    private fun measure(o: View, w: Int, h: Int, at: String, low: MutableList<String>, from: View = o): Int {
        val texts = views(from).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotBlank() }.toList()
        val inks = texts.map { it.currentTextColor }
        texts.forEach { it.setTextColor(Color.TRANSPARENT) }
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        o.draw(Canvas(b))
        texts.zip(inks).forEach { (t, c) -> t.setTextColor(c) }
        var n = 0
        for ((t, ink) in texts.zip(inks)) {
            fun inMenu(v: View) = Rect(0, 0, v.width, v.height).also { (o as ViewGroup).offsetDescendantRectToMyCoords(v, it) }
            // The words themselves: a pill's corners are not behind them.
            val lines = t.layout ?: continue
            val words = Rect(lines.let { l -> (0 until l.lineCount).minOf { l.getLineLeft(it) } }.toInt(), 0, lines.let { l -> (0 until l.lineCount).maxOf { l.getLineRight(it) } }.toInt(), lines.height)
            // One line's letters or digits as they are, without the font's empty space over and under them: a large number has a lot of it.
            if (lines.lineCount == 1) Rect().also { t.paint.getTextBounds(t.text.toString(), 0, t.text.length, it) }.let { ink ->
                words.top = lines.getLineBaseline(0) + ink.top
                words.bottom = lines.getLineBaseline(0) + ink.bottom
            }
            val r = inMenu(t).let { v -> words.apply { offset(v.left + t.totalPaddingLeft, v.top + t.totalPaddingTop) } }
            // What a page fades at its edge is on its way out: a text counts where all of it is clear of that.
            val port = generateSequence(t.parent as? View) { it.parent as? View }.takeWhile { it !== o }.firstOrNull { it is ScrollView }
                ?.let { s -> Rect(0, 0, s.width, s.height).also { b -> (o as ViewGroup).offsetDescendantRectToMyCoords(s, b); b.offset(s.scrollX, s.scrollY); b.bottom -= (s as ScrollView).verticalFadingEdgeLength; if (s.scrollY > 0) b.top += s.verticalFadingEdgeLength } } ?: Rect(0, 0, w, h)
            if (!port.contains(r)) continue
            n++
            var least = Double.MAX_VALUE
            for (y in r.top until r.bottom step 2) for (x in r.left until r.right.coerceAtMost(w) step 2) least = minOf(least, Themes.contrast(ink, b.getPixel(x, y)))
            if (least < 4.5) low += "$at: “${t.text}” ${"%.2f".format(least)}"
        }
        return n
    }
}
