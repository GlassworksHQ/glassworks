/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ClockWeatherCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * clock-weather-card mirrors its header, temperature row (keeping "12°C" in order), date row, and forecast list in a
 * right-to-left HA language on a panel without `supportsRtl` (#3112). In English it stays left to right.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class ClockWeatherRtlTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    @After fun english() = HaLocale.set(FrontendLocale(), notify = false)

    private fun hebrew() = HaLocale.set(FrontendLocale(language = "he"), notify = false)

    private fun card(): ClockWeatherCardView {
        val store = EntityStore().apply {
            putLocal(
                EntityState(
                    "weather.forecast_home", "partlycloudy",
                    mapOf("temperature" to 12.2, "temperature_unit" to "°C", "supported_features" to 3, "friendly_name" to "Home"),
                ),
            )
        }
        val days = org.json.JSONArray()
            .put(JSONObject().put("datetime", "2026-11-12T12:00:00+00:00").put("condition", "partlycloudy").put("temperature", 14.0).put("templow", 8.0))
            .put(JSONObject().put("datetime", "2026-11-13T12:00:00+00:00").put("condition", "rainy").put("temperature", 11.0).put("templow", 6.0))
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            subscribeWs = { _, onEvent, _ -> onEvent(JSONObject().put("forecast", days)); {} },
            now = { 1794499680000L },
        )
        val raw = JSONObject("""{"type":"custom:clock-weather-card","entity":"weather.forecast_home","forecast_rows":2,"time_format":24,"sections":{"header":{"animated_icons":false}}}""")
        return ClockWeatherCardView(ctx, CardConfig("custom:clock-weather-card", raw))
    }

    private fun show(view: View, widthPx: Int = 516): View {
        val host = FrameLayout(activity)
        activity.setContentView(host)
        host.addView(view, FrameLayout.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        repeat(3) { ShadowLooper.idleMainLooper() }
        assertEquals("a panel lays every view out left to right", View.LAYOUT_DIRECTION_LTR, view.layoutDirection)
        return view
    }

    private fun x(v: View): Int = IntArray(2).also { v.getLocationInWindow(it) }[0]

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    @Test
    fun hebrewMirrorsTemperatureDateAndHeaderOrder() {
        hebrew()
        val views = all(show(card()))
        val therm = views.filterIsInstance<MdiIconView>().first { it.icon == "mdi:thermometer" }
        val cal = views.filterIsInstance<MdiIconView>().first { it.icon == "mdi:calendar" }
        val tempNum = views.filterIsInstance<TextView>().first { it.text.toString() == "12" }
        val tempUnit = views.filterIsInstance<TextView>().first { it.text.toString() == "°C" }
        val calRow = (cal.parent as View).parent as ViewGroup
        val dateText = all(calRow).filterIsInstance<TextView>().single()

        assertTrue("thermometer sits right of temperature in Hebrew (${x(therm)} vs ${x(tempUnit)})", x(therm) > x(tempUnit))
        assertTrue("temperature keeps '12' left of '°C' in Hebrew (${x(tempNum)} vs ${x(tempUnit)})", x(tempNum) < x(tempUnit))
        assertTrue("calendar icon sits right of date in Hebrew (${x(cal)} vs ${x(dateText)})", x(cal) > x(dateText))
        val low = views.filterIsInstance<TextView>().first { it.text.toString().startsWith("6°") }
        val high = views.filterIsInstance<TextView>().first { it.text.toString().startsWith("11°") }
        assertTrue("forecast low sits right of high in Hebrew (${x(low)} vs ${x(high)})", x(low) > x(high))
    }

    @Test
    fun englishKeepsTemperatureDateAndHeaderLeftToRight() {
        val views = all(show(card()))
        val therm = views.filterIsInstance<MdiIconView>().first { it.icon == "mdi:thermometer" }
        val cal = views.filterIsInstance<MdiIconView>().first { it.icon == "mdi:calendar" }
        val tempNum = views.filterIsInstance<TextView>().first { it.text.toString() == "12" }
        val tempUnit = views.filterIsInstance<TextView>().first { it.text.toString() == "°C" }
        val calRow = (cal.parent as View).parent as ViewGroup
        val dateText = all(calRow).filterIsInstance<TextView>().single()

        assertTrue("thermometer sits left of temperature in English (${x(therm)} vs ${x(tempNum)})", x(therm) < x(tempNum))
        assertTrue("temperature keeps '12' left of '°C' in English (${x(tempNum)} vs ${x(tempUnit)})", x(tempNum) < x(tempUnit))
        assertTrue("calendar icon sits left of date in English (${x(cal)} vs ${x(dateText)})", x(cal) < x(dateText))
        val low = views.filterIsInstance<TextView>().first { it.text.toString().startsWith("6°") }
        val high = views.filterIsInstance<TextView>().first { it.text.toString().startsWith("11°") }
        assertTrue("forecast low sits left of high in English (${x(low)} vs ${x(high)})", x(low) < x(high))
    }
}
