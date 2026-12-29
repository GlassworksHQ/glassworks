/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.GeckoSnap
import dev.glassworks.engine.vitro.cards.WeatherCardView
import dev.glassworks.engine.vitro.cards.drawnBaseline
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** hui-weather-forecast-card's current temperature, including the unit that used to sit in the margin. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WeatherTemperatureTest {
    @Test @Config(qualifiers = "mdpi") fun atOne() = checkUnits()
    @Test @Config(qualifiers = "213dpi") fun atFourThirds() = checkUnits()
    @Test @Config(qualifiers = "hdpi") fun atOneAndAHalf() = checkUnits()
    @Test @Config(qualifiers = "xhdpi") fun atTwo() = checkUnits()
    @Test @Config(qualifiers = "xxhdpi") fun atThree() = checkUnits()

    private fun checkUnits() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val config = LovelaceParser.parseCard(JSONObject("""{"type":"weather-forecast","entity":"weather.home","show_forecast":false}"""))
            for (version in listOf("2026.10.0", "2026.11.0", "2026.12.0", "2027.1.0")) {
                for (label in listOf("°C", "°F", "°Ré")) {
                    val store = EntityStore()
                    store.putLocal(EntityState("weather.home", "sunny", mapOf("temperature" to 14.2, "temperature_unit" to label)))
                    val ctx = testContext(activity, store, session = testSession(store, haConfig = { JSONObject().put("version", version) }))
                    val card = WeatherCardView(ctx, config)
                    fun exact(dp: Int) = View.MeasureSpec.makeMeasureSpec(ctx.px(dp.toFloat()), View.MeasureSpec.EXACTLY)
                    fun text(v: View): List<TextView> = when (v) {
                        is TextView -> listOf(v)
                        is ViewGroup -> (0 until v.childCount).flatMap { text(v.getChildAt(it)) }
                        else -> emptyList()
                    }
                    val number = text(card).single { it.text.toString().trim() == "14.2" }
                    val unit = text(card).single { it.text.toString() == label }
                    fun right(v: View) = Rect(0, 0, v.width, v.height).also { card.offsetDescendantRectToMyCoords(v, it) }.right
                    fun lineTop(v: TextView): Int {
                        val line = GeckoSnap.au(v.textSize * 1.2f, ctx.dp)
                        val above = GeckoSnap.snap(GeckoSnap.baselineInLine(v.paint, line, ctx.dp), ctx.dp)
                        return GeckoSnap.topIn(v, card) + v.drawnBaseline - above
                    }
                    for (width in listOf(498, 324)) for (height in listOf(120, 248)) {
                        val case = "$version $label at $width × $height, density ${ctx.dp}"
                        card.measure(exact(width), exact(height))
                        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
                        val end = card.width - card.paddingRight - ctx.px(16f)
                        val reserved = if (version == "2027.1.0") unit.width else ctx.px(if (width < 375) 16f else 24f)
                        assertEquals(case, end - reserved, right(number))
                        assertEquals(case, right(number), right(unit) - unit.width)
                        assertEquals(case, ctx.dp.toDouble(), (lineTop(unit) - lineTop(number)).toDouble(), 1.5)
                    }
                }
            }
        }
    }
}
