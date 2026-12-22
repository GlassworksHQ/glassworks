/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.HaGridLayout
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
import org.robolectric.shadows.ShadowLooper
import java.util.Locale

/**
 * Each card as tall as GeckoView lays it out, before rounding (#3469, #3470): a corpus case's card, with its reference's
 * states and answers, in cells of the comparison screens' widths at 1.5x. The heights in `card-heights.json` are the boxes
 * those screens recorded from HA. What stands under the card starts where they put it, in whole px.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class CardExactHeightsTest {
    /** The exact and the measured height of [card] in a [css] px cell, and the top of what's [GAP] px under it. */
    private fun heights(activity: Activity, card: View, css: Int, ha: Double): Triple<Double, Int, Int> {
        (card.parent as? ViewGroup)?.removeView(card)
        // A third of a wide view's three columns is 497.8 CSS px, not a whole one.
        val (cols, px) = if (css == 498) 3 to 2240 else 1 to css * 3 / 2
        val under = object : View(activity), ExactHeight {
            override val exactHeightPx = 60f
            override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), 60)
        }
        val grid = HaGridLayout(activity, cols, 0, GAP, false).apply {
            addView(card, HaGridLayout.LayoutParams(1))
            addView(under, HaGridLayout.LayoutParams(cols))
        }
        activity.setContentView(FrameLayout(activity).apply { addView(grid, FrameLayout.LayoutParams(px, FrameLayout.LayoutParams.WRAP_CONTENT)) })
        // A statistics graph samples its chart again for a new width, on another thread.
        var passes = 0
        while (passes < 4 || (passes < 100 && Math.abs(card.measuredHeight - ha) >= 1)) {
            if (passes++ >= 4) Thread.sleep(10)
            ShadowLooper.idleMainLooper()
            grid.measure(MeasureSpec.makeMeasureSpec(px, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
        }
        val out = Triple(ExactHeight.of(card, card.measuredHeight), card.measuredHeight, under.top)
        grid.removeView(card)
        return out
    }

    @Test fun everyCardReportsGeckoViewsHeightAndTheRowUnderItFollows() {
        val wanted = JSONObject(javaClass.getResource("card-heights.json")!!.readText())
        val root = ParityFiles.committed
        val frame = ParityFrame.load().first { it.id == "s1" }
        val shared = ParityShared.load(root)
        val cases = ParityCase.loadAll(root).associateBy { it.id }
        val locale = Locale.getDefault()
        val off = ArrayList<String>()
        try {
            Locale.setDefault(Locale.US)
            RuntimeEnvironment.setQualifiers(frame.qualifiers)
            for (id in wanted.keys()) {
                val case = cases[id] ?: error("no corpus case $id")
                val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
                val render = ParityRenderer(activity, frame, root, shared).render(case, ParityReference.find(root, frame, case), drawBitmap = false)
                val card = render.slotViews.first()
                val byWidth = wanted.getJSONObject(id)
                for (css in byWidth.keys()) {
                    val ha = byWidth.getDouble(css)
                    val (exact, measured, top) = heights(activity, card, css.toInt(), ha)
                    if (!(Math.abs(exact - ha) <= 0.06) || top != Math.floor(ha + GAP + 0.5).toInt()) {
                        off += "$id w$css: HA $ha, exact ${"%.3f".format(exact)}, measured $measured, the row under it at $top"
                    }
                }
                activity.finish()
            }
        } finally {
            Locale.setDefault(locale)
        }
        assertEquals("${off.size} off:\n${off.joinToString("\n")}", emptyList<String>(), off)
    }

    /** What decides the height of a card in a slot is the slot, and HA's warning in a card's place is another card's. */
    @Test fun aCardSizedBySomethingElseReportsNone() {
        val root = ParityFiles.committed
        val frame = ParityFrame.load().first { it.id == "s1" }
        val cases = ParityCase.loadAll(root).associateBy { it.id }
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        for (id in listOf("picture-entity-rows-3", "statistics-graph-rows", "plant-status-missing")) {
            val case = cases.getValue(id)
            val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
            val card = ParityRenderer(activity, frame, root, ParityShared.load(root)).render(case, ParityReference.find(root, frame, case), drawBitmap = false).slotViews.first()
            assertTrue(id, heights(activity, card, 324, 0.0).first.isNaN())
        }
    }

    private companion object {
        const val GAP = 36
    }
}
