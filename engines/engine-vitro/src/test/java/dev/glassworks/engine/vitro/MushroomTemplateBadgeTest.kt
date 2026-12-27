/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MushroomTemplateBadgeTest {
    @After fun english() = HaLocale.set(FrontendLocale(), notify = false)

    @Test fun digitsOnTheTileBadge() {
        // From the top of ha-tile-icon, Mushroom 5's span starts at 3 CSS px with 16 px line height.
        // GeckoView centers the 0.8rem bold font's whole-pixel ascent and descent on that line.
        val baselines = mapOf(
            213 to 20, 240 to 22, 160 to 15, 280 to 26, 320 to 30,
            360 to 33, 420 to 39, 480 to 45, 520 to 48, 560 to 52,
        )
        for ((dpi, expected) in baselines) {
            RuntimeEnvironment.setQualifiers("+${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                for (dark in listOf(false, true)) for (language in listOf("en", "he")) {
                    HaLocale.set(FrontendLocale(language = language), notify = false)
                    val ctx = testContext(controller.get(), theme = ThemeResolver.resolve(ThemeCatalog(), dark))
                    checkBadge(ctx, dpi, "2", expected)
                    checkBadge(ctx, dpi, "22", expected)
                }
            }
        }
    }

    private fun checkBadge(ctx: VitroCardContext, dpi: Int, digits: String, expected: Int) {
        val config = LovelaceParser.parseCard(JSONObject("""{
            "type":"custom:mushroom-template-card", "icon":"mdi:mailbox", "primary":"Mail",
            "secondary":"Letters waiting", "badge_text":"$digits", "badge_color":"red"
        }"""))
        val card = TileCardView(ctx, config)
        ShadowLooper.idleMainLooper()
        val badge = card.mushroom!!.badge
        val label = (0 until badge.childCount).map { badge.getChildAt(it) }.filterIsInstance<TextView>().single()
        val widths = if (dpi == 213 || dpi == 240) listOf(150, 324, 498, 672) else listOf(324)
        for (width in widths) {
            val px = ctx.px(width.toFloat())
            card.measure(MeasureSpec.makeMeasureSpec(px, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            card.layout(0, 0, px, card.measuredHeight)
            val case = "$dpi dpi, dark=${ctx.theme.dark}, $digits, width=$width"
            assertEquals(case, View.VISIBLE, badge.visibility)
            assertEquals(case, digits, label.text.toString())
            assertEquals(case, Math.round(3f * ctx.dp), badge.top)
            assertEquals(case, expected, badge.top + label.top + label.baseline)
        }
    }
}
