/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.text.Layout
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.HaSwitchView
import dev.glassworks.engine.vitro.cards.MmpWord
import dev.glassworks.engine.vitro.ui.GeckoTextCentre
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
import kotlin.math.abs

/**
 * mini-media-player's speaker switches and button words on the px GeckoView draws them on at 1.5x. Every number is HA's
 * own, read from its page in the device run, in device px from the card's top left corner.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MmpPlacesTest {
    private val root = ParityFiles.committed
    private val frame = ParityFrame.load().first { it.id == "s1" }

    @Test fun aSwitchsTrackAndThumbAreEachOnTheirOwnNearestPx() {
        // The exact tops of the tracks: each thumb is 4.5 px further down, so 4 or 5 whole px.
        for ((id, width, tops) in listOf(
            Triple("mini-media-player-speakers-master", 672, listOf(233.2, 294.4, 355.6, 416.8)),
            Triple("mini-media-player-speakers-master", 324, listOf(330.4, 391.6, 452.8, 514.0)),
            Triple("mini-media-player-all-parts", 672, listOf(503.93, 574.5, 645.07, 715.65)),
            Triple("mini-media-player-all-parts", 324, listOf(656.58, 727.15, 797.72, 868.3)),
        )) draw(id, width) { card ->
            val got = ParityViews.all(card).filterIsInstance<HaSwitchView>().filter { it.isShown }.map { val y = place(it, card).second; y to y + thumbTop(it) }.toList()
            assertEquals("$id at $width", tops.map { Math.round(it).toInt() to Math.round(it + 4.5).toInt() }, got)
        }
    }

    @Test fun aButtonsWordsStartWhereThePageCentersThem() {
        for ((id, width, starts) in listOf(
            // Wider than their buttons in a 150 px card, where HA's number is the first letter's that shows ([hidden] before it).
            Triple("mini-media-player-speakers-master", 150, listOf("LEAVE" to 38.60, "UNGROUP" to 92.30, "GROUP ALL" to 146.62)),
            Triple("mini-media-player-speakers-master", 324, listOf("LEAVE" to 70.70, "UNGROUP" to 194.15, "GROUP ALL" to 349.80)),
            Triple("mini-media-player-all-parts", 150, listOf("Send" to 342.57, "LEAVE" to 34.68, "UNGROUP" to 88.22, "GROUP ALL" to 142.57)),
            Triple("mini-media-player-all-parts", 324, listOf("Send" to 375.90, "LEAVE" to 64.50, "UNGROUP" to 184.38, "GROUP ALL" to 342.87)),
        )) draw(id, width) { card ->
            val hidden = if (width == 150) mapOf("LEAVE" to "L", "UNGROUP" to "UN", "GROUP ALL" to "G") else emptyMap()
            val words = ParityViews.all(card).filterIsInstance<MmpWord>().filter { it.isShown }
            for ((said, x) in starts) {
                val w = words.first { it.text.toString() == said }
                val l = w.layout
                val at = (0 until l.lineCount).maxByOrNull { l.getLineMax(it) }!!
                val got = place(w, card).first + GeckoTextCentre.androidCentredLeft(l, l.width, w.paint, at) + w.textShiftPx + Layout.getDesiredWidth(hidden[said].orEmpty(), w.paint)
                assertEquals("'$said' in $id at $width", x, got.toDouble(), 0.15)
            }
        }
    }

    /** The thumb's first row, px from the switch's top: down its middle, the first px of the thumb's own color. */
    private fun thumbTop(v: HaSwitchView): Int {
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        val x = if (v.isOn) v.width - 18 else 18
        fun light(y: Int) = b.getPixel(x, y).let { Color.red(it) + Color.green(it) + Color.blue(it) }
        val middle = light(v.height / 2)
        return (2 until v.height).first { abs(light(it) - middle) < 60 }
    }

    private fun place(v: View, card: View): Pair<Int, Int> =
        generateSequence(v) { it.parent as? View }.takeWhile { it !== card }.fold(0 to 0) { (x, y), at -> x + at.left to y + at.top }

    /** [id]'s card [css] px wide at a whole px of the page. */
    private fun draw(id: String, css: Int, test: (View) -> Unit) {
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        val case = ParityCase.parse(id, JSONObject(root.resolve("corpus/$id.json").readText()))
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val card = ParityRenderer(activity, frame, root, ParityShared.load(root)).render(case, ParityReference.find(root, frame, case), drawBitmap = false).slotViews.first()
            (card.parent as? ViewGroup)?.removeView(card)
            activity.setContentView(FrameLayout(activity).apply { addView(card, FrameLayout.LayoutParams(css * 3 / 2, FrameLayout.LayoutParams.WRAP_CONTENT)) })
            repeat(3) { ShadowLooper.idleMainLooper() }
            test(card)
        }
    }
}
