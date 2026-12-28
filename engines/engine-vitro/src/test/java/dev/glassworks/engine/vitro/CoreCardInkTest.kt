/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.BrightnessDialView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import dev.glassworks.engine.vitro.ui.releaseBuildListeners
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** hui-*-card.ts: inherited ha-card color vs explicit primary and secondary text variables (#4539). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CoreCardInkTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore().apply {
        putLocal(EntityState("sensor.level", "42", mapOf("friendly_name" to "Level", "unit_of_measurement" to "lx")))
        putLocal(EntityState("light.lamp", "off", mapOf("friendly_name" to "Lamp")))
        putLocal(EntityState("plant.fern", "ok", mapOf("friendly_name" to "Fern", "moisture" to 37,
            "unit_of_measurement_dict" to mapOf("moisture" to "%"))))
    }
    private val view = VitroView(activity, store, Color.BLACK)
    private var answer: ((String) -> Unit)? = null
    private val session = view.useTestSession(
        callWs = { msg, done ->
            val error = if (msg.optString("type") == "recorder/statistic_during_period") JSONObject().put("message", "No data") else null
            done(false, null, error)
        },
        subscribeTemplate = { _, send -> answer = send; { answer = null } },
    )
    private val ctx = testContext(activity, store, session = session)

    private fun stack(json: String, check: (View, (String) -> Unit) -> Unit) {
        val stack = JSONObject("""{"type":"vertical-stack","card_mod":{"style":":host { {{ shade }} }"},"cards":[$json]}""")
        val root = view.buildCard(LovelaceParser.parseCard(stack), ctx, false)
        try {
            check(root) { css ->
                checkNotNull(answer).invoke(":host { $css }")
                shadowOf(Looper.getMainLooper()).idle()
            }
        } finally {
            releaseBuildListeners(root)
        }
    }

    private fun probe(json: String, primary: String, secondary: String? = null, icon: Boolean = false) =
        stack(json) { root, send ->
            val texts = ParityViews.all(root).filterIsInstance<TextView>().toList()
            fun text(s: String) = texts.single { it.text.toString() == s }
            val first = text(primary)
            val next = secondary?.let(::text)
            val image = if (icon) ParityViews.all(root).filterIsInstance<MdiIconView>().single() else null
            fun colors() = listOfNotNull(first.currentTextColor, next?.currentTextColor, image?.tintColor)
            val original = colors()
            send("--primary-text-color: red; --secondary-text-color: blue; --state-icon-color: lime;")
            assertEquals(listOfNotNull(Color.RED, next?.let { Color.BLUE }, image?.let { Color.GREEN }), colors())
            send("")
            assertEquals(original, colors())
        }

    @Test fun missingGlanceCellRecolorsTheOverlayBothLinesAndTheWarningIcon() {
        store.markSnapshot(emptySet())
        stack("""{"type":"glance","entities":["sensor.missing"]}""") { root, send ->
            val icon = ParityViews.all(root).filterIsInstance<MdiIconView>().single()
            val cell = icon.parent as View
            fun colors() = listOf(icon.tintColor, (cell.background as GradientDrawable).color!!.defaultColor) +
                ParityViews.all(cell).filterIsInstance<TextView>().map { it.currentTextColor }.toList()
            val before = colors()
            send("--warning-color: lime; --primary-text-color: red;")
            val mixed = Color.rgb(224, 31, 0)
            assertEquals(listOf(Color.GREEN, 0x1e00ff00, mixed, mixed), colors())
            send("")
            assertEquals(before, colors())
        }
    }

    @Test fun translucentWarningHasSixPercentCoverage() {
        store.markSnapshot(emptySet())
        stack("""{"type":"glance","entities":["sensor.missing"]}""") { root, send ->
            val icon = ParityViews.all(root).filterIsInstance<MdiIconView>().single()
            val cell = icon.parent as View
            send("--warning-color: rgba(0,255,0,0.5); --primary-text-color: red;")
            val fill = (cell.background as GradientDrawable).color!!.defaultColor
            assertEquals(15, Color.alpha(fill))
            val mixed = Color.rgb(240, 15, 0)
            assertEquals(listOf(mixed, mixed), ParityViews.all(cell).filterIsInstance<TextView>().map { it.currentTextColor }.toList())
        }
    }

    @Test fun unavailableLightUsesTheDisabledButtonInkOverTheHostStateColor() {
        store.putLocal(EntityState("light.lamp", "unavailable", emptyMap()))
        stack("""{"type":"light","entity":"light.lamp","icon":"mdi:circle"}""") { root, send ->
            val dial = ParityViews.all(root).filterIsInstance<BrightnessDialView>().single()
            dial.layout(0, 0, 200, 200)
            fun center(): Int {
                val bitmap = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
                dial.draw(Canvas(bitmap))
                return bitmap.getPixel(100, 100)
            }
            val before = center()
            send("--state-unavailable-color: lime;")
            assertEquals(before, center())
            send("--state-unavailable-color: lime; --ha-color-on-disabled-quiet: red;")
            assertEquals(0x7fff0000, center())
            send("")
            assertEquals(before, center())
        }
    }

    @Test fun entityDeviceClassStateOutranksDomainStateAndActiveColors() {
        store.putLocal(EntityState("binary_sensor.door", "on", mapOf("device_class" to "door")))
        stack("""{"type":"entity","entity":"binary_sensor.door","state_color":true}""") { root, send ->
            val icon = ParityViews.all(root).filterIsInstance<MdiIconView>().single()
            val before = icon.tintColor
            send("--state-binary_sensor-door-on-color: lime; --state-binary_sensor-on-color: red; --state-binary_sensor-active-color: blue;")
            assertEquals(Color.GREEN, icon.tintColor)
            send("")
            assertEquals(before, icon.tintColor)
        }
    }

    @Test fun button() = probe("""{"type":"button","entity":"light.lamp","color":"none"}""", "Lamp", icon = true)
    @Test fun entity() = probe("""{"type":"entity","entity":"sensor.level"}""", "42", "Level", icon = true)
    @Test fun glance() = probe("""{"type":"glance","entities":["sensor.level"]}""", "Level")
    @Test fun plant() = probe("""{"type":"plant-status","entity":"plant.fern"}""", "Fern", "%")
    @Test fun light() = probe("""{"type":"light","entity":"light.lamp"}""", "Lamp")
    @Test fun date() = probe("""{"type":"date","title":"Today"}""", "Today")
    @Test fun gauge() = probe("""{"type":"gauge","entity":"sensor.level"}""", "Level")

    private fun climate(mode: String, action: String, expected: Int, color: String = "state") {
        store.putLocal(EntityState("climate.room", mode, mapOf("hvac_action" to action, "rgb_color" to listOf(100, 0, 0))))
        stack("""{"type":"entity","entity":"climate.room","color":"$color"}""") { root, send ->
            val icon = ParityViews.all(root).filterIsInstance<MdiIconView>().single()
            val before = icon.tintColor
            send("--state-climate-heat-color: lime; --state-climate-cool-color: cyan; --state-icon-color: blue; --state-inactive-color: red;")
            assertEquals(expected, icon.tintColor)
            if (action == "idle") {
                send("--state-climate-off-color: yellow; --state-icon-color: blue;")
                assertEquals(Color.YELLOW, icon.tintColor)
            }
            send("")
            assertEquals(before, icon.tintColor)
        }
    }

    @Test fun heatingBeatsAutoAndRgb() = climate("auto", "heating", Color.GREEN)
    @Test fun coolingBeatsRangeAndRgb() = climate("heat_cool", "cooling", Color.CYAN)
    @Test fun idleUsesOffOrTheIconDefault() = climate("auto", "idle", Color.BLUE)
    @Test fun unmappedActionSuppressesRgbAndState() = climate("heat", "standby", Color.BLUE)
    @Test fun explicitColorBeatsHeating() = climate("auto", "heating", Color.MAGENTA, "#ff00ff")

    @Test fun activeLightUsesItsOwnStateColorBeforeTheIconDefault() {
        store.putLocal(EntityState("light.lamp", "on", emptyMap()))
        val card = LovelaceParser.parseCard(JSONObject("""{"type":"entity","entity":"light.lamp",
            "card_mod":{"style":"ha-card { --state-light-on-color: lime; --state-icon-color: blue; }"}}"""))
        val root = view.buildCard(card, ctx, false)
        try {
            assertEquals(Color.GREEN, ParityViews.all(root).filterIsInstance<MdiIconView>().single().tintColor)
        } finally {
            releaseBuildListeners(root)
        }
    }

    @Test fun statisticErrorInheritsHostColorOutsideTheCard() {
        var host = Color.MAGENTA
        ctx.scope.hostInk = { host }
        stack("""{"type":"statistic","entity":"sensor.level","stat_type":"mean","period":{"calendar":{"period":"month"}},
            "card_mod":{"style":"ha-card { color: lime; }"}}""") { root, send ->
            shadowOf(Looper.getMainLooper()).idle()
            val message = ParityViews.all(root).filterIsInstance<TextView>().single { it.text.toString() == "No data" }
            assertEquals(Color.MAGENTA, message.currentTextColor)
            send("--primary-text-color: red;")
            assertEquals(Color.MAGENTA, message.currentTextColor)
            host = Color.CYAN
            send("")
            assertEquals(Color.CYAN, message.currentTextColor)
        }
    }

    @Test fun statistic() {
        val card = LovelaceParser.parseCard(JSONObject("""{"type":"statistic","entity":"sensor.level","stat_type":"mean","period":{"calendar":{"period":"month"}},
            "card_mod":{"style":"ha-card { --secondary-text-color: blue; --state-icon-color: lime; }"}}"""))
        val root = view.buildCard(card, ctx, false)
        try {
            val name = ParityViews.all(root).filterIsInstance<TextView>().single { it.text.toString() == "Level" }
            assertEquals(Color.BLUE, name.currentTextColor)
            assertEquals(Color.GREEN, ParityViews.all(root).filterIsInstance<MdiIconView>().single().tintColor)
        } finally {
            releaseBuildListeners(root)
        }
    }

    @Test fun localSurfaceColorOnlyReachesInheritingText() {
        val stack = JSONObject("""{"type":"vertical-stack","cards":[
            {"type":"button","entity":"light.lamp","card_mod":{"style":"ha-card { color: red; --primary-text-color: lime; }"}},
            {"type":"date","title":"Today","card_mod":{"style":"ha-card { color: red; --primary-text-color: lime; }"}}
        ]}""")
        val root = view.buildCard(LovelaceParser.parseCard(stack), ctx, false)
        try {
            val labels = ParityViews.all(root).filterIsInstance<TextView>().associate { it.text.toString() to it.currentTextColor }
            assertEquals(Color.RED, labels["Lamp"])
            assertEquals(Color.GREEN, labels["Today"])
        } finally {
            releaseBuildListeners(root)
        }
    }
}
