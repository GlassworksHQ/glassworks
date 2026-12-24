/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.FakeHaServer
import dev.glassworks.engine.vitro.cards.ClockCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.device.RunBox
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/**
 * The box a one-line run is weighed in on Vitro's side of the device run ([RunBox], VitroDump), against the web probe's
 * (`lib/devicepage.mjs`, which cuts a run whose `line-height` is at most 0.9 of its glyph box and of its font size to its
 * line box). The
 * numbers are the clock card's with `show_seconds` at 150 px, from the held-clock lane's device run r3 (API 29 emulator,
 * 1.5x, 2026-12-02): the seconds' "00" is 10 px Roboto at `line-height: 0.9`, the AM/PM under it the same at 0.6
 * opacity. Weighed in its 18 px glyph box, Vitro's "00" took in the top two rows of its "AM" and read −12.2% (#1347);
 * the web's 14 px box, cut to the line, holds the digits alone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class RunBoxTest {
    /** VitroDump's glyph box: the font's ascent and descent (Roboto's hhea 1900 / 500 in 2048), each up to a px. */
    private fun glyphBox(baseline: Int, px: Float): Pair<Int, Int> =
        floor(baseline - ceil(px * 1900 / 2048.0)).toInt() to ceil(baseline + ceil(px * 500 / 2048.0)).toInt()

    @Test
    fun `the clock's seconds are weighed in their line box, as the web weighs them`() {
        // r3, w150: Vitro's "00" sat on the 2421st px; its glyph box was 2407 to 2425, as the dump reported it.
        val (top, bottom) = glyphBox(2421, 15f)
        assertEquals(2407 to 2425, top to bottom)
        // `line-height: 0.9` of 10 px: 13.5 device px, under 0.9 of 18. The web's box was y 1605.367 h 9 CSS px, which the
        // report reads as 2408 and 14 px; Vitro's, about the same middle, is 2409 and 14, which stops above the AM's top row
        // (2424 in Vitro, 2423 on the web).
        assertEquals(2409 to 14, RunBox.cut(top, bottom, 13.5f))
        // At 0.9 of its 15 px font too, as the web reads 9 <= 0.9 * 10.
        assertEquals(2409 to 14, RunBox.cut(top, bottom, 13.5f, 15f))
        // A line box the dump reads as a whole px (Android's line) lands on the same rows.
        assertEquals(2409 to 14, RunBox.cut(top, bottom, 14f))
        assertEquals(2410 to 13, RunBox.cut(top, bottom, 13f))
    }

    @Test
    fun `the clock's digits are weighed in their line box too`() {
        // 24 px at `line-height: 0.8`: a 28.8 px line in a 43 px glyph box (34 above the baseline, 9 below).
        val (top, bottom) = glyphBox(2435, 36f)
        assertEquals(43, bottom - top)
        val (t, h) = RunBox.cut(top, bottom, 28.8f, 36f)
        assertEquals(29, h)
        assertEquals((top + bottom) / 2f - 14.4f, t.toFloat(), 0.5f)
    }

    @Test
    fun `a run whose line holds its glyphs keeps its glyph box`() {
        // 14 px text in a 22.4 px line (the entities card): the line is taller than the 26 px glyph box... at 1.5x it is
        // 33.6, so the glyph box stays (#1116's cut).
        val (top, bottom) = glyphBox(100, 21f)
        assertEquals(top to bottom - top, RunBox.cut(top, bottom, 33.6f))
        // `line-height: 1` on 24 px: 36 px of a 43 px glyph box is 0.84 of it, under 0.9, but the whole font size: kept,
        // as the web keeps a `line-height: 1` text (d562d8641); with no font size, the glyph box alone decides.
        val (ht, hb) = glyphBox(200, 36f)
        assertEquals(ht to hb - ht, RunBox.cut(ht, hb, 36f, 36f))
        assertEquals(36, RunBox.cut(ht, hb, 36f).second)
        // The calendar's narrow "+1": 11 px on a 12 px line, 18 device px in a 21 px glyph box. The web weighed it in its
        // 21 px glyph box, and so does the dump (a cut to 18 read it 17.6% light at 324 px, device run 2026-12-02).
        assertEquals(944 to 21, RunBox.cut(944, 965, 18f, 16.5f))
        // Run 46964534124's boxes, from before the font size was asked: the narrow "+1" at 324 px (glyph box 661 to 682)
        // and the "+1 more" at 498 px (2365 to 2386), 11 px on a 12 px line both. The dump weighed them in 663 + 18 and
        // 2367 + 18, the web in their 21 px glyph boxes, and the gate read -15.2% and -6.2%. With the font size the cut
        // keeps the glyph box, where the same screenshots weigh within 5.3% and 1.4% of HA's.
        assertEquals(663 to 18, RunBox.cut(661, 682, 18f))
        assertEquals(661 to 21, RunBox.cut(661, 682, 18f, 16.5f))
        assertEquals(2367 to 18, RunBox.cut(2365, 2386, 18f))
        assertEquals(2365 to 21, RunBox.cut(2365, 2386, 18f, 16.5f))
        // Just past 0.9 of the glyph box: kept.
        assertEquals(ht to hb - ht, RunBox.cut(ht, hb, 0.91f * (hb - ht)))
        // No line height (a view without a layout line): kept.
        assertEquals(ht to hb - ht, RunBox.cut(ht, hb, 0f))
    }

    @Test
    fun `a brighter line under the run sets the peak the run is weighed against`() {
        // The gate's own arithmetic (ParityGates.inkProfile) on a made-up crop: a 0.4-opacity stroke (the seconds) in
        // rows 2 to 12 and a 0.6-opacity one (the AM's top) in rows 16 and 17, on HA's dark card. Weighed in the 18 row
        // glyph box, the AM's brighter ink is the peak and the seconds' own strokes count for two thirds of themselves;
        // in the 14 row line box they're weighed against their own peak, as the web weighs them.
        val w = 10; val h = 18
        val bg = 0xff1c1c1c.toInt()
        fun grey(a: Float) = (28 + ((225 - 28) * a).toInt()).let { 0xff000000.toInt() or (it shl 16) or (it shl 8) or it }
        val px = IntArray(w * h) { bg }
        for (y in 2..12) for (x in 2..3) px[y * w + x] = grey(0.4f)
        for (y in 16..17) for (x in 2..7) px[y * w + x] = grey(0.6f)
        val text = 0xffe1e1e1.toInt()
        val glyph = ParityGates.inkProfile(px, w, h, intArrayOf(0, 0, w, 18), text)!!
        val line = ParityGates.inkProfile(px, w, h, intArrayOf(0, 1, w, 14), text)!!
        assertEquals(2.0 * 11 / 2, line.weight, 1e-6)
        assertTrue("${glyph.weight} vs ${line.weight}", glyph.weight < 0.8 * line.weight)
    }

    // --- the seconds' TextView keeps its CSS line box, so the dump has a line height to cut to ---

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val dp: Float get() = activity.resources.displayMetrics.density

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    @Test
    fun `the clock's seconds and AM PM keep their 9 px line through every tick`() {
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            haConfig = { JSONObject().put("time_zone", "UTC") },
        )
        val clock = ClockCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "clock", "show_seconds": true, "time_format": "12", "time_zone": "server"}""")))
        activity.setContentView(FrameLayout(activity).apply { addView(clock, FrameLayout.LayoutParams((150 * dp).toInt(), (56 * dp).toInt())) })
        val at = java.util.GregorianCalendar(java.util.TimeZone.getTimeZone("UTC"), java.util.Locale.US).apply {
            clear(); set(2026, java.util.Calendar.NOVEMBER, 23, 10, 8, 0)
        }.time
        for (tick in 0..1) {
            clock.renderAt(java.util.Date(at.time + tick * 1_000L))
            org.robolectric.shadows.ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS)
            val small = all(clock).filterIsInstance<TextView>().filter { abs(it.textSize - 10f * dp) < 0.5f }
            assertEquals(small.map { it.text.toString() }.toString(), listOf(String.format("%02d", tick), "AM"), small.map { it.text.toString() })
            for (v in small) {
                val l = v.layout!!
                val line = (l.getLineBottom(0) - l.getLineTop(0)).toFloat()
                // 13.5 device px, as a whole px: the dump's line height, under 0.9 of the 18 px glyph box, so it cuts.
                assertTrue("${v.text}: line $line", abs(line - 9f * dp) <= 0.5f)
                assertTrue("${v.text}: line $line", line <= RunBox.CUT * 18)
            }
        }
    }
}
