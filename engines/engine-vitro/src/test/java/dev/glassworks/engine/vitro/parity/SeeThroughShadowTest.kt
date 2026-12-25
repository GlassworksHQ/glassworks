/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.view.View
import dev.glassworks.engine.vitro.cards.StackInCardView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/** A see-through card's `box-shadow` against HA's own drawing of it (#3533): the px around the card, out from its edges. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SeeThroughShadowTest {
    private val root = ParityFiles.committed

    @Test fun aTilesShadow() = compare("tile-see-through-shadow", darkest = 40)

    /** In a row: only its first card has one, so what's right of the row is the page. */
    @Test fun aGlowWithASpreadInARow() = compare("horizontal-stack-see-through-shadow", darkest = 60)

    /** `keep: {box_shadow: true}` alone: both cards' glow in the gap between them, cut at the stack's own edge. */
    @Test fun theShadowsAStackInCardKeeps() {
        val id = "s-stack-in-keep-box-shadow-true"
        val frame = ParityFrame.load().first { it.id == "s1" }
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        val case = ParityCase.parse(id, JSONObject(root.resolve("corpus/$id.json").readText()))
        val ref = ParityReference.find(root, frame, case)!!
        val ha = BitmapFactory.decodeFile(ref.png.path)
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val render = ParityRenderer(activity.get(), frame, root, ParityShared.load(root)).render(case, ref)
            val box = ref.json.getJSONArray("slots").getJSONObject(0)
            val left = Math.round((box.getDouble("x") - ref.clip.x) * 1.5).toInt()
            // The stack's 1 px border, a 56 px tile and half the 8 px gap: 103.5 device px, drawn from the px under it.
            val middle = Math.floor((box.getDouble("y") - ref.clip.y + 1 + 56 + 4) * 1.5 + 0.5).toInt()
            val slot = render.slots.single()
            val stack = ParityViews.all(render.slotViews.single()).filterIsInstance<StackInCardView>().single()
            val (one, two) = stack.children
            fun top(v: View): Int = generateSequence(v) { it.parent as? View }.takeWhile { it !== render.slotViews.single() }.sumOf { it.top }
            val x = Math.round(slot.x * render.density).toInt()
            val gap = Math.round(slot.y * render.density).toInt() + (top(one) + one.height + top(two)) / 2
            fun rgb(b: Bitmap, px: Int, py: Int) = b.getPixel(px, py).let { listOf(Color.red(it), Color.green(it), Color.blue(it)) }
            val off = ArrayList<String>()
            for (dy in -4..3) for (dx in listOf(120, 200, 300)) {
                val (theirs, ours) = PANEL[dy + 4] to rgb(render.bitmap, x + dx, gap + dy)
                assertTrue("HA's glow is there", rgb(ha, left + dx, middle + dy).let { it[0] - it[2] > 40 })
                if (theirs.indices.any { abs(theirs[it] - ours[it]) > 8 }) off += "$dy px from the middle at $dx: HA $theirs, Vitro $ours"
            }
            // Nothing past the stack's own edge.
            for (out in 1..8) if (rgb(render.bitmap, x - out, gap) != rgb(render.bitmap, x - 11, gap)) off += "$out px outside"
            for (out in 1..8) if (rgb(ha, left - 1 - out, middle) != rgb(ha, left - 11, middle)) off += "HA shows it $out px outside"
            assertEquals("${off.size} off:\n${off.joinToString("\n")}", emptyList<String>(), off)
        }
    }

    private fun compare(id: String, darkest: Int) {
        val frame = ParityFrame.load().first { it.id == "s1" }
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        val case = ParityCase.parse(id, JSONObject(root.resolve("corpus/$id.json").readText()))
        val ref = ParityReference.find(root, frame, case)!!
        val ha = BitmapFactory.decodeFile(ref.png.path)
        val off = ArrayList<String>()
        var most = 0
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val render = ParityRenderer(activity.get(), frame, root, ParityShared.load(root)).render(case, ref)
            val box = ref.json.getJSONArray("slots").getJSONObject(0)
            fun edges(x: Float, y: Float, w: Float, h: Float, d: Float) = listOf(x * d, y * d, (x + w) * d, (y + h) * d).map(Math::round)
            val want = edges(box.getDouble("x").toFloat() - ref.clip.x.toFloat(), box.getDouble("y").toFloat() - ref.clip.y.toFloat(), box.getDouble("w").toFloat(), box.getDouble("h").toFloat(), 1.5f)
            val got = render.slots.single().let { edges(it.x.toFloat(), it.y.toFloat(), it.w.toFloat(), it.h.toFloat(), render.density) }
            fun px(b: Bitmap, x: Int, y: Int) = b.getPixel(x, y).let { intArrayOf(Color.red(it), Color.green(it), Color.blue(it)) }
            // Out from the middle of the left and right edges, and from a third along the top and bottom ones: the first card's.
            for (out in 0..11) {
                fun at(b: Bitmap, e: List<Int>) = mapOf(
                    "left" to px(b, e[0] - 1 - out, (e[1] + e[3]) / 2), "right" to px(b, e[2] + out, (e[1] + e[3]) / 2),
                    "over" to px(b, e[0] + (e[2] - e[0]) / 3, e[1] - 1 - out), "under" to px(b, e[0] + (e[2] - e[0]) / 3, e[3] + out),
                )
                val (theirs, ours) = at(ha, want) to at(render.bitmap, got)
                for ((side, t) in theirs) {
                    val o = ours.getValue(side)
                    most = maxOf(most, 250 - t.min())
                    if (t.indices.any { abs(t[it] - o[it]) > 6 }) off += "$out px $side: HA ${t.toList()}, Vitro ${o.toList()}"
                }
            }
        }
        assertTrue("HA's shows there: $most", most > darkest)
        assertEquals("${off.size} off:\n${off.joinToString("\n")}", emptyList<String>(), off)
    }

    private companion object {
        /**
         * HA's page in the gap on the panel's own browser, 4 px over its middle to 3 under it (GeckoView on the Android 10 emulator,
         * 2026-12-25). Not from the reference: that's Chromium without a graphics chip, whose blur is off by itself (84 for 92).
         */
        val PANEL = listOf(
            listOf(109, 61, 18), listOf(101, 58, 19), listOf(96, 56, 20), listOf(92, 54, 20),
            listOf(93, 54, 20), listOf(95, 55, 19), listOf(101, 58, 19), listOf(109, 61, 18),
        )
    }
}
