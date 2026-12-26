/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.view.View.MeasureSpec
import dev.glassworks.engine.vitro.cards.LayoutCardView
import dev.glassworks.engine.vitro.model.HaCardSize
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.EmptyCardView
import dev.glassworks.engine.vitro.ui.GapCardView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** layout-card 2.4.7's `gap-card` and `layout-break` where no layout-card reads them (#3814). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class GapCardTest {
    private fun parse(json: String) = LovelaceParser.parseCard(JSONObject(json))

    @Test fun aGapIsAsTallAsItSays() {
        // 25 CSS px on a phone, rounded and not cut.
        val gap = GapCardView(RuntimeEnvironment.getApplication(), 25 * 2.625f)
        for (spec in listOf(MeasureSpec.UNSPECIFIED, MeasureSpec.makeMeasureSpec(300, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(300, MeasureSpec.EXACTLY))) {
            gap.measure(MeasureSpec.makeMeasureSpec(200, MeasureSpec.EXACTLY), spec)
            assertEquals(200, gap.measuredWidth)
            assertEquals(66, gap.measuredHeight)
        }
    }

    @Test fun itsSizeInMasonry() {
        fun size(options: String) = HaCardSize.of(parse("""{"type": "custom:gap-card"$options}"""))
        assertEquals("50 px", 1.0, size(""), 0.0)
        assertEquals("a size for each 50 px", 3.0, size(""", "height": 101"""), 0.0)
        assertEquals("its own size", 7.0, size(""", "height": 101, "size": 7"""), 0.0)
        assertEquals("a break takes none", 0.0, HaCardSize.of(parse("""{"type": "custom:layout-break"}""")), 0.0)
    }

    /** `display: none` takes no cell. */
    @Test fun aBreakTakesNoCellOfALayoutCardsGrid() {
        val card = parse("""{"type": "custom:layout-card", "layout_type": "grid", "layout": {"grid-template-columns": "1fr 1fr"},
            "cards": [{"type": "custom:gap-card"}, {"type": "custom:layout-break"}, {"type": "custom:gap-card"}]}""")
        val ctx = testContext(RuntimeEnvironment.getApplication())
        val view = LayoutCardView(ctx, card, { EmptyCardView(ctx.context) }, widthDp = 400)
        assertEquals("both gaps in one row", 1, view.tracks.size)
    }
}
