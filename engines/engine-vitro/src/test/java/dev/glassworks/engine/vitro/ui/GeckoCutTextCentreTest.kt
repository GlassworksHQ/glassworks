/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.app.Activity
import android.app.Application
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MushroomInputNumberLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Tests for exact single-line centering ([GeckoTextCentre], [GeckoCutText.centreExactly], [GeckoWrapText], and
 * [MushroomInputNumberLayout], #3002, #3003).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class GeckoCutTextCentreTest {
    @Test fun aCentredLineWiderThanItsBoxKeepsAndroidsPlace() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val line = GeckoCutText(activity.get()).apply {
                layoutParams = ViewGroup.LayoutParams(90, 40)
                centreExactly = true
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setHorizontallyScrolling(false)
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
                cssTypeface = VitroFonts.typeface(activity.get(), 400, 14f)
                text = "The current temperature in the living room"
            }
            line.measure(MeasureSpec.makeMeasureSpec(90, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(40, MeasureSpec.EXACTLY))
            line.layout(0, 0, 90, 40)
            val au = GeckoTextCut.appUnitsPerDevPx(activity.get().resources.displayMetrics.density)
            val advance = GeckoTextCut.advances(line.text, line.paint, au).sum().toFloat() / au
            assertTrue("the text is wider than the box ($advance px in 90)", advance > 90f)
            assertEquals("a cut line isn't moved (its ellipsized line ${line.layout.getLineMax(0)} px in 90)", 0f, line.textOriginPx, 0f)
        }
    }

    @Test fun aShortCentredLineInAWideBoxMovesToGeckosCentre() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val ctx = activity.get()
            val dp = ctx.resources.displayMetrics.density
            val au = GeckoTextCut.appUnitsPerDevPx(dp)
            // Find an even box width and short text whose Android line extent is odd so Layout's even floor shifts right.
            val line = GeckoCutText(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(436, 40)
                centreExactly = true
                gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setHorizontallyScrolling(false)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, 21f)
                cssTypeface = VitroFonts.typeface(ctx, 400, 21f)
                text = "Playing"
                setCssLetterSpacing(0.4f / 12f)
            }
            line.measure(MeasureSpec.makeMeasureSpec(436, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(40, MeasureSpec.EXACTLY))
            line.layout(0, 0, 436, 40)
            val advance = GeckoTextCut.advances(line.text, line.paint, au).sum().toFloat() / au
            val spacing = line.paint.letterSpacing * line.textSize
            val extent = line.layout.getLineMax(0)
            val androidDraw = ((436 - (extent.toInt() and 1.inv())) shr 1) + spacing / 2f
            val geckoDraw = (436 - advance) / 2f
            assertEquals("shifted to Gecko's exact center", geckoDraw - androidDraw, line.textOriginPx, 0.001f)
            assertTrue("offset is nonzero for letter-spaced short text in wide box", kotlin.math.abs(line.textOriginPx) > 0.05f)

            // Disabling centreExactly resets the draw offset.
            line.centreExactly = false
            line.layout(0, 0, 436, 40)
            assertEquals(0f, line.textOriginPx, 0f)
        }
    }

    @Test fun geckoWrapTextCentresSingleLineExactlyAndSkipsWrapped() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val ctx = activity.get()
            val dp = ctx.resources.displayMetrics.density
            val au = GeckoTextCut.appUnitsPerDevPx(dp)
            val wrap = GeckoWrapText(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(436, 80)
                gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
                nowrap = true
                centerLines = true
                setTextSize(TypedValue.COMPLEX_UNIT_PX, 36f)
                cssTypeface = VitroFonts.typeface(ctx, 400, 36f)
                text = "Today"
            }
            wrap.measure(MeasureSpec.makeMeasureSpec(436, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(80, MeasureSpec.EXACTLY))
            wrap.layout(0, 0, 436, 80)
            val advance = GeckoTextCut.advances(wrap.layout.text, wrap.paint, au).sum().toFloat() / au
            val extent = wrap.layout.getLineMax(0)
            val expected = (436 - advance) / 2f - ((436 - (extent.toInt() and 1.inv())) shr 1).toFloat()
            assertEquals("single centered line uses Gecko exact center", expected, wrap.textOriginPx, 0.001f)

            // Multi-line wrapped text stays at 0f.
            wrap.nowrap = false
            wrap.preLine = true
            wrap.text = "Thursday\n12 November"
            wrap.measure(MeasureSpec.makeMeasureSpec(436, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(120, MeasureSpec.EXACTLY))
            wrap.layout(0, 0, 436, 120)
            assertEquals("multi-line text keeps Android's line placement", 0f, wrap.textOriginPx, 0f)
        }
    }

    @Test fun mushroomInputNumberCentresExactAdvanceWithoutHalfUpRounding() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val ctx = activity.get()
            val dp = ctx.resources.displayMetrics.density
            val au = GeckoTextCut.appUnitsPerDevPx(dp)
            val minus = View(ctx).apply { layoutParams = ViewGroup.LayoutParams(40, 40) }
            val value = TextView(ctx).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_PX, 21f)
                cssTypeface = VitroFonts.typeface(ctx, 700, 21f)
                includeFontPadding = false
                text = "22.0"
            }
            val plus = View(ctx).apply { layoutParams = ViewGroup.LayoutParams(40, 40) }
            // Use a container width that produces an even/odd box width where floorDiv rounds up.
            val row = MushroomInputNumberLayout(ctx, 20).apply {
                addView(minus)
                addView(value)
                addView(plus)
            }
            row.measure(MeasureSpec.makeMeasureSpec(370, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(63, MeasureSpec.EXACTLY))
            row.layout(0, 0, 370, 63)
            val advance = GeckoTextCut.advances(value.text, value.paint, au).sum().toFloat() / au
            val drawnCenter = value.left + value.translationX + advance / 2f
            assertEquals("value center matches pill center", 370f / 2f, drawnCenter, 0.001f)
        }
    }
}
