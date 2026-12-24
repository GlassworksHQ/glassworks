/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CalendarCardView
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt

/**
 * The narrow month's "+N" link on its line as GeckoView sets it: the line's top unrounded, the baseline snapped. The
 * numbers are the device run's at 1.5x (2026-12-02, `s-calendar-base` at w324 and w498): HA's link lines start
 * 309.43, 369.35 and 430.45 device px into the card, and their text sits on rows 324, 384 and 445.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CalendarMoreLinkTest {
    /** The card's narrow link: 11 px Roboto (16.5 device px at 1.5x), centered in its 12 px line (18 device px). */
    private fun link(): TextView = TextView(RuntimeEnvironment.getApplication()).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 16.5f)
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        includeFontPadding = false
        gravity = Gravity.CENTER
        text = "+1"
        measure(View.MeasureSpec.makeMeasureSpec(90, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(18, View.MeasureSpec.EXACTLY))
    }

    private fun baselineAt(lineTop: Float): Int = link().let { CalendarCardView.moreLinkTop(it, lineTop, 18f) + it.baseline }

    @Test
    fun theLinksBaselineLandsOnTheRowGeckoViewSnapsItTo() {
        assertEquals(324, baselineAt(309.43f))
        assertEquals(384, baselineAt(369.35f))
        assertEquals(445, baselineAt(430.45f))
    }

    @Test
    fun aTopPastAHalfPixelStaysOnHasRow() {
        // Vitro's own line tops sit a fraction of a pixel under HA's, past the half pixel: rounding the top first put
        // the text a row lower (310 + 15), where the baseline's own rounding keeps HA's row.
        val tv = link()
        assertEquals(325, 309.55f.roundToInt() + tv.baseline)
        assertEquals(324, baselineAt(309.55f))
    }

    /** A day number: 12 px Roboto (18 device px), centered, in its 25.2 px box (3 px of padding over a 19.2 px line). */
    private fun number(): TextView = TextView(RuntimeEnvironment.getApplication()).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 18f)
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        includeFontPadding = false
        gravity = Gravity.CENTER
        text = "18"
        measure(View.MeasureSpec.makeMeasureSpec(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(38, View.MeasureSpec.EXACTLY))
    }

    @Test
    fun aDayNumbersBaselineIsItsWeeksTopPlusGeckoViewsSplit() {
        // The device run's web probe (2026-12-02, `s-calendar-base` at w324): weeks at 245.425, 306.55 and 428.775 device
        // px, their numbers' boxes at 260.82, 321.95 and 444.18, so baselines (17 px over the box's bottom) at 277.82,
        // 338.95 and 461.18: the week's top, 5 + 3 px, then 17 + (28.8 - 22) / 2 = 20.4.
        fun at(weekTop: Float) = number().let { CalendarCardView.moreLinkTop(it, weekTop + 12f, 28.8f) + it.baseline }
        assertEquals(278, at(245.425f))
        assertEquals(339, at(306.55f))
        assertEquals(461, at(428.775f))
    }
}
