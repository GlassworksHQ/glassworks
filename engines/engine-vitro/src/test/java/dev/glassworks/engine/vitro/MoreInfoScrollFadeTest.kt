/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Insets
import android.os.Looper
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ScrollView
import dev.glassworks.engine.vitro.cards.AnimatorScale
import dev.glassworks.engine.vitro.cards.ConfirmView
import dev.glassworks.engine.vitro.cards.HaConfirmDialog
import dev.glassworks.engine.vitro.cards.HaDialogView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/** ScrollableFadeMixin in ha-dialog and ha-bottom-sheet, at 1.5 device pixels per CSS pixel. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MoreInfoScrollFadeTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    /** Keep the dialog's scroller and give it plain content and an exact 96 px viewport. */
    private fun body(dark: Boolean = false, vars: Map<String, String> = emptyMap()): ScrollView {
        val ctx = testContext(activity, theme = testTheme(dark).copy(vars = vars))
        return plainBody(MoreInfoSheet(ctx) {}.surface as ViewGroup)
    }

    private fun plainBody(panel: ViewGroup): ScrollView {
        val scroll = panel.getChildAt(1) as ScrollView
        panel.removeView(scroll)
        scroll.removeAllViews()
        scroll.addView(View(activity).apply { minimumHeight = 200 })
        FrameLayout(activity).addView(scroll, FrameLayout.LayoutParams(96, 96))
        return scroll
    }

    private fun draw(scroll: ScrollView): Bitmap {
        val parent = scroll.parent as FrameLayout
        val exact = MeasureSpec.makeMeasureSpec(96, MeasureSpec.EXACTLY)
        parent.measure(exact, exact)
        parent.layout(0, 0, 96, 96)
        return Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).also {
            it.eraseColor(Color.WHITE)
            parent.draw(Canvas(it))
        }
    }

    private fun Bitmap.shade(y: Int) = 255 - Color.red(getPixel(40, y))

    @Test fun plainAndConfirmationDialogsAlsoFadeTheBody() {
        val ctx = testContext(activity, theme = testTheme(false))
        val words = HaConfirmDialog.Words("Confirm", "Switch off?", "Cancel", "OK")
        val confirmation = ConfirmView(ctx, words, {}, {})
        val plain = object : HaDialogView(ctx, "Details", 580f, {}) {
            init { fill(null) {} }
        }
        for (panel in listOf(plain.panel, confirmation.panel)) {
            val scroll = plainBody(panel)
            assertTrue(draw(scroll).shade(95) in 18..20)
            scroll.scrollTo(0, 6)
            assertEquals(0, draw(scroll).shade(0))
            scroll.scrollTo(0, 7)
            assertTrue(draw(scroll).shade(0) in 18..20)
            scroll.scrollTo(0, 104)
            assertEquals(0, draw(scroll).shade(95))
        }
    }

    @Test fun moreInfoNeedsTwentyFourCssPixelsAboveButOnlyFourBelow() {
        for (dark in listOf(false, true)) {
            val scroll = body(dark)
            val start = draw(scroll)
            assertEquals(0, start.shade(0))
            assertTrue(start.shade(95) in 18..20)
            assertTrue(start.shade(89) in 8..10)
            assertEquals(0, start.shade(83))
            scroll.scrollTo(0, 36)
            assertEquals(0, draw(scroll).shade(0))
            scroll.scrollTo(0, 37)
            val middle = draw(scroll)
            assertEquals(start.shade(95), middle.shade(0))
            assertEquals(start.shade(95), middle.shade(95))
            scroll.scrollTo(0, 97)
            assertTrue(draw(scroll).shade(95) > 0)
            scroll.scrollTo(0, 98)
            assertEquals(0, draw(scroll).shade(95))
            // With only 12 CSS px of overflow, the bottom fade can appear but the top one never can.
            scroll.scrollTo(0, 0)
            scroll.getChildAt(0).minimumHeight = 114
            assertTrue(draw(scroll).shade(95) in 18..20)
            scroll.scrollTo(0, 18)
            assertEquals(0, draw(scroll).shade(0))
            scroll.getChildAt(0).minimumHeight = 80
            val short = draw(scroll)
            assertEquals(0, short.shade(0) + short.shade(95))
        }
    }

    @Test fun bottomFadeTracksContentHeightWithoutAScrollOrWindowResize() {
        val scroll = body()
        val content = scroll.getChildAt(0)
        for (height in listOf(80, 200, 80)) {
            content.minimumHeight = height
            val image = draw(scroll)
            assertEquals(0, scroll.scrollY)
            assertEquals(96, scroll.height)
            assertEquals(height > 96, image.shade(95) > 0)
        }
    }

    @Test fun themeAndBottomSafeAreaChangeTheFade() {
        val scroll = body(vars = mapOf("ha-space-2" to "4px", "ha-color-shadow-scrollable-fade" to "#ff0000"))
        val start = draw(scroll)
        assertTrue(Color.green(start.getPixel(40, 95)) < 30)
        assertEquals(Color.WHITE, start.getPixel(40, 89))
        scroll.dispatchApplyWindowInsets(WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars(), Insets.of(0, 0, 0, 20)).build())
        scroll.scrollTo(0, 77)
        assertTrue(Color.green(draw(scroll).getPixel(40, 95)) < 30)
        scroll.scrollTo(0, 78)
        assertEquals(Color.WHITE, draw(scroll).getPixel(40, 95))
    }

    @Test fun reducedMotionSnapsAndScrollingWithinTheSameEdgesDoesNotReadSettings() {
        val scroll = body()
        activity.setContentView(scroll.parent as FrameLayout)
        val previous = AnimatorScale.reader
        var reads = 0
        try {
            AnimatorScale.reader = { reads++; 0f }
            assertTrue(draw(scroll).shade(95) in 18..20)
            scroll.scrollTo(0, 37)
            assertTrue(draw(scroll).shade(0) in 18..20)
            val before = reads
            for (y in 38..60) {
                scroll.scrollTo(0, y)
                draw(scroll)
            }
            assertEquals(before, reads)
        } finally {
            AnimatorScale.reader = previous
        }
    }

    @Test fun aThresholdCrossingFadesInAndOutOver180ms() {
        val scroll = body()
        activity.setContentView(scroll.parent as FrameLayout)
        val main = shadowOf(Looper.getMainLooper())
        main.idleFor(Duration.ofMillis(250))
        draw(scroll)
        scroll.scrollTo(0, 40)
        assertEquals(0, draw(scroll).shade(0))
        main.idleFor(Duration.ofMillis(90))
        assertTrue(draw(scroll).shade(0) in 7..12)
        main.idleFor(Duration.ofMillis(90))
        assertTrue(draw(scroll).shade(0) in 18..20)
        scroll.scrollTo(0, 0)
        assertTrue(draw(scroll).shade(0) in 18..20)
        main.idleFor(Duration.ofMillis(180))
        assertEquals(0, draw(scroll).shade(0))
    }
}
