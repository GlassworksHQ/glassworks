/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.AlarmPanelCardView
import dev.glassworks.engine.vitro.cards.CalendarCardView
import dev.glassworks.engine.vitro.cards.EntityCardView
import dev.glassworks.engine.vitro.cards.GaugeCardView
import dev.glassworks.engine.vitro.cards.GlanceCardView
import dev.glassworks.engine.vitro.cards.MediaControlCardView
import dev.glassworks.engine.vitro.cards.MoreInfoSheetHeader
import dev.glassworks.engine.vitro.cards.MoreInfoStateCard
import dev.glassworks.engine.vitro.cards.PictureStateBadge
import dev.glassworks.engine.vitro.cards.ThermostatCardView
import dev.glassworks.engine.vitro.cards.WeatherCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIcons
import java.io.File
import java.io.FileOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Cards and More Info's top at `--ha-font-size-scale` 1 and 1.25 (#4804), for a PR's pictures. Only with `-PvitroMockupDir=<dir>`. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1700dp-h1200dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FontSizeMockups {
    private val dir: String? = System.getProperty("vitro.mockupDir")
    private val store = EntityStore().apply {
        putLocal(EntityState("weather.home", "sunny", mapOf("friendly_name" to "Home", "temperature" to 12, "temperature_unit" to "°C", "humidity" to 76)))
        putLocal(EntityState("sensor.power", "42", mapOf("friendly_name" to "Power", "unit_of_measurement" to "W")))
        putLocal(EntityState("sensor.heat", "21.5", mapOf("friendly_name" to "Hall", "unit_of_measurement" to "°C")))
        putLocal(EntityState("climate.hall", "heat", mapOf("friendly_name" to "Hall", "hvac_modes" to listOf("off", "heat"), "temperature" to 21, "current_temperature" to 19, "min_temp" to 7, "max_temp" to 35, "supported_features" to 1)))
        putLocal(EntityState("media_player.den", "playing", mapOf("friendly_name" to "Den", "media_title" to "Quiet evening", "media_artist" to "The Lamps", "media_content_type" to "music", "supported_features" to 21421)))
        putLocal(EntityState("media_player.hall", "playing", mapOf("friendly_name" to "Hall", "media_title" to "Quiet evening", "media_artist" to "The Lamps", "media_content_type" to "music", "supported_features" to 545709, "group_members" to listOf("media_player.hall", "media_player.den"))))
        putLocal(EntityState("sensor.water", "1234.5", mapOf("friendly_name" to "Water meter", "unit_of_measurement" to "L")))
        putLocal(EntityState("alarm_control_panel.house", "disarmed", mapOf("friendly_name" to "House", "code_format" to "number", "supported_features" to 3)))
        putLocal(EntityState("calendar.family", "off", mapOf("friendly_name" to "Family")))
        putLocal(EntityState("binary_sensor.hall", "on", mapOf("friendly_name" to "Hall", "device_class" to "motion"), 1_795_540_000.0))
    }

    private fun sheet(scale: String): Bitmap = Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
        val activity = controller.get()
        MdiIcons.init(activity)
        MdiIcons.catalogSize() // every icon is in before a picture
        val vars = JSONObject().put("ha-font-size-scale", scale)
        val theme = ThemeResolver.resolve(ThemeCatalog.parse(JSONObject().put("themes", JSONObject().put("T", vars)).put("default_theme", "T").put("default_dark_theme", "T")), dark = true, overrideTheme = "T")
        val session = testSession(
            store = store, haConfig = { JSONObject().put("version", "2026.12.0") },
            subscribeWs = { _, onEvent, _ -> onEvent(JSONObject().put("events", JSONArray("""[{"start":"2026-11-24","end":"2026-11-25","summary":"Dentist"}]"""))); {} },
            now = { 1_795_543_680_000L },
        )
        val ctx = testContext(activity, store = store, theme = theme, session = session)
        fun config(json: String) = LovelaceParser.parseCard(JSONObject(json))
        val header = MoreInfoSheetHeader(ctx, true, { false }, {}, {}).apply { setTitle("binary_sensor.hall", store["binary_sensor.hall"], "Details") }
        val state = MoreInfoStateCard(ctx, "binary_sensor.hall").apply { bind(store["binary_sensor.hall"]!!) }
        val badges = LinearLayout(activity).apply {
            for (id in listOf("sensor.heat", "sensor.water", "binary_sensor.hall")) addView(
                PictureStateBadge(ctx, JSONObject().put("type", "state-badge").put("entity", id)).also { it.bind(store[id], gone = false) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = ctx.px(24f) },
            )
        }
        val columns = listOf(
            listOf(
                header.bar to 68, state to null,
                WeatherCardView(ctx, config("""{"type":"weather-forecast","entity":"weather.home","show_forecast":false}""")) to null,
                GlanceCardView(ctx, config("""{"type":"glance","entities":["sensor.power","sensor.heat"]}""")) to null,
                MediaControlCardView(ctx, config("""{"type":"media-control","entity":"media_player.den"}""")) to 240,
            ),
            listOf(
                GaugeCardView(ctx, config("""{"type":"gauge","entity":"sensor.power"}""")) to null,
                ThermostatCardView(ctx, config("""{"type":"thermostat","entity":"climate.hall"}""")) to null,
            ),
            listOf(
                CalendarCardView(ctx, config("""{"type":"calendar","entities":["calendar.family"]}""")) to 440,
                AlarmPanelCardView(ctx, config("""{"type":"alarm-panel","entity":"alarm_control_panel.house"}""")) to null,
            ),
            listOf(
                EntityCardView(ctx, config("""{"type":"entity","entity":"sensor.heat"}""")) to null,
                EntityCardView(ctx, config("""{"type":"entity","entity":"sensor.water"}""")) to null,
                MediaControlCardView(ctx, config("""{"type":"media-control","entity":"media_player.hall"}""")) to 240,
                badges to null,
            ),
        )
        val root = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        for (cards in columns) root.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            for ((v, height) in cards) addView(v, LinearLayout.LayoutParams(ctx.px(400f), height?.let { ctx.px(it.toFloat()) } ?: LinearLayout.LayoutParams.WRAP_CONTENT).apply { setMargins(ctx.px(8f), ctx.px(8f), ctx.px(8f), 0) })
        })
        activity.setContentView(root)
        val (w, h) = ctx.px(1664f) to ctx.px(1080f)
        repeat(2) {
            ShadowLooper.idleMainLooper()
            root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, w, h)
        }
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.eraseColor(0xFF111111.toInt()); root.draw(Canvas(it)) }
    }

    @Test fun render() {
        assumeTrue("only with -PvitroMockupDir", dir != null)
        for (scale in listOf("1", "1.25")) FileOutputStream(File(dir!!, "font-scale-$scale.png")).use { sheet(scale).compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
