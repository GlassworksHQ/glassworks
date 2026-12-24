/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ClockWeatherCardView
import dev.glassworks.engine.vitro.cards.HaButton
import dev.glassworks.engine.vitro.cards.HeadingCardView
import dev.glassworks.engine.vitro.cards.WeatherCardView
import dev.glassworks.engine.vitro.cards.cssBlockText
import dev.glassworks.engine.vitro.cards.cssText
import dev.glassworks.engine.vitro.cards.lineBox
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.ForecastDay
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.INK_FREE
import dev.glassworks.engine.vitro.ui.InkText
import dev.glassworks.engine.vitro.ui.ShowsInkPastLine
import dev.glassworks.engine.vitro.ui.showInkPast
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** A text on a line shorter than its font keeps the tails of its letters, as far as CSS shows them (#4002, #4003). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InkPastLineTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** The last row with ink of [text] drawn in a taller box that doesn't clip, from the text's own top. */
    private fun inkBottom(text: TextView, heightPx: Int? = null): Int {
        val host = FrameLayout(activity).apply { clipChildren = false }
        host.addView(text, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, heightPx ?: ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = 20 })
        host.measure(MeasureSpec.makeMeasureSpec(300, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(120, MeasureSpec.EXACTLY))
        host.layout(0, 0, 300, 120)
        val b = Bitmap.createBitmap(300, 120, Bitmap.Config.ARGB_8888)
        host.draw(Canvas(b))
        host.removeAllViews()
        return (0 until 120).last { y -> (0 until 300).any { x -> Color.alpha(b.getPixel(x, y)) > 40 } } - 20
    }

    private fun texts(): List<TextView> {
        val ctx = testContext(activity)
        return listOf(
            cssText(ctx, 14f, Color.WHITE),
            cssBlockText(ctx, 14f, Color.WHITE),
            InkText(activity).apply { textSize = 14f; includeFontPadding = false; setTextColor(Color.WHITE) },
        ).onEach { it.text = "gypsy"; lineBox(ctx, it, 14f, 1f) }
    }

    @Test
    fun aTightLineKeepsItsTails() {
        texts().forEach { t ->
            val name = t.javaClass.simpleName
            assertEquals("$name is cut at its 21 px line", 20, inkBottom(t))
            t.showInkPast(1)
            assertEquals("$name shows 1 px past its line", 21, inkBottom(t))
            t.showInkPast(INK_FREE)
            val whole = inkBottom(t)
            assertTrue("$name shows its tails whole: $whole", whole > 21)
            assertEquals("$name keeps its height", 21, t.height)
            // A see-through text that asks for a layer of its own is cut at the view.
            assertFalse("$name draws without a layer when it's see-through", t.hasOverlappingRendering())
        }
    }

    @Test
    fun aTallerBoxPlacesTheTextWhereTextViewDoes() {
        for (g in listOf(Gravity.TOP, Gravity.CENTER_VERTICAL, Gravity.BOTTOM)) texts().forEach { t ->
            t.gravity = g
            val before = inkBottom(t, 50)
            t.showInkPast(INK_FREE)
            val expected = if (g == Gravity.BOTTOM) before + (inkBottom(t) - 20) else before
            assertEquals("${t.javaClass.simpleName} gravity $g", expected, inkBottom(t, 50))
        }
    }

    /** Around its texts, [card] drawn as it is and with nothing clipping in it is the same, and some letters hang out of a line. */
    private fun keepsTails(card: View, widthPx: Int, vararg words: String) {
        val host = FrameLayout(activity)
        activity.setContentView(host)
        host.addView(card, FrameLayout.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        repeat(3) { ShadowLooper.idleMainLooper() }
        val inCard = IntArray(2).also(card::getLocationInWindow)
        /** What's drawn from 4 px over each of these texts to 4 px under it. */
        fun picture(texts: List<View>): List<List<Int>> {
            val b = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888).also { card.draw(Canvas(it)) }
            return texts.map { t ->
                val at = IntArray(2).also(t::getLocationInWindow)
                val (x, y) = at[0] - inCard[0] to at[1] - inCard[1]
                (maxOf(y - 4, 0) until minOf(y + t.height + 4, b.height)).flatMap { row ->
                    (maxOf(x, 0) until minOf(x + t.width, b.width)).map { b.getPixel(it, row) }
                }
            }
        }
        val open = all(card).filterIsInstance<TextView>().filter { (it as? ShowsInkPastLine)?.inkPast ?: 0 > 0 }
        for (w in words) assertTrue("\"$w\" shows past its line, among ${open.map { it.text.toString() }}", open.any { it.text.toString() == w })
        val asItIs = picture(open)
        all(card).filterIsInstance<ViewGroup>().forEach { it.clipChildren = false; it.clipToPadding = false }
        val whole = picture(open)
        val cut = open.indices.filter { asItIs[it] != whole[it] }.map { open[it].text.toString() }
        assertEquals("texts a view around them cuts", emptyList<String>(), cut)
        open.forEach { it.showInkPast(0) }
        assertTrue("no letter hangs out of its line: the case checks nothing", whole != picture(open))
    }

    @Test
    fun aWrappingButtonShowsItsPadding() {
        val button = HaButton(testContext(activity), accent = false, wraps = true).apply { setLabel("Go away, puppy") }
        keepsTails(button, 300, "Go away, puppy")
        assertEquals("ha-button's `.label` pads its lines by 4 px", 6, (HaButton(testContext(activity), accent = false, wraps = true).apply { setLabel("g") }.labelView as ShowsInkPastLine).inkPast)
    }

    private fun forecast() = JSONArray().apply {
        for (d in 12..14) for (day in listOf(true, false)) put(
            JSONObject().put("datetime", "2026-11-${d}T${if (day) "12" else "23"}:00:00+00:00").put("condition", "rainy").put("is_daytime", day)
                .put("temperature", 14.0).put("templow", 8.0).put("precipitation_probability", 40),
        )
    }

    private fun weather(features: Int) = EntityStore().apply {
        putLocal(EntityState("weather.home", "partlycloudy", mapOf("temperature" to 12.2, "temperature_unit" to "°C", "supported_features" to features, "friendly_name" to "Home")))
    }

    private fun context(store: EntityStore) = testContext(activity, session = testSession(
        store = store, now = { 1794499680000L },
        subscribeForecast = { _, _, onForecast -> onForecast(forecast().let { a -> List(a.length()) { ForecastDay.parse(a.getJSONObject(it)) } }); ({}) },
        subscribeWs = { _, onEvent, _ -> onEvent(JSONObject().put("forecast", forecast())); ({}) },
    ))

    @Test
    fun theClockCardKeepsItsTails() {
        val ctx = context(weather(3))
        val sections = JSONObject().put("header", JSONObject().put("animated_icons", false)).put("forecast_strip", JSONObject().put("type", "daily").put("count", 3))
        val raw = JSONObject().put("type", "custom:clock-weather-card").put("entity", "weather.home").put("sections", sections)
        keepsTails(ClockWeatherCardView(ctx, LovelaceParser.parseCard(raw)), 516, "Partly cloudy", "Today")
    }

    @Test
    fun theForecastKeepsItsTails() {
        val ctx = context(weather(4))
        val raw = JSONObject().put("type", "weather-forecast").put("entity", "weather.home").put("forecast_type", "twice_daily")
        keepsTails(WeatherCardView(ctx, LovelaceParser.parseCard(raw)), 750, "Day", "Night")
    }

    @Test
    fun aHeadingButtonKeepsItsTails() {
        val raw = JSONObject("""{"type":"heading","heading":"Hall","badges":[{"type":"button","text":"Goodbye, puppy"}]}""")
        keepsTails(HeadingCardView(testContext(activity), LovelaceParser.parseCard(raw)), 516, "Goodbye, puppy")
    }
}
