/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.GraphWork
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.HaGridLayout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * A card whose exact top changes by a fraction of a px, as a card above it grows, ends as one drawn there from the start,
 * whether it asks for a layout of its own in the same pass or not (#3501's device run). A list's items kept the lines of
 * the last fraction, and a player that updated in the same pass lost its exact height, and the rows under it half a px.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NewFractionTest {
    private val root = ParityFiles.committed
    private val frame = ParityFrame.load().first { it.id == "s1" }

    @Test fun glances() = same("glance-stack-fractional-heights")
    @Test fun lists() = same("rtl-he-markdown-list", "markdown-basic", "markdown-list-cell")
    @Test fun players() = same("t-media-control-state-playing-to-paused", "t-media-control-available-to-unavailable", "mini-media-player-muted")
    @Test fun graphsAndTiles() = same("history-graph-legend-more", "s-logbook-title-living-room", "s-logbook-base", "s-statistics-graph-base", "tile-vertical-in-stack", "vertical-stack-title")

    private fun same(vararg ids: String) {
        val off = ArrayList<String>()
        for (id in ids.filter { root.resolve("corpus/$it.json").isFile }) for (asks in listOf(false, true)) {
            val want = draw(id, asks = false, listOf(100.4f))
            val got = draw(id, asks, listOf(100f, 99.7f, 100.4f))
            if (want != got) off += "$id${if (asks) ", which asks too" else ""}\n--- there from the start\n$want\n--- moved there\n$got"
        }
        assertEquals(off.joinToString("\n\n"), 0, off.size)
    }

    /** [id]'s card under one of each of [heights] in turn, as it ends: its views, and the exact height of the grid. */
    private fun draw(id: String, asks: Boolean, heights: List<Float>): String {
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        val case = ParityCase.parse(id, JSONObject(root.resolve("corpus/$id.json").readText()))
        return Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val card = ParityRenderer(activity, frame, root, ParityShared.load(root)).render(case, ParityReference.find(root, frame, case), drawBitmap = false, probeDisabledTaps = false).slotViews.first()
            (card.parent as ViewGroup).removeView(card)
            val above = object : View(activity), ExactHeight {
                override var exactHeightPx = heights.first()
                override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), 100)
            }
            val grid = HaGridLayout(activity, 1, 0, 0, stretch = true)
            grid.addView(above, HaGridLayout.LayoutParams(1))
            grid.addView(card, HaGridLayout.LayoutParams(1))
            fun pass() {
                grid.measure(MeasureSpec.makeMeasureSpec(747, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                grid.layout(0, 0, 747, grid.measuredHeight)
            }
            // At its new width first: a graph samples its history again for it.
            repeat(3) {
                pass()
                do ShadowLooper.idleMainLooper() while (GraphWork.pending.get() > 0)
            }
            for (h in heights) {
                above.exactHeightPx = h
                above.requestLayout()
                if (asks) card.requestLayout()
                pass()
            }
            "grid ${grid.exactHeightPx}\n" + ParityViews.all(card).joinToString("\n") { v ->
                "${v.javaClass.simpleName} ${v.left},${v.top} ${v.width}x${v.height} ${v.translationY} ${(v as? TextView)?.baseline ?: ""}${if (v.isShown) "" else " hidden"}"
            }
        }
    }
}
