package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** PROBE (review of #799, not for commit): More Info for every domain with hostile attributes, a change while open, and removal. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Probe799aMoreInfoFuzzTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private val domains = listOf(
        "light", "climate", "cover", "fan", "media_player", "sensor", "weather", "humidifier", "lock", "alarm_control_panel",
        "vacuum", "number", "input_number", "select", "input_select", "camera", "person", "todo", "calendar", "switch",
        "water_heater", "update", "binary_sensor", "script", "scene", "button", "input_boolean", "timer", "siren", "valve",
        "lawn_mower", "event", "image", "input_datetime", "date", "time", "datetime", "input_text", "text", "remote",
        "device_tracker", "sun", "zone", "automation", "counter", "input_button", "group", "valve", "assist_satellite",
    )

    private val attrKeys = listOf(
        "friendly_name", "unit_of_measurement", "device_class", "brightness", "rgb_color", "hs_color", "xy_color", "rgbw_color",
        "color_temp_kelvin", "min_color_temp_kelvin", "max_color_temp_kelvin", "supported_color_modes", "color_mode",
        "effect_list", "effect", "supported_features", "current_temperature", "temperature", "target_temp_low", "target_temp_high",
        "min_temp", "max_temp", "target_temp_step", "hvac_modes", "hvac_action", "fan_modes", "fan_mode", "preset_modes", "preset_mode",
        "swing_modes", "swing_mode", "current_position", "current_tilt_position", "percentage", "percentage_step", "volume_level",
        "is_volume_muted", "media_title", "media_artist", "entity_picture", "media_duration", "media_position",
        "media_position_updated_at", "source_list", "source", "sound_mode_list", "min", "max", "step", "mode", "options", "humidity",
        "min_humidity", "max_humidity", "available_modes", "code_format", "code_arm_required", "forecast", "temperature_unit",
        "latitude", "longitude", "gps_accuracy", "battery_level", "fan_speed_list", "fan_speed", "state_class", "icon", "entity_id",
        "current_humidity", "installed_version", "latest_version", "in_progress", "update_percentage", "release_summary",
        "release_url", "title", "auto_update", "skipped_version", "message", "start_time", "end_time", "all_day", "duration",
        "remaining", "finishes_at", "restore", "editable", "has_date", "has_time", "year", "month", "day", "hour", "minute",
        "second", "timestamp", "pattern", "event_types", "event_type", "activity_list", "current_activity", "last_triggered",
        "id", "next_dawn", "next_rising", "elevation", "radius", "passive", "persons", "source_type", "user_id", "device_trackers",
        "operation_list", "operation_mode", "away_mode", "target_temperature_step", "aux_heat", "available_tones", "media_content_type",
        "app_name", "media_series_title", "media_album_name", "media_image_url", "group_members", "repeat", "shuffle", "access_token",
    )

    private fun hostileAttrs(): List<Pair<String, Map<String, Any?>>> = listOf(
        "strings" to attrKeys.associateWith { "x" },
        "nulls" to attrKeys.associateWith { null },
        "inverted" to attrKeys.associateWith { k ->
            when {
                k.startsWith("min") -> 100.0
                k.startsWith("max") -> 0.0
                k == "step" || k.endsWith("_step") -> 0.0
                k.endsWith("_color") -> listOf(1)
                k.endsWith("s") || k.endsWith("_list") -> emptyList<Any>()
                else -> -1.0e12
            }
        },
        "huge" to attrKeys.associateWith { k -> if (k.endsWith("s") || k.endsWith("_list")) (0 until 300).map { "o$it" } else 1.0e308 },
        // "nan" left out: HA's JSON never carries NaN (it hangs CoverControlView.step under Robolectric, see run 1)
        "objects" to attrKeys.associateWith { mapOf("x" to 1) },
        "lists" to attrKeys.associateWith { listOf(null, 1, "x", listOf<Any>()) },
        "empty" to emptyMap(),
    )

    private val states = listOf("on", "unavailable", "abc", "", "2026-13-45T99:99:99", "-1e400")

    private fun drawAll(v: View) {
        ShadowLooper.idleMainLooper()
        v.measure(View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 1440, 720)
        val bmp = Bitmap.createBitmap(1440, 720, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp)); bmp.recycle()
        ShadowLooper.idleMainLooper()
    }

    private val contained = java.util.concurrent.CopyOnWriteArrayList<Pair<String, Throwable>>()

    @Test fun moreInfoSurvivesHostileStates() {
        VitroFailures.listener = { where, _, t -> contained += where to t }
        val failures = LinkedHashMap<String, String>()
        var cases = 0
        val theme = ThemeResolver.resolve(ThemeCatalog(), true)
        try {
            for (domain in domains) for ((attrName, attrs) in hostileAttrs()) for (state in states) {
                cases++
                val id = "$domain.fuzz"
                val key = "$domain / $attrName / '$state'"
                contained.clear()
                val store = EntityStore()
                store.putLocal(EntityState(id, state, attrs))
                val ctx = VitroCardContext(
                    context = activity, haBase = "http://127.0.0.1:9", store = store, theme = theme, resources = emptyList(),
                    accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
                    fetchHistory = { _, _, done -> done(emptyMap()) }, subscribeTemplate = { _, cb -> cb("x"); {} },
                    callWs = { _, done -> done(false, null, JSONObject().put("code", "unknown_command")) },
                    subscribeWs = { _, _, _ -> {} },
                )
                val err = try {
                    val sheet = MoreInfoSheet(ctx) {}
                    activity.setContentView(sheet)
                    sheet.show(id)
                    drawAll(sheet)
                    store.putLocal(EntityState(id, "off", attrs + ("friendly_name" to 7)))
                    drawAll(sheet)
                    // The entity is removed in HA while the sheet is open.
                    store.applyCompressedEvent(JSONObject().put("r", JSONArray().put(id)))
                    drawAll(sheet)
                    sheet.dismiss()
                    drawAll(sheet)
                    null
                } catch (t: Throwable) { t }
                val found = listOfNotNull(err?.let { "escaped" to it }) + contained.map { (w, t) -> "contained in $w" to t }
                for ((how, t) in found) {
                    val sig = "$how: ${t.javaClass.simpleName}: ${t.message?.take(80)} @ ${t.stackTrace.firstOrNull { it.className.contains("vitro") }}"
                    if (failures.values.none { it.endsWith(sig) }) failures[key] = sig
                }
            }
        } finally {
            VitroFailures.listener = null
        }
        println("PROBE799A moreinfo: $cases cases, ${failures.size} distinct failures")
        failures.forEach { (k, v) -> println("PROBE799A moreinfo  $k -> $v") }
        assertTrue("${failures.size} distinct throws over $cases cases", failures.isEmpty())
    }
}
