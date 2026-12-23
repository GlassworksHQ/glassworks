/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.View.MeasureSpec
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ConfirmView
import dev.glassworks.engine.vitro.cards.HaButton
import dev.glassworks.engine.vitro.cards.HaConfirmDialog
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The English dialog-confirm fixtures at 1.5× in GeckoView, relative to the panel (#2531). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1080dp-h720dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HaButtonGeometryTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun checkFooter(dark: Boolean, rtl: Boolean = false) {
        val info = activity.applicationInfo
        val flags = info.flags
        try {
            info.flags = flags or ApplicationInfo.FLAG_SUPPORTS_RTL
            checkLabels(dark, rtl)
        } finally {
            info.flags = flags
        }
    }

    private fun checkLabels(dark: Boolean, rtl: Boolean) {
        val ctx = testContext(activity, theme = testTheme(dark))
        val dialog = ConfirmView(ctx, HaConfirmDialog.Words("Confirm", "Continue?", "Cancel", "OK"), {}, {})
        val panel = dialog.panel
        panel.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        panel.measure(MeasureSpec.makeMeasureSpec(870, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(1080, MeasureSpec.AT_MOST))
        panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)
        val footer = dialog.footerChromeView
        val bitmap = Bitmap.createBitmap(footer.width, footer.height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(if (dark) Color.rgb(28, 28, 28) else Color.WHITE)
        footer.draw(Canvas(bitmap))
        fun ink(button: HaButton): IntRange {
            val mid = (button.top + button.bottom) / 2
            val background = bitmap.getPixel(button.left + 15, mid)
            val xs = (button.left + 16 until button.right - 16).filter { x ->
                (mid - 13 until mid + 13).any { y ->
                    val color = bitmap.getPixel(x, y)
                    (0..16 step 8).any { kotlin.math.abs((color shr it and 255) - (background shr it and 255)) > 100 }
                }
            }
            return xs.first()..xs.last()
        }
        assertEquals(if (rtl) 24 else 768, dialog.confirmButton.left)
        assertEquals(78, dialog.confirmButton.width)
        // The label boxes start at x=660.85 and 793.25. In RTL their mirrored starts are
        // x=144.75 and 49. The English text keeps its own direction inside each box.
        fun origin(button: HaButton): Float {
            val label = button.getChildAt(0) as TextView
            return button.left + label.x + label.layout.getPrimaryHorizontal(0)
        }
        assertEquals(if (rtl) 144.75f else 660.85f, origin(dialog.dismissButton), 0.05f)
        assertEquals(if (rtl) 49f else 793.25f, origin(dialog.confirmButton), 0.05f)
        val actual = listOf(ink(dialog.dismissButton), ink(dialog.confirmButton))
        if (rtl) {
            // Mirror the boxes, not the glyphs. Compare with the full English runs at those origins,
            // without a TextView clip that could hide the last column of the K.
            fun uncut(button: HaButton, x: Float): IntRange {
                val label = button.getChildAt(0) as TextView
                bitmap.eraseColor(if (button === dialog.confirmButton) Color.rgb(0, 154, 199) else Color.WHITE)
                Canvas(bitmap).drawText(label.text.toString(), x, (button.top + label.top + label.baseline).toFloat(), label.paint)
                return ink(button)
            }
            val ok = uncut(dialog.confirmButton, 49f)
            assertEquals(50..76, ok)
            assertEquals(listOf(uncut(dialog.dismissButton, 144.75f), ok), actual)
        } else {
            assertEquals(listOf(662..723, 794..820), actual)
        }
    }

    @Test fun rtlFooter() = checkFooter(false, rtl = true)
    @Test fun lightFooter() = checkFooter(false)
    @Test fun darkFooter() = checkFooter(true)

    /** "Stop talking" measures 112.01 px at 1.5x: Android's wrap-content label rounds it up to 113. */
    private fun stopTalking(icon: Boolean) = HaButton(testContext(activity, theme = testTheme(false)), accent = true).apply {
        setLabel("Stop talking")
        if (icon) setStartIcon("mdi:microphone")
    }

    /**
     * #2267 rounds the advance only for a pill with a start icon or spinner. A plain pill keeps its rounded-up label:
     * 25 + 113 + 25 px. (By the same GeckoView rule HA's would be 162; not measured on a device, so not changed here.)
     */
    @Test
    fun aPlainPillKeepsItsRoundedUpLabel() {
        val b = stopTalking(icon = false)
        b.measure(MeasureSpec.makeMeasureSpec(600, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(60, MeasureSpec.EXACTLY))
        assertEquals(163, b.measuredWidth)
    }

    /**
     * #2267: a pill its parent sizes exactly keeps that width, whatever its label's fraction, even when the width is
     * exactly its rounded-up content (13 + 42 + 113 + 25 px).
     */
    @Test
    fun anExactWidthStartIconPillKeepsItsWidth() {
        val b = stopTalking(icon = true)
        b.measure(MeasureSpec.makeMeasureSpec(193, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(60, MeasureSpec.EXACTLY))
        assertEquals(193, b.measuredWidth)
        // Content-sized, the same pill takes GeckoView's rounded width: 80 + 112.01.
        b.measure(MeasureSpec.makeMeasureSpec(600, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(60, MeasureSpec.EXACTLY))
        assertEquals(192, b.measuredWidth)
    }

    /** #2267: the exact advance is kept per label; a new label measures afresh. */
    @Test
    fun aStartIconPillMeasuresItsNewLabelAfresh() {
        val b = stopTalking(icon = true)
        fun width(text: String): Int {
            b.setLabel(text)
            b.measure(MeasureSpec.makeMeasureSpec(600, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(60, MeasureSpec.EXACTLY))
            return b.measuredWidth
        }
        assertEquals(195, width("Start talking"))
        assertEquals(192, width("Stop talking"))
        assertEquals(195, width("Start talking"))
    }

    /**
     * #2267: why the pill shapes its label once more. The laid-out line reports the rounded-up width, not the advance
     * GeckoView adds (113 against 112.01 for "Stop talking" at 1.5x), so it can't stand in for it.
     */
    @Test
    fun theLaidOutLineIsNotTheLabelsExactAdvance() {
        val b = stopTalking(icon = true)
        b.measure(MeasureSpec.makeMeasureSpec(600, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(60, MeasureSpec.EXACTLY))
        b.layout(0, 0, b.measuredWidth, b.measuredHeight)
        val label = (0 until b.childCount).map { b.getChildAt(it) }.filterIsInstance<android.widget.TextView>().single()
        val exact = android.text.Layout.getDesiredWidth(label.text, label.paint)
        val line = label.layout.getLineWidth(0)
        assertTrue("line $line, exact $exact", line - exact > .5f)
    }

    /**
     * #2267 (Codacy on #2883): the narrowed pill's label runs into the end padding by the fraction, and a ViewGroup
     * clips its children to the padding. No ink may be cut: drawn with and without that clip, the pill is the same,
     * and the label's last ink column ends inside the clip. Talk's labels with their icon and spinner, and Start.
     */
    @Test
    fun theNarrowedPillsLabelKeepsAllItsInk() {
        for ((text, spinner) in listOf("Stop talking" to false, "Stop talking" to true, "Start talking" to false)) {
            val b = HaButton(testContext(activity, theme = testTheme(false)), accent = true).apply {
                setLabel(text)
                if (spinner) setStartSpinner() else setStartIcon("mdi:microphone")
            }
            b.measure(MeasureSpec.makeMeasureSpec(600, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(60, MeasureSpec.EXACTLY))
            b.layout(0, 0, b.measuredWidth, b.measuredHeight)
            fun drawn(clip: Boolean): Bitmap {
                b.clipToPadding = clip
                return Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888).also { b.draw(Canvas(it)) }
            }
            val clipped = drawn(true)
            val whole = drawn(false)
            b.clipToPadding = true
            val case = "$text${if (spinner) " (spinner)" else ""}, ${b.width} px"
            val label = (0 until b.childCount).map { b.getChildAt(it) }.filterIsInstance<android.widget.TextView>().single()
            // The label's last ink column: where the label's own drawing differs from the pill without it.
            label.visibility = View.INVISIBLE
            val bare = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888).also { b.draw(Canvas(it)) }
            label.visibility = View.VISIBLE
            val inkColumns = (0 until b.width).filter { x -> (0 until b.height).any { y -> whole.getPixel(x, y) != bare.getPixel(x, y) } }
            val lastInk = inkColumns.last()
            val clipEdge = b.width - b.paddingRight
            println("INK $case: label ${label.left}..${label.right}, last ink column $lastInk, clip edge $clipEdge")
            assertTrue("$case: last ink column $lastInk inside the clip at $clipEdge", lastInk < clipEdge)
            assertTrue("$case: drawn the same with and without the padding clip", clipped.sameAs(whole))
        }
    }

    @Test
    fun aStartIconTakesTheSizeItsSlotIsGiven() {
        fun parts(size: Float?): Pair<Int, Int> {
            val b = HaButton(testContext(activity), accent = false, small = true)
            b.setLabel("Configure")
            if (size == null) b.setStartIcon("mdi:cog-outline") else b.setStartIcon("mdi:cog-outline", size)
            val kids = (0 until b.childCount).map(b::getChildAt)
            val icon = kids.filterIsInstance<MdiIconView>().single()
            val label = kids.filterIsInstance<TextView>().single { it.text.toString() == "Configure" }
            assertEquals(icon.layoutParams.width, icon.layoutParams.height)
            return icon.layoutParams.width to (label.layoutParams as FrameLayout.LayoutParams).marginStart
        }
        // ha-icon's 24 px by default; a `--mdc-icon-size` of 18 px (#2908) is an 18 px slot, the label 4 px after it. At 1.5x.
        assertEquals(36 to 42, parts(null))
        assertEquals(27 to 33, parts(18f))
    }

    /**
     * #2880: Talk's Stop pill turns from its microphone to the connecting spinner (and back) after it is laid out. It
     * must then place its label and take its width as a pill built that way does: the device run's connecting pill
     * kept the microphone's 28 px slot for the 16 px spinner, 12 px too wide.
     */
    @Test
    fun aLaidOutPillThatChangesItsStartSlotLaysOutAsANewOne() {
        val root = FrameLayout(activity)
        activity.setContentView(root)
        fun pill(spinner: Boolean) = HaButton(testContext(activity, theme = testTheme(false)), accent = true).apply {
            setLabel("Stop talking")
            if (spinner) setStartSpinner() else setStartIcon("mdi:microphone")
        }
        fun attached(b: HaButton) = b.also {
            root.addView(it, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, 60))
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
        }
        fun geometry(b: HaButton): Pair<Int, Int> {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            val label = (0 until b.childCount).map(b::getChildAt).filterIsInstance<TextView>().single { it.text.toString() == "Stop talking" }
            return b.width to label.left
        }
        val connecting = geometry(attached(pill(spinner = true)))
        val on = geometry(attached(pill(spinner = false)))
        val turning = attached(pill(spinner = false))
        turning.setStartSpinner()
        assertEquals("microphone, then spinner", connecting, geometry(turning))
        turning.setStartIcon("mdi:microphone")
        assertEquals("spinner, then microphone", on, geometry(turning))
    }

    /**
     * #2880: setStartIcon also centers the loading spinner on the whole pill (its margin evens out the start slot's
     * padding). A pill laid out plain that gains its icon later must, loading, put that spinner where a pill built
     * with its icon does.
     */
    @Test
    fun aLaidOutPlainPillThatGainsAStartIconCentersItsLoadingSpinnerAsANewOne() {
        val root = FrameLayout(activity)
        activity.setContentView(root)
        fun pill() = HaButton(testContext(activity, theme = testTheme(false)), accent = true).apply { setLabel("Stop talking") }
        fun attached(b: HaButton) = b.also {
            root.addView(it, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, 60))
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
        }
        fun loadingSpinnerLeft(b: HaButton): Int {
            b.setState(enabled = true, loading = true)
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            return (0 until b.childCount).map(b::getChildAt)
                .filterIsInstance<dev.glassworks.engine.vitro.cards.HaSpinner>().single { it.visibility == View.VISIBLE }.left
        }
        val built = loadingSpinnerLeft(attached(pill().apply { setStartIcon("mdi:microphone") }))
        val gained = attached(pill())
        gained.setStartIcon("mdi:microphone")
        assertEquals(built, loadingSpinnerLeft(gained))
    }
}
