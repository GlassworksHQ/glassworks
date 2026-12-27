/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import dev.glassworks.i18n.Catalog
import dev.glassworks.ui.Inter
import dev.glassworks.ui.LineIcon
import dev.glassworks.ui.SetupLight

private val T = Catalog("onboarding")

/**
 * What's on the phone the stack holds up (#1878): Home Assistant, and the three taps that add this panel to it, over and
 * over. The names are Home Assistant's own in the panel's language, and [panel] is this panel's. Each page is drawn once; a
 * frame only puts them together. Main thread.
 */
class PhonePicture(private val context: Context, private val panel: String, width: Int, private val light: SetupLight) {
    private val k = width / WIDE
    private val w = width.coerceAtLeast(1)
    private val h = (HIGH * k).toInt().coerceAtLeast(1)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val copy = Paint(Paint.FILTER_BITMAP_FLAG)
    private val whole = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(whole)
    private val pages: List<Bitmap> by lazy { listOf(page(::first), page(::second), page(::third)) }

    private fun page(draw: (Canvas) -> Unit) = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b -> Canvas(b).let { it.scale(k, k); it.drawColor(PAGE); draw(it) } }
    private val done: Bitmap by lazy { page { last(it, added = true) } }
    private var shows = Float.NaN

    /** When it began ([StageClock.time]); null: it holds still, at its last page. */
    private var since: Float? = null

    /** Which of the taps is shown, 0 to 2. */
    var step = 0
        private set
    var onStep: ((Int) -> Unit)? = null

    /** Home Assistant has the panel: the last page says so, and stays. */
    var added = false
        set(v) { if (field != v) { field = v; shows = Float.NaN; if (v) since = null } }

    fun start(now: Float) { if (since == null) since = now }

    /** What's on it at [now]. */
    fun at(now: Float): Bitmap {
        val began = since
        val t = if (began == null) -1f else (now - began - BEGIN_MS).coerceAtLeast(0f) % ROUND_MS
        val i = if (t < 0f) 2 else (t / STEP_MS).toInt().coerceAtMost(2)
        val ms = t - i * STEP_MS
        if (i != step) { step = i; onStep?.invoke(i) }
        // A page comes in from the right as the finger lets go of the one before.
        val slide = if (t < 0f || i == 2) 0f else StageClock.OUT(((ms - TAP_AT - TAP_MS * .85f) / SLIDE_MS).coerceIn(0f, 1f))
        val tap = if (t < 0f) 0f else ((ms - TAP_AT) / TAP_MS).coerceIn(0f, 1f)
        if (added) { if (shows != ADDED) { shows = ADDED; canvas.drawBitmap(done, 0f, 0f, copy) }; return whole }
        val key = i + slide * .5f + tap * 10f
        if (key == shows) return whole
        shows = key
        canvas.drawBitmap(pages[i], -slide * .3f * w, 0f, copy)
        if (slide > 0f) canvas.drawBitmap(pages[i + 1], (1 - slide) * w, 0f, copy)
        if (tap > 0f && tap < 1f) finger(TAPS[i].first * k, TAPS[i].second * k, tap)
        return whole
    }

    private fun finger(x: Float, y: Float, t: Float) {
        fill.color = SetupLight.fade(-1, .36f * kotlin.math.sin(Math.PI.toFloat() * t))
        canvas.drawCircle(x, y, (20f - 7f * StageClock.SMOOTH((t / .45f).coerceAtMost(1f))) * k, fill)
        line.color = SetupLight.fade(-1, .75f * (1 - ((t - .45f) / .55f).coerceIn(0f, 1f)) * ((t - .3f) / .15f).coerceIn(0f, 1f))
        line.strokeWidth = 1.6f * k
        canvas.drawCircle(x, y, (13f + 21f * StageClock.OUT3(((t - .4f) / .6f).coerceIn(0f, 1f))) * k, line)
    }

    // ---- the pages, in units of a phone 200 wide

    private fun words(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int, weight: Int, room: Float, middle: Boolean = false) {
        text.typeface = Inter.typeface(context, weight, size)
        text.color = color
        text.textAlign = if (middle) Paint.Align.CENTER else Paint.Align.LEFT
        text.textSize = size
        while (text.measureText(s) > room && text.textSize > MIN_LETTERS) text.textSize -= .5f
        val shown = if (text.measureText(s) <= room) s else s.take(text.breakText(s, true, room - text.measureText("…"), null)).trimEnd() + "…"
        c.drawText(shown, x, y, text)
    }

    private fun icon(c: Canvas, i: LineIcon, x: Float, y: Float, s: Float, color: Int) = i.drawable(color).run {
        // Bounds are whole numbers: drawn ten times as large, so that they're fine enough here.
        c.save(); c.translate(x - s / 2, y - s / 2); c.scale(.1f, .1f); setBounds(0, 0, (s * 10).toInt(), (s * 10).toInt()); draw(c); c.restore()
    }

    private fun top(c: Canvas, title: String, back: Boolean) {
        words(c, "9:41", 18f, 20f, 11f, INK, 600, 60f)
        line.color = DIM; line.strokeWidth = 1.2f
        c.drawRoundRect(WIDE - 36, 11.5f, WIDE - 18, 21f, 3f, 3f, line)
        fill.color = DIM
        c.drawRoundRect(WIDE - 34, 13.5f, WIDE - 23, 19f, 1.5f, 1.5f, fill)
        if (back) icon(c, LineIcon.BACK, 22f, 48f, 20f, DIM)
        words(c, title, if (back) 38f else 18f, 53.5f, 17f, INK, 600, WIDE - if (back) 48f else 30f)
    }

    private fun row(c: Canvas, y: Float, i: LineIcon, name: String, on: Boolean = false) {
        if (on) { fill.color = SetupLight.fade(light.a, .17f); c.drawRoundRect(8f, y, WIDE - 8, y + 46, 14f, 14f, fill) }
        icon(c, i, 31f, y + 23, 22f, if (on) light.a else GRAY)
        words(c, name, 52f, y + 28.5f, 14.5f, if (on) -1 else 0xFFC9C9D1.toInt(), if (on) 600 else 450, WIDE - 64)
    }

    private fun first(c: Canvas) {
        top(c, HomeSearch.UNNAMED, back = false)
        row(c, 76f, LineIcon.HOME, T("onboarding.phone.overview"))
        row(c, 126f, LineIcon.MAP, T("onboarding.phone.map"))
        row(c, 176f, LineIcon.BOLT, T("onboarding.phone.energy"))
        row(c, 226f, LineIcon.PLAY, T("onboarding.phone.media"))
        row(c, 276f, LineIcon.COG, T("onboarding.ha.step.settings"), on = true)
    }

    private fun second(c: Canvas) {
        top(c, T("onboarding.ha.step.settings"), back = true)
        row(c, 76f, LineIcon.PUZZLE, T("onboarding.ha.step.devices"), on = true)
        row(c, 126f, LineIcon.CLOCK, T("onboarding.phone.automations"))
        row(c, 176f, LineIcon.HOME, T("onboarding.phone.areas"))
        row(c, 226f, LineIcon.BROWSER, T("onboarding.phone.dashboards"))
        row(c, 276f, LineIcon.MIC, T("onboarding.phone.assistants"))
    }

    private fun third(c: Canvas) = last(c, added = false)

    private fun last(c: Canvas, added: Boolean) {
        top(c, T("onboarding.ha.step.devices"), back = true)
        words(c, T("onboarding.phone.discovered"), 18f, 92f, 13.5f, GRAY, 500, WIDE - 36)
        fill.color = 0xFF1E2027.toInt()
        c.drawRoundRect(12f, 104f, WIDE - 12, 236f, 16f, 16f, fill)
        line.color = SetupLight.fade(light.a, .4f); line.strokeWidth = 1.5f
        c.drawRoundRect(12f, 104f, WIDE - 12, 236f, 16f, 16f, line)
        icon(c, LineIcon.BROWSER, 38f, 134f, 26f, 0xFF38BDF8.toInt())
        words(c, panel, 60f, 132f, 14.5f, -1, 600, WIDE - 84)
        words(c, T("onboarding.phone.integration"), 60f, 148f, 11.5f, GRAY, 400, WIDE - 84)
        fill.color = if (added) 0x2634D399 else light.a
        c.drawRoundRect(24f, 176f, WIDE - 24, 220f, 22f, 22f, fill)
        if (added) icon(c, LineIcon.CHECK, WIDE / 2, 198f, 24f, 0xFF34D399.toInt())
        else words(c, T("onboarding.phone.add"), WIDE / 2, 203.5f, 16f, 0xFF10141F.toInt(), 650, WIDE - 64, middle = true)
        fill.color = 0xFF17181D.toInt()
        c.drawRoundRect(12f, 250f, WIDE - 12, 336f, 16f, 16f, fill)
        fill.color = 0xFF2A2C34.toInt()
        c.drawRoundRect(28f, 272f, 98f, 281f, 5f, 5f, fill)
        c.drawRoundRect(28f, 292f, 138f, 301f, 5f, 5f, fill)
    }

    companion object {
        private const val ADDED = -1f
        private const val WIDE = 200f
        private const val HIGH = 358f
        private const val MIN_LETTERS = 10f
        private const val PAGE = 0xFF111216.toInt()
        private const val INK = 0xFFF4F4F5.toInt()
        private const val DIM = 0xFFD4D4D8.toInt()
        private const val GRAY = 0xFFA1A1AA.toInt()

        /** Where the finger goes on each page. */
        private val TAPS = listOf(70f to 299f, 80f to 99f, 100f to 198f)

        private const val BEGIN_MS = 1_000f
        private const val STEP_MS = 1_640f
        private const val TAP_AT = 480f
        private const val TAP_MS = 620f
        private const val SLIDE_MS = 460f

        /** The three of them, and a rest at the last. */
        private const val ROUND_MS = 2 * STEP_MS + 2_500f
    }
}
