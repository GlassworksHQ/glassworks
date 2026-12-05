/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.MoreInfoWeatherView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.ForecastDay
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** More Info of a weather entity (`more-info-weather`): its rows, its high and low, its forecast types and their subscriptions. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoWeatherTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val subscribed = ArrayList<String>()

    private fun sheet(features: Int, vararg attrs: Pair<String, Any?>): MoreInfoSheet {
        store.putLocal(EntityState(ID, "sunny", mapOf("friendly_name" to "Home", "supported_features" to features,
            "temperature" to 21.5, "temperature_unit" to "°C", "pressure_unit" to "hPa", "wind_speed_unit" to "km/h", "visibility_unit" to "km") + attrs))
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            haConfig = { JSONObject().put("version", "2026.12.0").put("unit_system", JSONObject().put("temperature", "°C").put("length", "km")) },
            subscribeForecast = { id, type, on ->
                subscribed += "$id $type"
                on(listOf(ForecastDay("2026-12-04T23:00:00+00:00", "sunny", 24.0, 13.0, 0.0, null)))
                ({ subscribed += "unsubscribed $type" })
            },
        )
        val sheet = MoreInfoSheet(ctx) {}
        activity.setContentView(sheet)
        sheet.show(ID)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        return sheet
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun MoreInfoSheet.view() = all(this).filterIsInstance<MoreInfoWeatherView>().single()

    @Test
    fun theAttributesTheEntityReportsHaveARowEach() {
        val v = sheet(1, "pressure" to 1013.2, "humidity" to 52, "wind_speed" to 14.4, "wind_bearing" to 225, "visibility" to 10).view()
        assertEquals(listOf("Air pressure = 1,013.2 hPa", "Humidity = 52%", "Wind speed = 14.4 km/h (SW)", "Visibility = 10 km"), v.rowsText())
        assertEquals("21.5 °C", v.temperatureText)
    }

    @Test
    fun aDailyForecastAloneHasNoTabsAndOneSubscription() {
        val v = sheet(1).view()
        assertEquals(0, v.tabCount)
        assertEquals(listOf("$ID daily"), subscribed)
    }

    @Test
    fun theTabsSwitchTheSubscription() {
        val v = sheet(1 or 2).view()
        assertEquals(2, v.tabCount)
        assertEquals("daily", v.shownType)
        v.selectTab(1)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals("hourly", v.shownType)
        assertEquals(listOf("$ID daily", "unsubscribed daily", "$ID hourly"), subscribed)
    }

    @Test
    fun theCompassPointsAreHas() {
        assertEquals("N", MoreInfoWeatherView.cardinal(0))
        assertEquals("N", MoreInfoWeatherView.cardinal(354))
        assertEquals("NNE", MoreInfoWeatherView.cardinal(11.25))
        assertEquals("SW", MoreInfoWeatherView.cardinal(225))
        assertEquals("SW", MoreInfoWeatherView.cardinal("230.9"))
        assertEquals("Variable", MoreInfoWeatherView.cardinal("Variable"))
        assertEquals(listOf("daily", "twice_daily", "hourly"), MoreInfoWeatherView.supportedForecasts(EntityState(ID, "sunny", mapOf("supported_features" to 7))))
    }

    private companion object {
        const val ID = "weather.home"
    }
}
