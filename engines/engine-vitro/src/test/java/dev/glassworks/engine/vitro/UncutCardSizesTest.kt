/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import dev.glassworks.engine.vitro.cards.EmptyStateCardView
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.dashboardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt

/** A card's own CSS sizes add up before they're rounded (#3493): cut one by one, each lost up to a px at 1.33x and 2.625x. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UncutCardSizesTest {
    private val page by lazy { dashboardContext(Robolectric.buildActivity(Activity::class.java).setup().get(), null) }
    private val dp get() = page.resources.displayMetrics.density

    private fun <V : View> V.at(widthCss: Float): V = apply {
        measure(View.MeasureSpec.makeMeasureSpec((widthCss * dp).roundToInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        layout(0, 0, measuredWidth, measuredHeight)
    }

    /** 32, a 64 px icon, 16, a 32 px line, 16, a 22.4 px line, 16, a 40 px button and 32. */
    private fun sizes() {
        val card = EmptyStateCardView(testContext(page), LovelaceParser.parseCard(JSONObject(
            """{"type": "empty-state", "content_only": true, "icon": "mdi:home", "title": "Welcome", "content": "Nothing here", "buttons": [{"text": "Edit"}]}""")))
        card.at(324f)
        assertEquals("$dp", 270.4f * dp, card.exactHeightPx - card.paddingTop - card.paddingBottom, 0.05f)
        assertEquals("$dp", 270.4f * dp, (card.height - card.paddingTop - card.paddingBottom).toFloat(), 1f)
    }

    @Test @Config(qualifiers = "mdpi") fun at1() = sizes()
    @Test @Config(qualifiers = "tvdpi") fun at133() = sizes()
    @Test @Config(qualifiers = "hdpi") fun at15() = sizes()
    @Test @Config(qualifiers = "xhdpi") fun at2() = sizes()
    @Test @Config(qualifiers = "420dpi") fun at2625() = sizes()
}
